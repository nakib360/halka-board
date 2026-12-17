package com.nakib.halkaboard

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast

/**
 * Bridge between the voice trampoline activity and the IME service.
 * The service registers a callback while alive; if it is gone (or has
 * no input connection yet) the recognised text is parked in
 * [pendingText] and committed on the next onStartInputView.
 */
object VoiceBridge {
    var callback: ((String) -> Unit)? = null
    var pendingText: String? = null

    fun deliver(text: String) {
        val cb = callback
        if (cb != null) cb(text) else pendingText = text
    }
}

/**
 * Tiny transparent trampoline: an IME service cannot receive an
 * activity result, so this activity launches the system speech
 * recognizer (RecognizerIntent) and hands the result back through
 * [VoiceBridge]. No RECORD_AUDIO / INTERNET permission is needed —
 * the recognizer app does the listening under its own permissions.
 */
class VoiceInputActivity : Activity() {

    private var bangla = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bangla = intent.getBooleanExtra(EXTRA_BANGLA, false)
        val lang = intent.getStringExtra(EXTRA_LANG) ?: if (bangla) "bn-BD" else "en-US"
        val recognizer = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PROMPT,
                if (bangla) "বলো…" else "Speak now…")
        }
        // <queries> in the manifest makes the recognizer visible on
        // Android 11+; the try/catch covers devices without one anyway.
        if (packageManager.queryIntentActivities(recognizer, 0).isEmpty()) {
            toastNoRecognizer()
            finish()
            return
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(recognizer, REQUEST_SPEECH)
        } catch (_: ActivityNotFoundException) {
            toastNoRecognizer()
            finish()
        }
    }

    private fun toastNoRecognizer() {
        Toast.makeText(
            this,
            if (bangla) "ভয়েস ইনপুট পাওয়া যাচ্ছে না" else "Voice input is not available",
            Toast.LENGTH_SHORT
        ).show()
    }

    @Deprecated("Trampoline activity; result API is enough here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_SPEECH && resultCode == RESULT_OK) {
            val text = data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()?.trim()
            if (!text.isNullOrEmpty()) VoiceBridge.deliver(text)
        }
        finish()
    }

    companion object {
        const val EXTRA_LANG = "lang"
        const val EXTRA_BANGLA = "bangla"
        private const val REQUEST_SPEECH = 41
    }
}
