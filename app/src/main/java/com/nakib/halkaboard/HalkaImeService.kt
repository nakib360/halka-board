package com.nakib.halkaboard

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import org.json.JSONArray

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
    // Field identity for auto-pad: manual ABC/123 switch is respected
    // until the user moves to a different field.
    private var lastFieldKey: String? = null
    private var sensitiveField = false // password field: no suggestions/clip learning
    private val composing = StringBuilder() // roman letters in Bangla mode
    private val currentWord = StringBuilder() // english word for suggestions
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

    // double-space -> period tracking
    private var lastWasSpace = false
    private var lastSpaceTime = 0L

    // clipboard history (local prefs only, newest first, max 10)
    private var clipboardManager: ClipboardManager? = null
    private val clipHistory = mutableListOf<String>()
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
        clipboardManager?.removePrimaryClipChangedListener(clipListener)
        if (VoiceBridge.callback === voiceCallback) VoiceBridge.callback = null
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        val view = KeyboardView(this)
        view.listener = this
        if (banglaMode) view.setBanglaMode(true)
        view.setClipboardItems(clipHistory.toList())
        keyboardView = view
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // re-read settings every open so app changes apply live
        settings = KbSettings.load(this)
        keyboardView?.applySettings(settings)
        if (Build.VERSION.SDK_INT >= 26 && settings.vibrationMs > 0) {
            buzzEffect = VibrationEffect.createOneShot(
                settings.vibrationMs.toLong(), VibrationEffect.DEFAULT_AMPLITUDE)
        }
        composing.clear()
        currentWord.clear()
        lastWasSpace = false
        lastSuggestPrefix = null
        lastBnPrefix = null
        keyboardView?.setSuggestions(emptyList())
        keyboardView?.setComposingPreview("")
        // catch copies made while the keyboard was hidden (Android 10+
        // only lets the focused IME read the clipboard), and any voice
        // result that arrived while we had no input connection
        syncClipboard()
        VoiceBridge.pendingText?.let {
            VoiceBridge.pendingText = null
            commitVoiceText(it)
        }
        // adaptive enter key: Search/Go/Send/Done/Next/Enter per editor
        val action = info?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
        val noEnterAction = (info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
        keyboardView?.setEnterAction(if (noEnterAction) EditorInfo.IME_ACTION_NONE else action)
        // Auto-select layout by field type: number (incl. numeric
        // password), phone and datetime fields open the number pad;
        // text fields (incl. text password) get letters. A manual
        // ABC/123 switch is respected until the field changes.
        val inputType = info?.inputType ?: 0
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val numericField = inputClass == InputType.TYPE_CLASS_NUMBER ||
            inputClass == InputType.TYPE_CLASS_PHONE ||
            inputClass == InputType.TYPE_CLASS_DATETIME
        sensitiveField = numericField &&
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD ||
            inputClass == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        val fieldKey = listOf(
            info?.packageName, info?.fieldId, inputType, info?.imeOptions,
            info?.hintText, info?.label
        ).joinToString("|")
        if (fieldKey != lastFieldKey) {
            lastFieldKey = fieldKey
            if (numericField && settings.autoNumberPadOn) {
                if (keyboardView?.mode != KbMode.NUMPAD)
                    keyboardView?.setMode(KbMode.NUMPAD)
            } else if (keyboardView?.mode == KbMode.NUMPAD) {
                keyboardView?.setMode(KbMode.ALPHA)
            }
        }
        if (sensitiveField) keyboardView?.setSuggestions(emptyList())
        // seed current word from text before cursor so suggestions work mid-word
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
        if (currentWord.isEmpty()) maybeAutoCapitalize()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        keyboardView?.dismissPopups()
        commitComposing()
        super.onFinishInputView(finishingInput)
    }

    override fun onFinishInput() {
        commitComposing()
        currentWord.clear()
        super.onFinishInput()
    }

    override fun onWindowHidden() {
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
        if (composing.isEmpty() && !banglaMode) {
            // reseed suggestion word after cursor jump
            val before = currentInputConnection?.getTextBeforeCursor(32, 0)
            currentWord.clear()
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
        if (banglaMode || !settings.autoCapitalizeOn) return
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
            keyboardView?.setAutoShift()
            return
        }
        if (!before.endsWith(" ")) return
        // sentence end, allowing closing quotes/brackets: . " ' ” ’ ) ] }
        var i = before.length - 2
        while (i >= 0 && before[i] in "\"'”’)]}") i--
        if (i >= 0 && before[i] in ".!?…।") keyboardView?.setAutoShift()
    }

    // ---------- clipboard history (local only) ----------
    private fun loadClipHistory() {
        val raw = getSharedPreferences(KbSettings.PREFS, Context.MODE_PRIVATE)
            .getString("clip_history", null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until minOf(arr.length(), 10)) {
                val s = arr.optString(i)
                if (s.isNotEmpty()) clipHistory.add(s)
            }
        } catch (_: Exception) { /* corrupt history: start fresh */ }
    }

    private fun saveClipHistory() {
        val arr = JSONArray()
        for (s in clipHistory) arr.put(s)
        getSharedPreferences(KbSettings.PREFS, Context.MODE_PRIVATE).edit()
            .putString("clip_history", arr.toString()).apply()
        keyboardView?.setClipboardItems(clipHistory.toList())
    }

    private fun syncClipboard() {
        if (!settings.clipboardOn || sensitiveField) return
        try {
            val clip = clipboardManager?.primaryClip ?: return
            if (clip.itemCount == 0) return
            // respect clips the source app marked sensitive (passwords)
            val sensitive = clip.description?.extras
                ?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
            if (sensitive) return
            val text = clip.getItemAt(0).coerceToText(this)?.toString() ?: return
            if (text.isBlank()) return
            val capped = if (text.length > 2000) text.substring(0, 2000) else text
            if (clipHistory.firstOrNull() == capped) return
            clipHistory.remove(capped)
            clipHistory.add(0, capped)
            while (clipHistory.size > 10) clipHistory.removeAt(clipHistory.size - 1)
            saveClipHistory()
        } catch (_: Exception) { /* clipboard may be unavailable */ }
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
                    val result = (listOf(bn) + RustCore.suggestBanglaSafe(roman)).take(3)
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

    private fun commitComposing() {
        if (composing.isEmpty()) return
        val ic = currentInputConnection ?: return
        ic.commitText(RustCore.transliterateSafe(composing.toString()), 1)
        composing.clear()
        lastBnPrefix = null
        keyboardView?.setComposingPreview("")
        keyboardView?.setSuggestions(emptyList())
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
        val found = RustCore.suggestSafe(prefix)
        // Gboard-style: the exact typed word first, then completions
        val result = if (found.firstOrNull() == prefix) found
            else (listOf(prefix) + found.filter { it != prefix }).take(3)
        lastSuggestPrefix = prefix
        lastSuggestions = result
        keyboardView?.setSuggestions(result)
    }

    // ---------- KeyListener ----------
    override fun onText(text: String) {
        buzz()
        val ic = currentInputConnection ?: return
        lastWasSpace = false
        if (banglaMode && text.length == 1 && text[0].isDigit()) {
            // English digits from the number pad's script toggle /
            // quick row: commit directly, never through Avro composing
            commitComposing()
            ic.commitText(text, 1)
            return
        }
        if (banglaMode && text.length == 1 &&
            (text[0] in "০১২৩৪৫৬৭৮৯" || text[0] == '।')) {
            // Bangla digits / dari from the number & punctuation keys:
            // commit directly, never through Avro composing
            commitComposing()
            ic.commitText(text, 1)
            return
        }
        if (banglaMode && text.length == 1 &&
            (text[0].isLetter() || text[0].isDigit() || text[0] in ":^$`,.")) {
            // '.' joins composing: engine renders dari (taka. -> তাকা।)
            // and keeps "..." as "...", exactly like desktop Avro.
            // Preserve case: capitals carry Avro meaning (Shift+T = ট).
            composing.append(text)
            updateComposing()
            return
        }
        commitComposing()
        ic.commitText(text, 1)
        if (!banglaMode) {
            if (text.length == 1 && text[0].isLetter()) {
                currentWord.append(text.lowercase())
            } else {
                currentWord.clear()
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
            commitComposing()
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
        val ic = currentInputConnection ?: return
        commitComposing()
        val now = System.currentTimeMillis()
        // Double-space -> period + space (dari + space in Bangla),
        // only right after a word/closing punctuation, never after
        // an existing period or at the start of the text.
        if (settings.doubleSpacePeriodOn && lastWasSpace && now - lastSpaceTime < 600) {
            val before = ic.getTextBeforeCursor(2, 0)?.toString()
            if (before != null && before.length == 2 && before[1] == ' ' &&
                (before[0].isLetterOrDigit() || before[0] in "\"'”’)]}")) {
                ic.deleteSurroundingText(1, 0)
                ic.commitText(if (banglaMode) "। " else ". ", 1)
                lastWasSpace = false
                currentWord.clear()
                keyboardView?.setSuggestions(emptyList())
                maybeAutoCapitalize()
                return
            }
        }
        ic.commitText(" ", 1)
        lastWasSpace = true
        lastSpaceTime = now
        currentWord.clear()
        keyboardView?.setSuggestions(emptyList())
        maybeAutoCapitalize()
    }

    override fun onEnter() {
        buzz()
        commitComposing()
        currentWord.clear()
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

    override fun onBackspace(repeat: Boolean) {
        if (!repeat) buzz()
        lastWasSpace = false
        val ic = currentInputConnection ?: return
        if (composing.isNotEmpty()) {
            composing.deleteCharAt(composing.length - 1)
            updateComposing()
            return
        }
        if (!repeat) {
            val selected = ic.getSelectedText(0)
            if (!selected.isNullOrEmpty()) {
                ic.commitText("", 1)
                currentWord.clear()
                keyboardView?.setSuggestions(emptyList())
                return
            }
        }
        ic.deleteSurroundingText(1, 0)
        if (currentWord.isNotEmpty()) {
            currentWord.deleteCharAt(currentWord.length - 1)
            updateSuggestions()
        }
    }

    override fun onBackspaceWord() {
        lastWasSpace = false
        val ic = currentInputConnection ?: return
        if (composing.isNotEmpty()) {
            composing.clear()
            updateComposing()
            return
        }
        val before = ic.getTextBeforeCursor(64, 0) ?: return
        if (before.isEmpty()) return
        var i = before.length
        while (i > 0 && before[i - 1].isWhitespace()) i--
        while (i > 0 && !before[i - 1].isWhitespace()) i--
        ic.deleteSurroundingText(before.length - i, 0)
        currentWord.clear()
        keyboardView?.setSuggestions(emptyList())
    }

    override fun onSuggestion(word: String) {
        buzz()
        lastWasSpace = false
        val ic = currentInputConnection ?: return
        if (banglaMode) {
            // commitText replaces the composing region; no
            // deleteSurroundingText (currentWord is English-only)
            composing.clear()
            lastBnPrefix = null
            ic.commitText("$word ", 1)
            keyboardView?.setComposingPreview("")
            keyboardView?.setSuggestions(emptyList())
            return
        }
        if (currentWord.isNotEmpty()) ic.deleteSurroundingText(currentWord.length, 0)
        ic.commitText("$word ", 1)
        currentWord.clear()
        keyboardView?.setSuggestions(emptyList())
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
        currentWord.clear()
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
            (if (banglaMode) "থিম: " else "Theme: ") + KbSettings.THEME_NAMES[next],
            Toast.LENGTH_SHORT).show()
    }

    override fun onVoiceInput() {
        buzz()
        commitComposing()
        try {
            startActivity(Intent(this, VoiceInputActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(VoiceInputActivity.EXTRA_LANG,
                    if (banglaMode) "bn-BD" else "en-US")
                .putExtra(VoiceInputActivity.EXTRA_BANGLA, banglaMode))
        } catch (_: Exception) {
            Toast.makeText(this,
                if (banglaMode) "ভয়েস ইনপুট পাওয়া যাচ্ছে না"
                else "Voice input is not available",
                Toast.LENGTH_SHORT).show()
        }
    }

    private fun commitVoiceText(text: String) {
        val ic = currentInputConnection
        if (ic == null) {
            VoiceBridge.pendingText = text
            return
        }
        commitComposing()
        lastWasSpace = false
        ic.commitText(if (text.endsWith(" ")) text else "$text ", 1)
        currentWord.clear()
        keyboardView?.setSuggestions(emptyList())
        maybeAutoCapitalize()
    }

    // ---------- clipboard panel ----------
    override fun onClipboardOpen() {
        syncClipboard()
        keyboardView?.setClipboardItems(clipHistory.toList())
    }

    override fun onClipboardPaste(text: String) {
        buzz()
        val ic = currentInputConnection ?: return
        commitComposing()
        lastWasSpace = false
        ic.commitText(text, 1)
        currentWord.clear()
        keyboardView?.setSuggestions(emptyList())
        maybeAutoCapitalize()
    }

    override fun onClipboardDelete(text: String) {
        buzz()
        clipHistory.remove(text)
        saveClipHistory()
    }

    override fun onClipboardClear() {
        buzz()
        clipHistory.clear()
        saveClipHistory()
    }

    // ---------- spacebar swipe ----------
    override fun onCursorMove(steps: Int, removeSpace: Boolean) {
        val ic = currentInputConnection ?: return
        if (removeSpace) {
            // take back the space committed on touch-down
            ic.deleteSurroundingText(1, 0)
            lastWasSpace = false
        }
        val keyCode = if (steps > 0) KeyEvent.KEYCODE_DPAD_RIGHT
            else KeyEvent.KEYCODE_DPAD_LEFT
        repeat(minOf(kotlin.math.abs(steps), 50)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }
}
