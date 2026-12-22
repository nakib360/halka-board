package com.nakib.halkaboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.Html
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * HalkaBoard IME service. Thin Kotlin layer over the Rust core.
 * Bangla mode: roman keystrokes accumulate as composing text and are
 * transliterated live by Rust (Avro-style); space/punctuation commits.
 * Hot path is allocation-light: cached suggestions, cached vibration
 * effect, no I/O or logging per keystroke.
 */
class HalkaImeService : InputMethodService(), KeyListener {

    private var keyboardView: KeyboardView? = null
    private var banglaMode = false
    // Field identity for auto-pad: a manual ABC/123/emoji switch is
    // respected while the same editor session continues, and the base
    // layout is re-applied for a genuinely new field. [newInputPending]
    // comes from onStartInput: two fields in one app can carry identical
    // EditorInfo descriptors, so the descriptor alone cannot tell them
    // apart, but a non-restarting onStartInput always means a new editor.
    private var lastFieldKey: String? = null
    private var currentFieldKey: String? = null
    private var currentNumericField = false
    private var newInputPending = true
    // Weak: a recreated input view must not be kept alive by this
    // identity check after the system drops it.
    private var lastAppliedView: WeakReference<KeyboardView>? = null
    // Start sensitive: until the first editor is classified, nothing
    // may read the clipboard or accept a voice result.
    private var sensitiveField = true // password field: no suggestions/clip learning
    // True only while the input view is actually showing for the
    // current editor. Clipboard copies are collected only then, so a
    // copy made in another app while the keyboard is hidden (e.g. a
    // password copied from a password manager) is never harvested in
    // the background; onStartInputView catches up on the next open.
    private var inputViewShowing = false
    // Field the current voice request was launched from, so a result
    // can never land in a different (e.g. password) field.
    private var voiceOriginFieldKey: String? = null
    // Last known selection (indices only, never the text itself), so
    // backspace in a password field need not read the selected text.
    private var selectionStart = -1
    private var selectionEnd = -1
    // True when maybeAutoCapitalize armed the one-shot shift; used to
    // tell a stale auto-shift from a manual one on a field change.
    private var autoShiftArmed = false
    private val composing = StringBuilder() // roman letters in Bangla mode
    private val currentWord = StringBuilder() // english word for suggestions
    // True once a word outgrows the tracking cap: currentWord is
    // reset and stays empty (no suggestions) until the word ends,
    // so a giant word cannot make per-keystroke work grow O(n^2).
    private var currentWordOverflow = false
    private var vibrator: Vibrator? = null
    private var buzzEffect: VibrationEffect? = null
    private var settings = KbSettings()

    // suggestion cache: avoid JNI call when prefix unchanged
    private var lastSuggestPrefix: String? = null
    private var lastSuggestions: List<String> = emptyList()
    // Bangla suggestion cache, keyed by the roman composing text;
    // value is the full bar list [transliteration, side1, side2]
    private var lastBnPrefix: String? = null
    private var lastBnSuggestions: List<String> = emptyList()

    // Personal dictionary (Rust core logic, Kotlin persists the
    // blob). Loaded lazily on first learn/query so a keyboard that
    // is only opened for a password field never touches it.
    private var dictLoaded = false
    private var dictDirty = false
    private var learnsSinceSave = 0
    private var lastCommittedWord = ""
    private var nextWordMode = false

    // double-space -> period tracking
    private var lastWasSpace = false
    private var lastSpaceTime = 0L

