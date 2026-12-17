package com.nakib.halkaboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo

/**
 * HalkaBoard IME service. Thin Kotlin layer over the Rust core.
 * Bangla mode: roman keystrokes accumulate as composing text and are
 * transliterated live by Rust (Avro-style); space/punctuation commits.
 */
class HalkaImeService : InputMethodService(), KeyListener {

    private var keyboardView: KeyboardView? = null
    private var banglaMode = false
    private val composing = StringBuilder() // roman letters in Bangla mode
    private val currentWord = StringBuilder() // english word for suggestions
    private var vibrator: Vibrator? = null

    override fun onCreate() {
        super.onCreate()
        vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        // warm up Rust core
        RustCore.transliterateSafe("ami")
    }

    override fun onCreateInputView(): View {
        val view = KeyboardView(this)
        view.listener = this
        view.banglaMode = banglaMode
        keyboardView = view
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        composing.clear()
        currentWord.clear()
        keyboardView?.setSuggestions(emptyList())
        keyboardView?.setComposingPreview("")
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        commitComposing()
        super.onFinishInputView(finishingInput)
    }

    private fun buzz() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator?.vibrate(VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION") vibrator?.vibrate(12)
            }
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
        if (banglaMode || currentWord.length < 2) {
            keyboardView?.setSuggestions(emptyList())
            return
        }
        keyboardView?.setSuggestions(RustCore.suggestSafe(currentWord.toString()))
    }

    // ---------- KeyListener ----------
    override fun onText(text: String) {
        buzz()
        val ic = currentInputConnection ?: return
        if (banglaMode && text.length == 1 && text[0].isLetter()) {
            composing.append(text.lowercase())
            updateComposing()
            return
        }
        // punctuation commits composing first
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
        val ic = currentInputConnection ?: return
        val action = currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: 0
        if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            ic.commitText("\n", 1)
        }
    }

    override fun onBackspace() {
        val ic = currentInputConnection ?: return
        if (composing.isNotEmpty()) {
            composing.deleteCharAt(composing.length - 1)
            updateComposing()
            return
        }
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            ic.deleteSurroundingText(1, 0)
        }
        if (currentWord.isNotEmpty()) {
            currentWord.deleteCharAt(currentWord.length - 1)
            updateSuggestions()
        }
    }

    override fun onSuggestion(word: String) {
        buzz()
        val ic = currentInputConnection ?: return
        // replace the partial word being typed
        if (currentWord.isNotEmpty()) ic.deleteSurroundingText(currentWord.length, 0)
        ic.commitText("$word ", 1)
        currentWord.clear()
        keyboardView?.setSuggestions(emptyList())
    }

    override fun onLanguageToggle() {
        buzz()
        commitComposing()
        banglaMode = !banglaMode
        currentWord.clear()
        keyboardView?.let {
            it.banglaMode = banglaMode
            it.setSuggestions(emptyList())
            it.setComposingPreview("")
            it.invalidate()
        }
    }

    override fun onToolbar(action: String) {
        buzz()
        val ic = currentInputConnection ?: return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        when (action) {
            "copy" -> {
                val sel = ic.getSelectedText(0)
                if (!sel.isNullOrEmpty()) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("HalkaBoard", sel))
                }
            }
            "cut" -> {
                val sel = ic.getSelectedText(0)
                if (!sel.isNullOrEmpty()) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("HalkaBoard", sel))
                    ic.commitText("", 1)
                }
            }
            "paste" -> {
                commitComposing()
                val clip = clipboard.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    val text = clip.getItemAt(0).coerceToText(this)
                    if (!text.isNullOrEmpty()) ic.commitText(text, 1)
                }
            }
            "all" -> {
                // select all via key events (works in most editors)
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT))
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A))
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT))
            }
        }
    }
}
