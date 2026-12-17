package com.nakib.halkaboard

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.View
import android.view.inputmethod.EditorInfo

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
    private val composing = StringBuilder() // roman letters in Bangla mode
    private val currentWord = StringBuilder() // english word for suggestions
    private var vibrator: Vibrator? = null
    private var buzzEffect: VibrationEffect? = null
    private var settings = KbSettings()

    // suggestion cache: avoid JNI call when prefix unchanged
    private var lastSuggestPrefix: String? = null
    private var lastSuggestions: List<String> = emptyList()

    override fun onCreate() {
        super.onCreate()
        vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        if (Build.VERSION.SDK_INT >= 26) {
            buzzEffect = VibrationEffect.createOneShot(8, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        RustCore.transliterateSafe("ami") // warm up Rust core
    }

    override fun onCreateInputView(): View {
        val view = KeyboardView(this)
        view.listener = this
        if (banglaMode) view.setBanglaMode(true)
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
        lastSuggestPrefix = null
        keyboardView?.setSuggestions(emptyList())
        keyboardView?.setComposingPreview("")
        // adaptive enter key: Search/Go/Send/Done/Next/Enter per editor
        val action = info?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
        val noEnterAction = (info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
        keyboardView?.setEnterAction(if (noEnterAction) EditorInfo.IME_ACTION_NONE else action)
        // seed current word from text before cursor so suggestions work mid-word
        if (!banglaMode) {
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

    // ---------- composing (Bangla) ----------
    private fun updateComposing() {
        val ic = currentInputConnection ?: return
        if (composing.isEmpty()) {
            ic.setComposingText("", 1)
            keyboardView?.setComposingPreview("")
        } else {
            val bn = RustCore.transliterateSafe(composing.toString())
            ic.setComposingText(bn, 1)
            keyboardView?.setComposingPreview(bn)
        }
    }

    private fun commitComposing() {
        if (composing.isEmpty()) return
        val ic = currentInputConnection ?: return
        ic.commitText(RustCore.transliterateSafe(composing.toString()), 1)
        composing.clear()
        keyboardView?.setComposingPreview("")
    }

    // ---------- suggestions (English) ----------
    private fun updateSuggestions() {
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
        ic.commitText(" ", 1)
        currentWord.clear()
        keyboardView?.setSuggestions(emptyList())
    }

    override fun onEnter() {
        buzz()
        commitComposing()
        currentWord.clear()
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
        }
    }

    override fun onBackspace(repeat: Boolean) {
        if (!repeat) buzz()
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
        val ic = currentInputConnection ?: return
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
        commitComposing()
        banglaMode = !banglaMode
        currentWord.clear()
        lastSuggestPrefix = null
        keyboardView?.let {
            it.setBanglaMode(banglaMode)
            it.setSuggestions(emptyList())
            it.setComposingPreview("")
        }
    }
}