    // clipboard history (local prefs only, newest first, max 10)
    private var clipboardManager: ClipboardManager? = null
    private class ClipItem(val text: String, var pinned: Boolean, var ts: Long)
    private val clipHistory = mutableListOf<ClipItem>()
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        syncClipboard()
    }
    private val voiceCallback: (String) -> Unit = { commitVoiceText(it) }

    override fun onCreate() {
        super.onCreate()
        settings = KbSettings.load(this)
        vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        if (Build.VERSION.SDK_INT >= 26) {
            buzzEffect = VibrationEffect.createOneShot(8, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        RustCore.transliterateSafe("ami") // warm up Rust core
        loadClipHistory()
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboardManager?.addPrimaryClipChangedListener(clipListener)
        VoiceBridge.callback = voiceCallback
    }

    override fun onDestroy() {
        saveDictIfDirty()
        inputViewShowing = false
        sensitiveField = true
        composing.clear()
        clipHistory.clear()
        clipboardManager?.removePrimaryClipChangedListener(clipListener)
        clipboardManager = null
        if (VoiceBridge.callback === voiceCallback) VoiceBridge.callback = null
        super.onDestroy()
    }

    // ---------- editor classification ----------
    // Computed before anything that reads the clipboard, commits voice
    // text, seeds suggestions or auto-capitalizes, so a stale flag from
    // the previous field can never leak into a password field (M1).
    private fun isNumericField(info: EditorInfo?): Boolean {
        val inputClass = (info?.inputType ?: 0) and InputType.TYPE_MASK_CLASS
        return inputClass == InputType.TYPE_CLASS_NUMBER ||
            inputClass == InputType.TYPE_CLASS_PHONE ||
            inputClass == InputType.TYPE_CLASS_DATETIME
    }

    private fun isSensitiveField(info: EditorInfo?): Boolean {
        // Unknown editor: treat as sensitive rather than risk reading
        // text or collecting the clipboard for an unclassified field.
        if (info == null) return true
        val inputType = info.inputType
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return (inputClass == InputType.TYPE_CLASS_NUMBER &&
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) ||
            (inputClass == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
    }

    private fun fieldKeyOf(info: EditorInfo?): String = listOf(
        info?.packageName, info?.fieldId, info?.fieldName,
        info?.inputType, info?.imeOptions, info?.privateImeOptions,
        info?.hintText, info?.label
    ).joinToString("|")

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        // Classify immediately: a clipboard change or voice result can
        // arrive between here and onStartInputView.
        sensitiveField = isSensitiveField(info)
        currentNumericField = isNumericField(info)
        currentFieldKey = fieldKeyOf(info)
        // The view is not showing for this editor yet: keep the
        // clipboard gate closed until onStartInputView.
        inputViewShowing = false
        // A non-restarting start is a new editor even when its
        // descriptor is identical to the previous field's (two numeric
        // fields in one app); a restart with a changed descriptor
        // (e.g. inputType mutated in place) is also a new layout.
        if (!restarting || currentFieldKey != lastFieldKey) {
            newInputPending = true
            // Drop every per-editor buffer NOW, not in
            // onStartInputView: a voice result, clipboard change or
            // key event arriving in between must never commit the
            // previous field's composing word (or reuse its tracked
            // selection) in this new editor. The old editor keeps
            // whatever composing span it already shows; we simply
            // stop owning it. A same-field restart keeps composing,
            // as the editor may still hold that span.
            composing.clear()
            clearCurrentWord()
            lastWasSpace = false
            lastSuggestPrefix = null
            lastBnPrefix = null
            lastCommittedWord = ""
            nextWordMode = false
            clearUndo()
            selectionStart = -1
            selectionEnd = -1
            keyboardView?.setComposingPreview("")
            keyboardView?.setSuggestions(emptyList())
        }
    }

    override fun onCreateInputView(): View {
        val view = KeyboardView(this)
        view.listener = this
        if (banglaMode) view.setBanglaMode(true)
        view.setClipboardItems(clipHistory.map { it.text }, clipHistory.map { it.pinned })
        // A recreated view starts in ALPHA; if the current field is
        // numeric, open straight on the pad instead of flashing letters
        // (onStartInputView re-checks with fresh settings).
        if (currentNumericField && settings.autoNumberPadOn)
            view.setMode(KbMode.NUMPAD)
        keyboardView = view
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // M1: classify this field FIRST, before clipboard sync, pending
        // voice commit, suggestion seeding or auto-capitalize below.
        val numericField = isNumericField(info)
        sensitiveField = isSensitiveField(info)
        currentNumericField = numericField
        val fieldKey = fieldKeyOf(info)
        currentFieldKey = fieldKey
        // re-read settings every open so app changes apply live
        settings = KbSettings.load(this)
        // Re-sync history from prefs on every open: if the user
        // turned clipboard history off or cleared it in settings
        // while this service stayed alive, the in-memory copy must
        // not resurrect it in the panel or on the next save.
        // (loadClipHistory also enforces the opt-in off state.)
        loadClipHistory()
        pushClipItemsToView()
        inputViewShowing = true
        keyboardView?.applySettings(settings)
        if (Build.VERSION.SDK_INT >= 26 && settings.vibrationMs > 0) {
            buzzEffect = VibrationEffect.createOneShot(
                settings.vibrationMs.toLong(), VibrationEffect.DEFAULT_AMPLITUDE)
        }
        composing.clear()
        clearCurrentWord()
        lastWasSpace = false
        lastSuggestPrefix = null
        lastBnPrefix = null
        lastCommittedWord = ""
        nextWordMode = false
        clearUndo()
        selectionStart = -1
        selectionEnd = -1
        keyboardView?.setSuggestions(emptyList())
        keyboardView?.setComposingPreview("")
        // adaptive enter key: Search/Go/Send/Done/Next/Enter per editor
        val action = info?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
        val noEnterAction = (info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
        keyboardView?.setEnterAction(if (noEnterAction) EditorInfo.IME_ACTION_NONE else action)
        // Auto-select layout by field type: number (incl. numeric
        // password), phone and datetime fields open the number pad;
        // text fields (incl. text password) get letters. The pad is
        // otherwise reachable only from the toolbar 123 key; ?123 opens
        // symbols only (handled in KeyboardView).
        // A new field always lands on its base layout, whatever mode
        // the previous field was left in (emoji/clipboard/symbols/pad),
        // while the same editor session keeps the user's manual mode.
        val view = keyboardView
        val viewRecreated = view != null && view !== lastAppliedView?.get()
        val newField = newInputPending || fieldKey != lastFieldKey ||
            viewRecreated || lastFieldKey == null
        if (newField) {
            val target = if (numericField && settings.autoNumberPadOn)
                KbMode.NUMPAD else KbMode.ALPHA
            if (view != null && view.mode != target) view.setMode(target)
            // M11: shift state from the previous field (one-shot
            // auto-shift or caps lock) must not leak into this field;
            // maybeAutoCapitalize below re-arms it if appropriate.
            view?.resetShiftState()
            autoShiftArmed = false
        } else if (!numericField && view?.mode == KbMode.NUMPAD) {
            // Same session but the field stopped being numeric.
            view.setMode(KbMode.ALPHA)
        }
        lastFieldKey = fieldKey
        if (view != null) lastAppliedView = WeakReference(view)
        newInputPending = false
        // Catch copies made while the keyboard was hidden (Android 10+
        // only lets the focused IME read the clipboard) — never in a
        // password field, where the current clip may be the password.
        if (!sensitiveField) syncClipboard()
        // Voice result parked while we had no input connection: commit
        // only if still fresh (M10), not into a password field, and
        // only into the field it was dictated for. takePending()
        // always clears, so a stale/sensitive result is dropped.
        val pendingVoice = VoiceBridge.takePending()
        if (pendingVoice != null) {
            if (!sensitiveField) commitVoiceText(pendingVoice)
            else clearVoiceOrigin()
        }
        if (sensitiveField) keyboardView?.setSuggestions(emptyList())
        // seed current word from text before cursor so suggestions work
        // mid-word — never read text before the cursor in a password field
        if (!banglaMode && !sensitiveField) {
            val before = currentInputConnection?.getTextBeforeCursor(32, 0)
            if (!before.isNullOrEmpty()) {
                var i = before.length
                while (i > 0 && before[i - 1].isLetter()) i--
                if (i < before.length) {
                    currentWord.append(before.subSequence(i, before.length).toString().lowercase())
                    updateSuggestions()
                }
            }
        }
        if (currentWord.isEmpty() && !sensitiveField) maybeAutoCapitalize()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        saveDictIfDirty()
        inputViewShowing = false
        keyboardView?.dismissPopups()
        commitComposing()
        super.onFinishInputView(finishingInput)
    }

    override fun onFinishInput() {
        // Commit into THIS editor while its connection is still the
        // current one, then forget the editor entirely: no stale
        // field key, selection or sensitivity flag may leak into
        // whatever opens next. sensitiveField=true is the safe
        // resting state (clipboard/voice gates stay shut).
        commitComposing()
        clearCurrentWord()
        inputViewShowing = false
        sensitiveField = true
        currentNumericField = false
        currentFieldKey = null
        selectionStart = -1
        selectionEnd = -1
        lastWasSpace = false
        super.onFinishInput()
    }

    override fun onWindowHidden() {
        saveDictIfDirty()
        inputViewShowing = false
        keyboardView?.dismissPopups()
        commitComposing()
        super.onWindowHidden()
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd,
            candidatesStart, candidatesEnd)
        // Cursor tapped/moved away from the composing region: commit it
        // instead of letting it follow the cursor or vanish.
        if (composing.isNotEmpty() && candidatesStart >= 0 &&
            (newSelStart != candidatesEnd || newSelEnd != candidatesEnd)) {
            commitComposing()
        }
        selectionStart = newSelStart
        selectionEnd = newSelEnd
        // M5: in a password/sensitive field never read the text before
        // the cursor and skip the suggestion reseeding IPC entirely.
        if (sensitiveField) {
            if (currentWord.isNotEmpty()) clearCurrentWord()
            return
        }
        if (composing.isEmpty() && !banglaMode) {
            // reseed suggestion word after cursor jump
            val before = currentInputConnection?.getTextBeforeCursor(32, 0)
            clearCurrentWord()
            if (!before.isNullOrEmpty()) {
                var i = before.length
                while (i > 0 && before[i - 1].isLetter()) i--
                if (i < before.length) {
                    currentWord.append(before.subSequence(i, before.length).toString().lowercase())
                }
            }
            updateSuggestions()
        }
    }

    private fun clearCurrentWord() {
        currentWord.clear()
        currentWordOverflow = false
    }

    private fun buzz() {
        if (!settings.vibrationOn || settings.vibrationMs <= 0) return
        try {
            val v = vibrator ?: return
            val e = buzzEffect
            if (e != null) v.vibrate(e)
            else @Suppress("DEPRECATION") v.vibrate(settings.vibrationMs.toLong())
        } catch (_: Exception) { /* vibration is optional */ }
    }

    // ---------- auto-capitalize (English) ----------
    private fun maybeAutoCapitalize() {
        // Never read text before the cursor in a password field.
        if (sensitiveField || banglaMode || !settings.autoCapitalizeOn) return
        val type = currentInputEditorInfo?.inputType ?: return
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return
        when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_FILTER -> return
        }
        val before = currentInputConnection?.getTextBeforeCursor(4, 0)?.toString() ?: return
        if (before.isEmpty() || before.endsWith("\n")) {
            armAutoShift()
            return
        }
        if (!before.endsWith(" ")) return
        // sentence end, allowing closing quotes/brackets: . " ' ” ’ ) ] }
        var i = before.length - 2
        while (i >= 0 && before[i] in "\"'”’)]}") i--
        if (i >= 0 && before[i] in ".!?…।") armAutoShift()
    }

    private fun armAutoShift() {
        val view = keyboardView ?: return
        // Only claim ownership when we actually armed it (setAutoShift
        // is a no-op over a manual shift / caps lock).
        if (view.shiftState == 0) autoShiftArmed = true
        view.setAutoShift()
    }

    // ---------- clipboard history (local only, opt-in) ----------
    /**
     * Clipboard history off means off: nothing kept in memory, nothing
     * kept in prefs, nothing shown in the panel. Called on service
     * start and on every keyboard open (settings are re-read there),
     * so disabling it in the app also wipes history collected earlier
     * — including history stored by older versions before the opt-in
     * default existed. Stored content is removed, never read/logged.
     */
    private fun enforceClipboardPrivacy() {
        if (settings.clipboardOn) return
        clipHistory.clear()
        KbSettings.clearClipHistory(this)
        keyboardView?.setClipboardItems(emptyList(), emptyList())
    }

    private fun pushClipItemsToView() {
        keyboardView?.setClipboardItems(
            clipHistory.map { it.text }, clipHistory.map { it.pinned })
    }

    /**
     * Pin/expiry/order/cap decisions are Rust's (clip.rs); Kotlin
     * sends only pin+timestamp metadata. If the core is unavailable
     * everything is kept — never delete blindly.
     */
    private fun applyClipRules() {
        if (clipHistory.isEmpty()) return
        val meta = clipHistory.joinToString(";") {
            (if (it.pinned) "1" else "0") + "," + it.ts
        }
        val keep = RustCore.clipKeepSafe(
            meta, System.currentTimeMillis(), settings.clipAutoClearHours)
            ?: return
        val kept = keep.mapNotNull { clipHistory.getOrNull(it) }
        clipHistory.clear()
        clipHistory.addAll(kept)
    }

    private fun loadClipHistory() {
        clipHistory.clear()
        if (!settings.clipboardOn) {
            enforceClipboardPrivacy()
            return
        }
        val raw = try {
            getSharedPreferences(KbSettings.PREFS, Context.MODE_PRIVATE)
                .getString("clip_history", null)
        } catch (_: Exception) { null } ?: return
        try {
            val arr = JSONArray(raw)
            val now = System.currentTimeMillis()
            var migrated = false
            for (i in 0 until arr.length()) {
                // Enforce the cap on load too: old/corrupt entries must
                // not resurrect an oversized history.
                val obj = arr.optJSONObject(i)
                val text: String
                val pinned: Boolean
                val ts: Long
                if (obj != null) {
                    text = obj.optString("t").take(MAX_CLIP_CHARS)
                    pinned = obj.optBoolean("p", false)
                    ts = obj.optLong("ts", 0L)
                } else {
                    // Legacy plain-string entry (pre-pin versions):
                    // stamp it now so auto-clear counts from the
                    // upgrade, never wiping existing history at once.
                    text = arr.optString(i).take(MAX_CLIP_CHARS)
                    pinned = false
                    ts = now
                    migrated = true
                }
                if (text.isNotEmpty() && clipHistory.none { it.text == text })
                    clipHistory.add(ClipItem(text, pinned, ts))
            }
            applyClipRules()
            if (migrated) saveClipHistory() else pushClipItemsToView()
        } catch (_: Exception) { /* corrupt history: start fresh */ }
    }

    private fun saveClipHistory() {
        if (!settings.clipboardOn) {
            enforceClipboardPrivacy()
            return
        }
        applyClipRules()
        val arr = JSONArray()
        for (item in clipHistory) {
            arr.put(JSONObject()
                .put("t", item.text.take(MAX_CLIP_CHARS))
                .put("p", item.pinned)
                .put("ts", item.ts))
        }
        getSharedPreferences(KbSettings.PREFS, Context.MODE_PRIVATE).edit()
            .putString("clip_history", arr.toString()).apply()
        pushClipItemsToView()
    }

    /**
     * First [MAX_CLIP_CHARS] chars of a clip, capped BEFORE any full
     * copy/coerce: plain text is sub-sequenced in place (no whole-clip
     * toString) and HTML is sliced before parsing. URI and Intent
     * clips are deliberately NOT added to history: reading a URI goes
     * through a content provider on this (main) thread and can block
     * for an unbounded time (ANR risk), and an Intent clip would need
     * its whole toUri string built just to cap it. (The ClipData
     * parcel itself is delivered by the system; this avoids every
     * extra full-size copy after that.)
     */
    private fun cappedClipText(clip: ClipData): String? {
        val item = clip.getItemAt(0)
        item.text?.let { raw ->
            return raw.subSequence(0, minOf(raw.length, MAX_CLIP_CHARS)).toString()
        }
        item.htmlText?.let { html ->
            // Slice before parsing so a huge HTML clip is never fully
            // converted; 10x headroom for markup around the text.
            val slice = html.substring(0, minOf(html.length, MAX_CLIP_CHARS * 10))
            val parsed = if (Build.VERSION.SDK_INT >= 24)
                Html.fromHtml(slice, Html.FROM_HTML_MODE_LEGACY)
            else @Suppress("DEPRECATION") Html.fromHtml(slice)
            return parsed?.subSequence(0, minOf(parsed.length, MAX_CLIP_CHARS))
                ?.toString()
        }
        // URI / Intent clip: skipped on purpose (see above).
        return null
    }

    private fun syncClipboard() {
        // Collect only when the user opted in, the keyboard is showing
        // for a classified non-sensitive field, and never in the
        // background. Content is never logged.
        if (!settings.clipboardOn || sensitiveField || !inputViewShowing) return
        try {
            val clip = clipboardManager?.primaryClip ?: return
            if (clip.itemCount == 0) return
            // Respect clips the source app marked sensitive (e.g.
            // passwords): ClipDescription.EXTRA_IS_SENSITIVE on
            // API 33+, the same extras key by name before that.
            val extras = clip.description?.extras
            val sensitive = if (Build.VERSION.SDK_INT >= 33) {
                extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
            } else {
                extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
            }
            if (sensitive) return
            val capped = cappedClipText(clip) ?: return
            if (capped.isBlank()) return
            val existing = clipHistory.firstOrNull { it.text == capped }
            if (existing != null && clipHistory.firstOrNull() === existing &&
                !existing.pinned) {
                existing.ts = System.currentTimeMillis()
                return
            }
            // Re-copying a pinned text keeps its pin; the item moves
            // to the front of its group via the Rust ordering.
            clipHistory.remove(existing)
            clipHistory.add(0, ClipItem(
                capped, existing?.pinned ?: false,
                System.currentTimeMillis()))
            saveClipHistory()
        } catch (_: Exception) { /* clipboard may be unavailable */ }
    }

    // ---------- personal dictionary / next-word ----------
    private fun ensureDictLoaded() {
        if (dictLoaded) return
        dictLoaded = true
        val blob = try {
            getSharedPreferences(KbSettings.PREFS, Context.MODE_PRIVATE)
                .getString("personal_dict", null)
        } catch (_: Exception) { null }
        if (!blob.isNullOrEmpty()) RustCore.dictLoadSafe(blob)
    }

    private fun saveDictIfDirty() {
        if (!dictDirty) return
        dictDirty = false
        learnsSinceSave = 0
        try {
            getSharedPreferences(KbSettings.PREFS, Context.MODE_PRIVATE)
                .edit().putString("personal_dict", RustCore.dictSerializeSafe())
                .apply()
        } catch (_: Exception) { /* prefs unavailable: keep in-memory only */ }
    }

    /**
     * Learn one committed word (Rust validates/normalizes/ranks).
     * Never from a password field, never when learning is off.
     */
    private fun learnCommitted(raw: String) {
        if (sensitiveField || !settings.learnWordsOn) return
        val word = raw.trim().trimEnd('।', '.', ',', '!', '?', ':', ';')
        if (word.length < 2) return
        ensureDictLoaded()
        RustCore.learnWordSafe(lastCommittedWord, word)
        lastCommittedWord = word
        dictDirty = true
        if (++learnsSinceSave >= 20) saveDictIfDirty()
    }

    /** After a word + space, offer learned next words in the bar. */
    private fun showNextWords(): Boolean {
        nextWordMode = false
        if (sensitiveField || !settings.learnWordsOn ||
            !settings.suggestionBarOn || lastCommittedWord.isEmpty()) return false
        ensureDictLoaded()
        val words = RustCore.nextWordsSafe(lastCommittedWord)
        if (words.isEmpty()) return false
        nextWordMode = true
        keyboardView?.setSuggestions(words)
        return true
    }

    // ---------- undo delete (Rust buffer) ----------
    private fun pushUndo(deleted: CharSequence) {
        if (sensitiveField || deleted.isEmpty()) return
        val available = RustCore.undoPushSafe(deleted.toString())
        keyboardView?.setUndoAvailable(available)
    }

    private fun clearUndo() {
        RustCore.undoClearSafe()
        keyboardView?.setUndoAvailable(false)
    }

    override fun onUndoDelete() {
        buzz()
        val ic = currentInputConnection ?: return
        if (sensitiveField) { clearUndo(); return }
        commitComposing(ic)
        val text = RustCore.undoTakeSafe()
        keyboardView?.setUndoAvailable(false)
        if (text.isEmpty()) return
        lastWasSpace = false
        try { ic.commitText(text, 1) } catch (_: Exception) { return }
        clearCurrentWord()
        keyboardView?.setSuggestions(emptyList())
    }

    // ---------- composing (Bangla) ----------
    private fun updateComposing() {
        val ic = currentInputConnection ?: return
        if (composing.isEmpty()) {
            ic.setComposingText("", 1)
            lastBnPrefix = null
            keyboardView?.setComposingPreview("")
            keyboardView?.setSuggestions(emptyList())
        } else {
            val roman = composing.toString()
            val bn = RustCore.transliterateSafe(roman)
            ic.setComposingText(bn, 1)
            if (sensitiveField) {
                // password field: no suggestions, no preview of typed text
                keyboardView?.setSuggestions(emptyList())
                keyboardView?.setComposingPreview("")
            } else if (settings.suggestionBarOn) {
                // 3-slot bar: transliteration in the center, Bangla
                // suggestions on the sides; preview must stay empty or
                // KeyboardView ignores suggestion taps
                keyboardView?.setComposingPreview("")
                if (roman == lastBnPrefix) {
                    keyboardView?.setSuggestions(lastBnSuggestions)
                } else {
                    ensureDictLoaded()
                    val personal = if (settings.learnWordsOn)
                        RustCore.personalSuggestSafe(bn) else emptyList()
                    val result = (listOf(bn) + personal +
                        RustCore.suggestBanglaSafe(roman))
                        .distinct().take(3)
                    lastBnPrefix = roman
                    lastBnSuggestions = result
                    keyboardView?.setSuggestions(result)
                }
            } else {
                // bar is hidden (height 0): keep the old preview path
                keyboardView?.setSuggestions(emptyList())
                keyboardView?.setComposingPreview(bn)
            }
        }
    }

    /**
     * Commit the composing word into [ic] — the connection the caller
     * already captured for this editor, so a mid-call editor change
     * can never redirect the text. The local buffer is cleared even
     * when there is no connection (or the commit fails): keeping it
     * would leak the previous field's word into the next field.
     */
    private fun commitComposing(ic: InputConnection? = currentInputConnection) {
        if (composing.isEmpty()) return
        val text = RustCore.transliterateSafe(composing.toString())
        composing.clear()
        lastBnPrefix = null
        keyboardView?.setComposingPreview("")
        keyboardView?.setSuggestions(emptyList())
        if (ic == null) return
        try {
            if (!ic.commitText(text, 1)) ic.finishComposingText()
        } catch (_: Exception) { /* editor gone: drop, never retry elsewhere */ }
        learnCommitted(text)
    }

    // ---------- suggestions (English) ----------
    private fun updateSuggestions() {
        if (sensitiveField) { keyboardView?.setSuggestions(emptyList()); return }
        if (!settings.suggestionBarOn || banglaMode || currentWord.isEmpty()) {
            keyboardView?.setSuggestions(emptyList())
            return
        }
        val prefix = currentWord.toString()
        if (prefix == lastSuggestPrefix) {
            keyboardView?.setSuggestions(lastSuggestions)
            return
        }
        nextWordMode = false
        ensureDictLoaded()
        val personal = if (settings.learnWordsOn)
            RustCore.personalSuggestSafe(prefix) else emptyList()
        val found = RustCore.suggestSafe(prefix)
        // Gboard-style: exact typed word center, learned words
        // first on the sides, then dictionary completions.
        val result = (listOf(prefix) + personal + found)
            .distinct().take(3)
        lastSuggestPrefix = prefix
        lastSuggestions = result
        keyboardView?.setSuggestions(result)
    }

    // ---------- KeyListener ----------
    override fun onText(text: String) {
        buzz()
        clearUndo() // typing again ends the undo window
        val ic = currentInputConnection ?: return
        lastWasSpace = false
        if (autoShiftArmed && text.length == 1 && text[0].isLetter())
            autoShiftArmed = false // one-shot shift consumed by this letter
        if (banglaMode && text.length == 1 && text[0].isDigit()) {
            // English digits from the number pad's script toggle /
            // quick row: commit directly, never through Avro composing
            commitComposing(ic)
            ic.commitText(text, 1)
            return
        }
        if (banglaMode && text.length == 1 &&
            (text[0] in "০১২৩৪৫৬৭৮৯" || text[0] == '।')) {
            // Bangla digits / dari from the number & punctuation keys:
            // commit directly, never through Avro composing
            commitComposing(ic)
            ic.commitText(text, 1)
            return
        }
        if (banglaMode && text.length == 1 &&
            (text[0].isLetter() || text[0].isDigit() || text[0] in ":^$`,.")) {
            // '.' joins composing: engine renders dari (taka. -> তাকা।)
            // and keeps "..." as "...", exactly like desktop Avro.
            // Preserve case: capitals carry Avro meaning (Shift+T = ট).
            if (sensitiveField) {
                // M5: password chars must never accumulate in the
                // composing buffer; commit each one directly.
                composing.clear()
                clearCurrentWord()
                ic.commitText(text, 1)
                return
            }
            // Cap composing at 64: commit what we have and start a
            // fresh word, so transliteration stays bounded instead
            // of O(n^2) on one endless word. Normal words (< 64
            // roman chars) are unaffected.
            if (composing.length >= MAX_COMPOSING_CHARS) commitComposing(ic)
            composing.append(text)
            updateComposing()
            return
        }
        commitComposing(ic)
        ic.commitText(text, 1)
        if (!banglaMode) {
            if (sensitiveField) {
                // M5: never accumulate password chars for suggestions.
                clearCurrentWord()
            } else if (text.length == 1 && text[0].isLetter()) {
                if (currentWordOverflow) {
                    // Word already outgrew the cap; stay reset (and
                    // suggestion-free) until it ends.
                } else if (currentWord.length >= MAX_COMPOSING_CHARS) {
                    clearCurrentWord()
                    currentWordOverflow = true
                } else {
                    currentWord.append(text.lowercase())
                }
            } else {
                if (currentWord.isNotEmpty()) learnCommitted(currentWord.toString())
                clearCurrentWord()
            }
            updateSuggestions()
        }
    }

    override fun onAlternate(text: String) {
        // base letter already committed on touch-down; replace it
        val ic = currentInputConnection ?: return
        lastWasSpace = false
        if (banglaMode && composing.isNotEmpty()) {
            composing.deleteCharAt(composing.length - 1)
            commitComposing(ic)
            ic.commitText(text, 1)
            return
        }
        ic.deleteSurroundingText(1, 0)
        ic.commitText(text, 1)
        if (currentWord.isNotEmpty()) {
            currentWord.deleteCharAt(currentWord.length - 1)
            updateSuggestions()
        }
    }

    override fun onSpace() {
        buzz()
        clearUndo()
        val ic = currentInputConnection ?: return
        commitComposing(ic)
        val now = System.currentTimeMillis()
        // Double-space -> period + space (dari + space in Bangla),
        // only right after a word/closing punctuation, never after
        // an existing period or at the start of the text.
        // (never read text before the cursor in a password field)
        if (!sensitiveField && settings.doubleSpacePeriodOn && lastWasSpace &&
            now - lastSpaceTime < 600) {
            val before = ic.getTextBeforeCursor(2, 0)?.toString()
            if (before != null && before.length == 2 && before[1] == ' ' &&
                (before[0].isLetterOrDigit() || before[0] in "\"'”’)]}")) {
                ic.deleteSurroundingText(1, 0)
                ic.commitText(if (banglaMode) "। " else ". ", 1)
                lastWasSpace = false
                clearCurrentWord()
                keyboardView?.setSuggestions(emptyList())
                maybeAutoCapitalize()
                return
            }
        }
        ic.commitText(" ", 1)
        lastWasSpace = true
        lastSpaceTime = now
        if (!banglaMode && currentWord.isNotEmpty())
            learnCommitted(currentWord.toString())
        clearCurrentWord()
        if (!showNextWords()) keyboardView?.setSuggestions(emptyList())
        maybeAutoCapitalize()
    }

    override fun onEnter() {
        buzz()
        clearUndo()
        commitComposing()
        if (!banglaMode && currentWord.isNotEmpty())
            learnCommitted(currentWord.toString())
        lastCommittedWord = ""
        clearCurrentWord()
        lastWasSpace = false
        keyboardView?.setSuggestions(emptyList())
        val ic = currentInputConnection ?: return
        val options = currentInputEditorInfo?.imeOptions ?: 0
        val action = options and EditorInfo.IME_MASK_ACTION
        val noEnterAction = options and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
        if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE &&
            action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            ic.commitText("\n", 1)
            maybeAutoCapitalize()
        }
    }

    /**
     * Delete the current selection, if any, without reading it when
     * the tracked indices already prove one exists (the only safe way
     * in a password field). Falls back to asking the editor on a
     * fresh (non-repeat) press in a normal field, in case it never
     * reported the selection. Returns true when a selection was
     * deleted and backspace must not delete anything else.
     */
    private fun deleteSelectionIfAny(ic: InputConnection, repeat: Boolean): Boolean {
        val lo = minOf(selectionStart, selectionEnd)
        val hi = maxOf(selectionStart, selectionEnd)
        if (lo >= 0 && hi > lo) {
            val selected = if (sensitiveField) null else
                try { ic.getSelectedText(0) } catch (_: Exception) { null }
            try { ic.commitText("", 1) } catch (_: Exception) { /* editor gone */ }
            if (!selected.isNullOrEmpty()) pushUndo(selected)
            selectionStart = lo
            selectionEnd = lo
            clearCurrentWord()
            keyboardView?.setSuggestions(emptyList())
            return true
        }
        if (!repeat && !sensitiveField) {
            val selected = try { ic.getSelectedText(0) } catch (_: Exception) { null }
            if (!selected.isNullOrEmpty()) {
                try { ic.commitText("", 1) } catch (_: Exception) { /* editor gone */ }
                pushUndo(selected)
                clearCurrentWord()
                keyboardView?.setSuggestions(emptyList())
                return true
            }
        }
        return false
    }

    /** One hardware-style DEL press; the editor applies its own
     *  grapheme rules. Used where reading text is forbidden
     *  (password fields) or the editor refused a direct delete. */
    private fun sendDeleteKey(ic: InputConnection) {
        val now = SystemClock.uptimeMillis()
        try {
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_DEL, 0))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_DEL, 0))
        } catch (_: Exception) { /* editor gone */ }
    }

    /**
     * Delete exactly one grapheme cluster before the cursor: a Bangla
     * conjunct (ক্ষ), a vowel sign (কি), an emoji with skin tone /
     * variation selector, a ZWJ family, or a flag pair all go in one
     * press, never half a surrogate pair or a dangling combining mark.
     *
     * Reads only a small window before the cursor (64 UTF-16 units,
     * widened x4 up to 1024 only when the cluster touches the window
     * start, i.e. a very long ZWJ/Indic sequence). In a password field
     * the text is never read at all: a DEL key event lets the editor
     * delete one grapheme itself. Editors that cannot report text
     * fall back to deleteSurroundingTextInCodePoints (API 24+; minSdk
     * is 29), which at least never splits a surrogate pair.
     */
    private fun deleteOneGrapheme(ic: InputConnection) {
        if (sensitiveField) {
            sendDeleteKey(ic)
            clearCurrentWord()
            return
        }
        var window = 64
        while (true) {
            val before = try {
                ic.getTextBeforeCursor(window, 0)
            } catch (_: Exception) { null }
            if (before.isNullOrEmpty()) {
                // No readable text (cursor at start, or an editor that
                // does not implement getTextBeforeCursor): delete one
                // code point rather than one UTF-16 unit.
                val ok = try {
                    ic.deleteSurroundingTextInCodePoints(1, 0)
                } catch (_: Exception) { false }
                if (!ok) sendDeleteKey(ic)
                clearCurrentWord()
                keyboardView?.setSuggestions(emptyList())
                return
            }
            val start = GraphemeDelete.lastGraphemeStart(before)
            if (start == 0 && before.length >= window && window < 1024) {
                window *= 4
                continue
            }
            val deleted = before.subSequence(start, before.length)
            val ok = try {
                ic.deleteSurroundingText(before.length - start, 0)
            } catch (_: Exception) { false }
            if (!ok) sendDeleteKey(ic) else pushUndo(deleted)
            // Keep the English suggestion word in sync only when the
            // deleted cluster is the single letter it tracked; any
            // other cluster (emoji, Bangla, punctuation) ends the
            // tracked word. onUpdateSelection reseeds it if needed.
            if (deleted.length == 1 && deleted[0].isLetter() &&
                currentWord.isNotEmpty() &&
                currentWord[currentWord.length - 1] ==
                    deleted[0].lowercaseChar()) {
                currentWord.deleteCharAt(currentWord.length - 1)
                updateSuggestions()
            } else if (currentWord.isNotEmpty()) {
                clearCurrentWord()
                keyboardView?.setSuggestions(emptyList())
            }
            return
        }
    }

    override fun onBackspace(repeat: Boolean) {
        if (!repeat) buzz()
        lastWasSpace = false
        val ic = currentInputConnection ?: return
        if (composing.isNotEmpty()) {
            // Composing holds roman keystrokes only (ASCII), so one
            // char here is exactly one keystroke back.
            composing.deleteCharAt(composing.length - 1)
            updateComposing()
            return
        }
        if (deleteSelectionIfAny(ic, repeat)) return
        deleteOneGrapheme(ic)
    }

    override fun onBackspaceWord() {
        lastWasSpace = false
        val ic = currentInputConnection ?: return
        if (composing.isNotEmpty()) {
            composing.clear()
            updateComposing()
            return
        }
        if (deleteSelectionIfAny(ic, repeat = false)) return
        if (sensitiveField) {
            // Word-delete without reading the password: Ctrl+Backspace
            // lets the editor decide the word boundary. Editors that
            // ignore the modifier delete one grapheme, still safe.
            val now = SystemClock.uptimeMillis()
            try {
                ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_DEL, 0, KeyEvent.META_CTRL_ON))
                ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP,
                    KeyEvent.KEYCODE_DEL, 0, KeyEvent.META_CTRL_ON))
            } catch (_: Exception) { /* editor gone */ }
            clearCurrentWord()
            return
        }
        // Widen the window when the word runs past it, so a long word
        // is deleted whole instead of in 64-char bites (bounded).
        var window = 64
        while (true) {
            val before = try {
                ic.getTextBeforeCursor(window, 0)
            } catch (_: Exception) { null } ?: return
            if (before.isEmpty()) return
            var i = before.length
            while (i > 0 && before[i - 1].isWhitespace()) i--
            while (i > 0 && !before[i - 1].isWhitespace()) i--
            if (i == 0 && before.length >= window && window < 1024) {
                window *= 4
                continue
            }
            val deletedWord = before.subSequence(i, before.length)
            val ok = try {
                ic.deleteSurroundingText(before.length - i, 0)
            } catch (_: Exception) { false }
            if (ok) pushUndo(deletedWord)
            clearCurrentWord()
            keyboardView?.setSuggestions(emptyList())
            return
        }
    }

    override fun onSuggestion(word: String) {
        buzz()
        clearUndo()
        lastWasSpace = false
        val ic = currentInputConnection ?: return
        if (nextWordMode) {
            // Predicted next word: insert as-is, then chain the
            // prediction for the word after it.
            nextWordMode = false
            ic.commitText("$word ", 1)
            learnCommitted(word)
            clearCurrentWord()
            if (!showNextWords()) keyboardView?.setSuggestions(emptyList())
            maybeAutoCapitalize()
            return
        }
        if (banglaMode) {
            // commitText replaces the composing region; no
            // deleteSurroundingText (currentWord is English-only)
            composing.clear()
            lastBnPrefix = null
            ic.commitText("$word ", 1)
            learnCommitted(word)
            keyboardView?.setComposingPreview("")
            if (!showNextWords()) keyboardView?.setSuggestions(emptyList())
            return
        }
        if (currentWord.isNotEmpty()) ic.deleteSurroundingText(currentWord.length, 0)
        ic.commitText("$word ", 1)
        learnCommitted(word)
        clearCurrentWord()
        if (!showNextWords()) keyboardView?.setSuggestions(emptyList())
    }

    override fun previewText(text: String): String {
        if (!banglaMode || text.length != 1 || !text[0].isLetter()) return text
        // Show the Bangla result of adding this letter to the composing word:
        // the changed tail of the transliteration (e.g. ট for Shift+T).
        val before = if (composing.isEmpty()) "" else RustCore.transliterateSafe(composing.toString())
        val after = RustCore.transliterateSafe(composing.toString() + text)
        var i = 0
        while (i < minOf(before.length, after.length) && before[i] == after[i]) i++
        val tail = after.substring(i)
        return if (tail.isEmpty()) after else tail
    }

    override fun onLanguageToggle() {
        buzz()
        lastWasSpace = false
        commitComposing()
        banglaMode = !banglaMode
        clearCurrentWord()
        lastSuggestPrefix = null
        lastBnPrefix = null
        keyboardView?.let {
            it.setBanglaMode(banglaMode)
            it.setSuggestions(emptyList())
            it.setComposingPreview("")
        }
        // toolbar labels / number-row digits / dari key follow the mode
        keyboardView?.invalidate()
    }

    // ---------- toolbar ----------
    override fun onOpenSettings() {
        buzz()
        try {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) { /* settings unavailable */ }
    }

    override fun onCycleTheme() {
        buzz()
        val next = (settings.themeIndex + 1) % KbSettings.THEME_NAMES.size
        settings = settings.copy(themeIndex = next)
        KbSettings.save(this, settings)
        keyboardView?.applySettings(settings)
        Toast.makeText(this,
            "Theme: " + KbSettings.THEME_NAMES[next],
            Toast.LENGTH_SHORT).show()
    }

    override fun onVoiceInput() {
        buzz()
        // No dictation into a password field: the recognizer would
        // speak/show the password and the result must never be parked.
        if (sensitiveField) {
            Toast.makeText(this,
                "Voice input is off in password fields",
                Toast.LENGTH_SHORT).show()
            return
        }
        commitComposing()
        voiceOriginFieldKey = currentFieldKey
        // Mirror the origin in VoiceBridge so the check survives a
        // service recreation while the recognizer is open.
        VoiceBridge.originFieldKey = currentFieldKey
        try {
            startActivity(Intent(this, VoiceInputActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(VoiceInputActivity.EXTRA_LANG,
                    if (banglaMode) "bn-BD" else "en-US")
                .putExtra(VoiceInputActivity.EXTRA_BANGLA, banglaMode))
        } catch (_: Exception) {
            clearVoiceOrigin()
            Toast.makeText(this,
                "Voice input is not available",
                Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearVoiceOrigin() {
        voiceOriginFieldKey = null
        VoiceBridge.originFieldKey = null
    }

    private fun commitVoiceText(text: String) {
        // A result dictated for one field must never land in another,
        // and never in a password field (M1). Drop it instead of
        // parking it for some later field. The origin is read from
        // VoiceBridge too, so a service recreated mid-recognition
        // still knows which field dictated this.
        if (sensitiveField) {
            clearVoiceOrigin()
            return
        }
        val origin = voiceOriginFieldKey ?: VoiceBridge.originFieldKey
        if (origin != null && origin != currentFieldKey) {
            clearVoiceOrigin()
            return
        }
        val ic = currentInputConnection
        if (ic == null) {
            // Park with a timestamp; onStartInputView drops it if it
            // has gone stale by the time a field is ready (M10). The
            // origin stays set so the parked result is still checked
            // against the field that eventually opens.
            VoiceBridge.park(text)
            return
        }
        clearVoiceOrigin()
        commitComposing(ic)
        lastWasSpace = false
        try {
            ic.commitText(if (text.endsWith(" ")) text else "$text ", 1)
        } catch (_: Exception) { /* editor gone: drop the result */ }
        clearCurrentWord()
        keyboardView?.setSuggestions(emptyList())
        maybeAutoCapitalize()
    }

    // ---------- clipboard panel ----------
    override fun onClipboardOpen() {
        // Pick up an external clear/disable before showing anything.
        settings = KbSettings.load(this)
        keyboardView?.applySettings(settings)
        loadClipHistory()
        syncClipboard()
        pushClipItemsToView()
    }

    override fun onClipboardPaste(text: String) {
        buzz()
        val ic = currentInputConnection ?: return
        commitComposing(ic)
        lastWasSpace = false
        ic.commitText(text, 1)
        clearCurrentWord()
        keyboardView?.setSuggestions(emptyList())
        maybeAutoCapitalize()
    }

    override fun onClipboardDelete(text: String) {
        buzz()
        // Explicit long-press delete removes even a pinned item;
        // pin protects from auto-clear and clear-all, not from the
        // user's own delete gesture.
        clipHistory.removeAll { it.text == text }
        saveClipHistory()
    }

    override fun onClipboardClear() {
        buzz()
        clipHistory.removeAll { !it.pinned } // pinned survive clear-all
        saveClipHistory()
    }

    override fun onClipboardTogglePin(text: String) {
        buzz()
        val item = clipHistory.firstOrNull { it.text == text } ?: return
        if (!item.pinned &&
            !RustCore.clipCanPinSafe(clipHistory.count { it.pinned })) {
            Toast.makeText(this,
                "Pin limit reached (8). Unpin one first.",
                Toast.LENGTH_SHORT).show()
            return
        }
        item.pinned = !item.pinned
        saveClipHistory()
    }

    // ---------- hold-C copy / hold-V paste ----------
    /**
     * Copy the current selection (hold C, fires directly at the
     * hold threshold — no popup). Blocked in password/sensitive
     * fields — the selected text there is never read.
     *
     * Reliable path first: read the selection and set the clip
     * directly. The editor's own copy action
     * (performContextMenuAction) is only a fallback for a huge
     * selection, because some editors report success without
     * actually copying, and tracked selection indices can be
     * stale (selection made before this keyboard opened), so a
     * known-empty index pair must not veto a real selection.
     * Composing is NOT committed first: commitText would replace
     * the very selection being copied. Clipboard history still
     * only collects when the user opted in, via syncClipboard's
     * existing gates.
     */
    override fun onCopySelection() {
        if (sensitiveField) {
            Toast.makeText(this,
                "Copy is off in password fields",
                Toast.LENGTH_SHORT).show()
            return
        }
        val ic = currentInputConnection ?: return
        val lo = minOf(selectionStart, selectionEnd)
        val hi = maxOf(selectionStart, selectionEnd)
        val trackedLen = if (lo >= 0 && hi > lo) hi - lo else 0
        // Huge tracked selection: let the editor copy it so the
        // text is never materialised in this process.
        if (trackedLen > MAX_COPY_CHARS) {
            val copied = try {
                ic.performContextMenuAction(android.R.id.copy)
            } catch (_: Exception) { false }
            if (copied) {
                buzz()
                syncClipboard()
                Toast.makeText(this,
                    "Copied",
                    Toast.LENGTH_SHORT).show()
                return
            }
            // fall through to the direct read (capped below)
        }
        val selected = try { ic.getSelectedText(0) } catch (_: Exception) { null }
        if (selected.isNullOrEmpty()) {
            // Direct read found nothing; if indices claim a
            // selection, give the editor action one chance.
            if (trackedLen > 0) {
                val copied = try {
                    ic.performContextMenuAction(android.R.id.copy)
                } catch (_: Exception) { false }
                if (copied) {
                    buzz()
                    syncClipboard()
                    Toast.makeText(this,
                        "Copied",
                        Toast.LENGTH_SHORT).show()
                    return
                }
            }
            Toast.makeText(this,
                "Select text first",
                Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val cm = clipboardManager
                ?: getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("HalkaBoard",
                selected.subSequence(0,
                    minOf(selected.length, MAX_COPY_CHARS))))
        } catch (_: Exception) { return }
        buzz()
        syncClipboard()
        Toast.makeText(this,
            "Copied",
            Toast.LENGTH_SHORT).show()
    }

    /**
     * Paste the system clipboard (hold V). Blocked in password/
     * sensitive fields. Plain/HTML text only — URI/Intent clips
     * are not read (content-provider I/O on the main thread can
     * block; same rule as clipboard history). Length is capped
     * before copying so a giant clip cannot hang a 2 GB phone.
     */
    override fun onPasteClipboard() {
        if (sensitiveField) {
            Toast.makeText(this,
                "Paste is off in password fields",
                Toast.LENGTH_SHORT).show()
            return
        }
        val ic = currentInputConnection ?: return
        val text = try {
            val cm = clipboardManager
                ?: getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = cm?.primaryClip
            if (clip == null || clip.itemCount == 0) null
            else {
                val item = clip.getItemAt(0)
                val raw = item.text ?: item.htmlText?.let { html ->
                    val slice = html.substring(0,
                        minOf(html.length, MAX_PASTE_CHARS * 2))
                    if (Build.VERSION.SDK_INT >= 24)
                        Html.fromHtml(slice, Html.FROM_HTML_MODE_LEGACY)
                    else @Suppress("DEPRECATION") Html.fromHtml(slice)
                }
                raw?.subSequence(0, minOf(raw.length, MAX_PASTE_CHARS))
                    ?.toString()
            }
        } catch (_: Exception) { null }
        if (text.isNullOrEmpty()) {
            Toast.makeText(this,
                "Clipboard is empty",
                Toast.LENGTH_SHORT).show()
            return
        }
        buzz()
        commitComposing(ic)
        lastWasSpace = false
        try { ic.commitText(text, 1) } catch (_: Exception) { return }
        clearCurrentWord()
        keyboardView?.setSuggestions(emptyList())
        maybeAutoCapitalize()
    }

    // ---------- spacebar swipe ----------
    override fun onCursorMoveTracked(steps: Int, removeSpace: Boolean,
                                     outcome: CursorMoveOutcome) {
        // The DPAD delta cannot be measured reliably here:
        // sendKeyEvent selection updates arrive asynchronously via
        // onUpdateSelection, and reading the editor text to measure
        // would break password-field privacy. So known stays false
        // (view reverses issued steps, consistency-gated) — but
        // whether the touch-down space was really deleted IS known
        // exactly, and the view honours that report on its own.
        outcome.known = false
        outcome.actualDelta = steps
        outcome.spaceRemoved = cursorMove(steps, removeSpace)
    }

    override fun onCursorMove(steps: Int, removeSpace: Boolean) {
        cursorMove(steps, removeSpace)
    }

    /** Returns true iff the touch-down space was actually deleted. */
    private fun cursorMove(steps: Int, removeSpace: Boolean): Boolean {
        val ic = currentInputConnection ?: return false
        var removed = false
        if (removeSpace) {
            // Take back the space committed on touch-down — but only
            // if it really landed: some fields (e.g. numeric) reject
            // the space, and deleting blindly would eat a digit.
            // Never read the char in a password field; there the
            // space (if accepted) simply stays and the cursor moves.
            if (!sensitiveField &&
                ic.getTextBeforeCursor(1, 0)?.toString() == " ") {
                removed = ic.deleteSurroundingText(1, 0)
            }
            lastWasSpace = false
        }
        val keyCode = if (steps > 0) KeyEvent.KEYCODE_DPAD_RIGHT
            else KeyEvent.KEYCODE_DPAD_LEFT
        repeat(minOf(kotlin.math.abs(steps), 50)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
        return removed
    }

    private companion object {
        const val MAX_CLIP_HISTORY = 10
        const val MAX_CLIP_CHARS = 2000
        const val MAX_COMPOSING_CHARS = 64
        // Hold-C/V caps: far above any normal copy/paste, low
        // enough that one giant clip cannot hang a 2 GB phone.
        const val MAX_COPY_CHARS = 100_000
        const val MAX_PASTE_CHARS = 100_000
    }
}

/**
 * Pure grapheme-cluster boundary logic for backspace (no Android
 * types, so it is unit-testable on the JVM — see
 * app/src/test/.../GraphemeDeleteTest.kt).
 *
 * Why not java.text.BreakIterator? Its character instance follows
 * Unicode text segmentation only as far as the platform ICU version
 * does: ZWJ emoji sequences and regional-indicator flag pairs are
 * split by older ICU data, which would leave half a family/flag
 * behind. This small backward scan implements the extended grapheme
 * rules that matter for a keyboard deterministically, with no
 * dependency and two bounded IntArrays per press:
 *  - combining/spacing marks (Mn/Mc/Me) join their base: কি, বাংলা
 *  - Indic virama/linker joins the consonant before it, so a whole
 *    conjunct goes at once: ক্ষ, স্ত্রী
 *  - ZWJ joins both sides (👨‍👩‍👧‍👦, ক্‍ষ); ZWNJ joins only what
 *    precedes it, so ক্‌ + ষ stays two clusters as intended
 *  - emoji skin tones, variation selectors, tag characters and the
 *    keycap mark join their base: 👍🏽, ❤️, 1️⃣
 *  - regional indicators pair up: 🇧🇩 (a lone third indicator is its
 *    own cluster)
 *  - CR LF is one cluster; Hangul jamo sequences stay together
 */
internal object GraphemeDelete {

    private const val ZWJ = 0x200D
    private const val ZWNJ = 0x200C

    // Indic virama / linker code points: no break after these, so
    // the consonant before the virama belongs to the same cluster
    // as the consonant after it. (The virama itself is a combining
    // mark and joins its own base via the mark rule.)
    private val VIRAMAS = intArrayOf(
        0x094D, // Devanagari
        0x09CD, // Bengali
        0x0A4D, // Gurmukhi
        0x0ACD, // Gujarati
        0x0B4D, // Oriya
        0x0BCD, // Tamil
        0x0C4D, // Telugu
        0x0CCD, // Kannada
        0x0D4D, // Malayalam
        0x0DCA, // Sinhala
        0x1039, // Myanmar
        0x17D2, // Khmer coeng
        0x1B45, // Balinese adeg adeg
        0xA98B, // Javanese pangkon
        0xA9C0, // Myanmar (extended)
        0xAAF6  // Meetei Mayek virama
    )

    private fun isRegionalIndicator(cp: Int): Boolean =
        cp in 0x1F1E6..0x1F1FF

    /** Code points that never start a cluster: they join the base
     *  before them. */
    private fun joinsPrevious(cp: Int): Boolean {
        if (cp == ZWJ || cp == ZWNJ) return true
        if (cp in 0xFE00..0xFE0F) return true        // variation selectors
        if (cp in 0xE0100..0xE01EF) return true      // variation selectors suppl.
        if (cp in 0x1F3FB..0x1F3FF) return true      // emoji skin tones
        if (cp in 0xE0020..0xE007F) return true      // tag characters
        if (cp == 0xFF9E || cp == 0xFF9F) return true // halfwidth voiced marks
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt() // incl. keycap U+20E3
    }

    private fun isVirama(cp: Int): Boolean {
        for (v in VIRAMAS) if (v == cp) return true
        return false
    }

    // Hangul jamo classes (GB6-GB8), kept minimal.
    private fun hangulClass(cp: Int): Int = when (cp) {
        in 0x1100..0x115F, in 0xA960..0xA97C -> 1 // L
        in 0x1160..0x11A7, in 0xD7B0..0xD7C6 -> 2 // V
        in 0x11A8..0x11FF, in 0xD7FB..0xD7FF -> 3 // T
        in 0xAC00..0xD7A3 -> if ((cp - 0xAC00) % 28 == 0) 4 else 5 // LV / LVT
        else -> 0
    }

    private fun hangulJoins(prev: Int, cur: Int): Boolean {
        val p = hangulClass(prev)
        val c = hangulClass(cur)
        if (p == 0 || c == 0) return false
        return (p == 1 && (c == 1 || c == 2 || c == 4 || c == 5)) ||
            ((p == 4 || p == 2) && (c == 2 || c == 3)) ||
            ((p == 5 || p == 3) && c == 3)
    }

    /**
     * UTF-16 index where the last grapheme cluster of [text] starts,
     * or text.length when [text] is empty. The cluster length in
     * UTF-16 units is `text.length - lastGraphemeStart(text)`, which
     * is exactly what deleteSurroundingText expects.
     */
    fun lastGraphemeStart(text: CharSequence): Int {
        val len = text.length
        if (len == 0) return 0
        // Decode code points with their UTF-16 offsets. The caller
        // passes a bounded window, so these arrays stay tiny.
        val cps = IntArray(len)
        val offsets = IntArray(len)
        var count = 0
        var i = 0
        while (i < len) {
            val cp = Character.codePointAt(text, i)
            cps[count] = cp
            offsets[count] = i
            count++
            i += Character.charCount(cp)
        }
        var start = count - 1
        // CR LF is a single cluster.
        if (cps[start] == 0x0A && start > 0 && cps[start - 1] == 0x0D) {
            return offsets[start - 1]
        }
        // Regional indicators pair from the start of the run: an even
        // run ends in a pair, an odd run ends in a lone indicator.
        if (isRegionalIndicator(cps[start])) {
            var run = 0
            var j = start
            while (j >= 0 && isRegionalIndicator(cps[j])) {
                run++
                j--
            }
            if (run % 2 == 0) start -= 1
            // A flag can still be glued to what precedes it by ZWJ;
            // fall through to the general scan from the pair start.
            if (start == 0 || cps[start - 1] != ZWJ) return offsets[start]
        }
        // General backward scan: keep extending the cluster leftwards
        // while a no-break rule applies between prev and the current
        // cluster head.
        while (start > 0) {
            val head = cps[start]
            val prev = cps[start - 1]
            val join = joinsPrevious(head) || // mark/modifier/ZWJ head
                prev == ZWJ ||               // ZWJ sequence: 👨‍👩
                isVirama(prev) ||            // conjunct: ক + ্ + ষ
                hangulJoins(prev, head)
            if (!join) break
            start--
        }
        return offsets[start]
    }

    /** [text] with its last grapheme cluster removed (test helper). */
    fun deleteLastGrapheme(text: String): String =
        text.substring(0, lastGraphemeStart(text))
}
