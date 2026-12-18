package com.nakib.halkaboard

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.widget.Toast

/**
 * Bridge between the voice trampoline activity and the IME service.
 * The service registers a callback while alive; if it is gone (or has
 * no input connection yet) the recognised text is parked in
 * [pendingText] and committed on the next onStartInputView — but only
 * while it is still fresh. A result dictated minutes ago must never
 * suddenly appear in whatever field happens to open next (M10).
 */
object VoiceBridge {
    var callback: ((String) -> Unit)? = null
    var pendingText: String? = null
        private set
    private var pendingAtMs = 0L
    /**
     * Field the current voice request was launched from, kept here
     * (not only in the IME service) so the origin check still works
     * if the service is recreated while the recognizer is open.
     * In-memory only; cleared by the service on every terminal path.
     */
    var originFieldKey: String? = null

    /** How long a parked result stays committable. */
    const val PENDING_TTL_MS = 60_000L

    fun park(text: String) {
        pendingText = text
        pendingAtMs = SystemClock.elapsedRealtime()
    }

    /**
     * Take the parked result, clearing it either way. Returns null
     * when there is none or it has expired, so stale text is dropped
     * instead of committed.
     */
    fun takePending(): String? {
        val text = pendingText
        val age = SystemClock.elapsedRealtime() - pendingAtMs
        pendingText = null
        pendingAtMs = 0L
        if (text == null || age < 0 || age > PENDING_TTL_MS) return null
        return text
    }

    fun deliver(text: String) {
        val cb = callback
        if (cb != null) cb(text) else park(text)
    }
}

/**
 * Tiny transparent trampoline: an IME service cannot receive an
 * activity result, so this activity launches the system speech
 * recognizer (RecognizerIntent) and hands the result back through
 * [VoiceBridge]. No RECORD_AUDIO / INTERNET permission is needed —
 * the recognizer app does the listening under its own permissions.
 *
 * Privacy: recognition is performed by Android's speech service /
 * the recognizer app the system chooses, NOT by HalkaBoard, and it
 * may process the audio online under that service's own policy.
 * HalkaBoard never records, stores or transmits audio, and must
 * never claim voice typing is offline. This is disclosed to the
 * user in MainActivity's About/Privacy section (EN + Bangla).
 */
class VoiceInputActivity : Activity() {

    private var bangla = false
    private var launched = false
    private var delivered = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bangla = intent.getBooleanExtra(EXTRA_BANGLA, false)
        // Rotation (or process death) while the recognizer is open
        // recreates this activity; the pending result is delivered to
        // the new instance, so launching again would stack a second
        // recognizer on top of the first (M10).
        if (savedInstanceState?.getBoolean(KEY_LAUNCHED) == true) {
            launched = true
            delivered = savedInstanceState.getBoolean(KEY_DELIVERED)
            return
        }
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
            launched = true
            @Suppress("DEPRECATION")
            startActivityForResult(recognizer, REQUEST_SPEECH)
        } catch (_: ActivityNotFoundException) {
            launched = false
            toastNoRecognizer()
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_LAUNCHED, launched)
        outState.putBoolean(KEY_DELIVERED, delivered)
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
        if (requestCode == REQUEST_SPEECH && !delivered) {
            delivered = true
            if (resultCode == RESULT_OK) {
                val text = data
                    ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                    ?.firstOrNull()?.trim()
                if (!text.isNullOrEmpty()) VoiceBridge.deliver(text)
            }
        }
        finish()
    }

    companion object {
        const val EXTRA_LANG = "lang"
        const val EXTRA_BANGLA = "bangla"
        private const val REQUEST_SPEECH = 41
        private const val KEY_LAUNCHED = "launched"
        private const val KEY_DELIVERED = "delivered"
    }
}
