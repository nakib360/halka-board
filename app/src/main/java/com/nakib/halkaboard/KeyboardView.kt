package com.nakib.halkaboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo

/** Actions the keyboard sends to the IME service. */
interface KeyListener {
    fun onText(text: String)
    /** Long-press alternate chosen after the base letter already fired on touch-down. */
    fun onAlternate(text: String)
    fun onBackspace(repeat: Boolean)
    fun onBackspaceWord() { onBackspace(true) }
    fun onEnter()
    fun onSpace()
    fun onSuggestion(word: String)
    fun onLanguageToggle()
    /** Character shown in the key-press preview bubble for [text]. */
    fun previewText(text: String): String = text
    // ---- toolbar / clipboard / space-swipe (0.5.1) ----
    fun onOpenSettings() {}
    fun onCycleTheme() {}
    fun onVoiceInput() {}
    /** Clipboard panel opened: refresh items from the system clipboard. */
    fun onClipboardOpen() {}
    fun onClipboardPaste(text: String) {}
    fun onClipboardDelete(text: String) {}
    fun onClipboardClear() {}
    /**
     * Spacebar swipe: move cursor [steps] chars (negative = left).
     * [removeSpace] is true on the first step of a swipe, when the
     * space committed on touch-down must be taken back.
     */
    fun onCursorMove(steps: Int, removeSpace: Boolean) {}
}

enum class KbMode { ALPHA, SYMBOLS, EMOJI, CLIPBOARD, NUMPAD }

private class Key(
    val label: String,
    val action: String,
    val weight: Float = 1f,
    val alternates: List<String> = emptyList()
) {
    val upperLabel: String =
        if (label.length == 1 && label[0].isLetter()) label.uppercase() else label
    val isLetter: Boolean = label.length == 1 && label[0].isLetter()
}

/**
 * The whole keyboard is this ONE custom View, drawn on Canvas.
 * Performance rules (2 GB RAM devices): keys fire on ACTION_DOWN,
 * no allocations in onDraw/onTouchEvent, precomputed paints/colors/rows,
 * partial invalidation of only the pressed key / bar.
 */
class KeyboardView(context: Context) : View(context) {

    var listener: KeyListener? = null
    var mode: KbMode = KbMode.ALPHA
        private set
    var banglaMode: Boolean = false
        private set
    var shiftState: Int = 0 // 0 off, 1 once, 2 caps lock
        private set
    private var enterAction: Int = EditorInfo.IME_ACTION_NONE

    private var suggestions: List<String> = emptyList()
    private var composingPreview: String = ""

    // toolbar press feedback (index into toolbarItems(), -1 = none)
    private var toolbarPressed = -1
    // clipboard panel state
    private var clipboardItems: List<String> = emptyList()
    private var clipScrollY = 0f
    private var clipTouchActive = false
    private var clipPointerId = -1
    private var clipTouchStartY = 0f
    private var clipScrollStart = 0f
    private var clipMoved = 0f
    private var clipPressedIndex = -1
    private var clipLongPress: Runnable? = null
    private var clipLongPressed = false
    // spacebar swipe-to-move-cursor state
    private var spacePointerId = -1
    private var spaceStartX = 0f
    private var spaceStepsSent = 0
    private var spaceSwiped = false
    // effective row height for the current mode (symbols stretch to
    // fill the same total height as alpha+number-row)
    private var curRowH = 56f

    private val density = resources.displayMetrics.density
    // geometry driven by user settings (see applySettings)
    private var barH = 42f * density
    private var rowH = 56f * density
    private var gapH = 3f * density   // horizontal half-gap unit
    private var gapV = 3.5f * density // vertical half-gap unit
    private var corner = 9f * density
    private var settings = KbSettings()
    private var theme = KbTheme.load(0)
    private var accentColor = theme.accent

    // ---- precomputed paints / colors (never allocate in onDraw) ----
    private val bgPaint = Paint().apply { color = 0xFF101114.toInt() }
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2B2D33.toInt() }
    private val keyPressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF454A55.toInt() }
    private val specialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1D1F24.toInt() }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF5A623.toInt() }
    private val popupPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A3E47.toInt() }
    private val popupSelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5A6270.toInt() }
    private val dividerPaint = Paint().apply { color = 0xFF2B2D33.toInt(); strokeWidth = density }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = 20f * density
    }
    private val smallTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFD6DAE2.toInt(); textAlign = Paint.Align.CENTER; textSize = 14f * density
    }
    private val barTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE8EBF0.toInt(); textAlign = Paint.Align.CENTER; textSize = 16f * density
    }
    // Space / dari glyphs are drawn as vectors, never font glyphs:
    // U+2423 may be missing and the dari font glyph renders as an
    // over-tall thin bar whose size/baseline vary by device font.
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val glyphPath = android.graphics.Path()
    private val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; textSize = 26f * density
    }

    private class Placed(val key: Key, val rect: RectF)
    private val placed = ArrayList<Placed>(48)
    private val pressedKeys = HashSet<Placed>()
    private val pointerKeys = HashMap<Int, Placed>()
    private var altPopup: List<Placed> = emptyList()
    // key-press preview bubble (Gboard-style)
    private var previewText: String? = null
    private var previewPointerId: Int = -1
    private val previewRect = RectF()
    private val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A3E47.toInt() }
    private val previewTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = 30f * density
    }
    private var altSelected: Int = -1
    private var altPointerId: Int = -1
    private var symbolPage2 = false
    // Number pad digit script: null = follow EN/BN mode; the pad's
    // ১২৩/123 key overrides it until the language toggles.
    private var padDigitBangla: Boolean? = null
    private fun padBanglaDigits(): Boolean = padDigitBangla ?: banglaMode

    // ---- emoji state ----
    private var emojiCategory = 1 // 0 = Recent, 1..9 = EmojiData categories; start on Smileys
    private var emojiScrollY = 0f
    private var emojiTouchStartY = 0f
    private var emojiLastY = 0f
    private var emojiMoved = 0f
    private var emojiPressedIndex = -1
    private var emojiTouchActive = false
    private var emojiPointerId = -1
    private var emojiScrollStart = 0f
    private var emojiVelocity = 0f // scroll px/sec for fling
    private var emojiLastMoveTime = 0L
    private var flingRunnable: Runnable? = null
    private var tonePopup: List<Placed> = emptyList()
    private var toneSelected: Int = -1
    private var toneLongPress: Runnable? = null
    private val pillRect = RectF()
    private val scrollThumbRect = RectF()
    private val prefs = context.getSharedPreferences("halka", Context.MODE_PRIVATE)
    private var recentEmojis: MutableList<String> =
        (prefs.getString("recent_emoji", "") ?: "").split(' ').filter { it.isNotEmpty() }.toMutableList()

    private val handler = Handler(Looper.getMainLooper())

    // ---- subtle animations (single loop, only while animating) ----
    // Typing stays instant: keys still fire on touch-down; animation is
    // purely visual, 80-180ms, no allocations per frame.
    private var modeAnimStart = 0L
    private var previewAnimStart = 0L
    private var popupAnimStart = 0L
    private var barAnimStart = 0L
    private var shiftAnimStart = 0L
    private val pressStart = HashMap<Placed, Long>()
    private val releaseStart = HashMap<Placed, Long>()
    private var animLoopRunning = false
    private val animFrame = Choreographer.FrameCallback {
        animLoopRunning = false
        invalidate()
        if (animationsActive()) startAnimLoop()
    }

    private fun nowMs() = android.os.SystemClock.uptimeMillis()

    /** 0..1 eased progress of an animation started at [start] (ms). */
    private fun animProgress(start: Long, durationMs: Long): Float {
        if (!settings.animationsOn || start == 0L) return 1f
        val t = (nowMs() - start).toFloat() / durationMs
        if (t >= 1f) return 1f
        val u = 1f - t
        return 1f - u * u * u // ease-out cubic
    }

    private fun animationsActive(): Boolean {
        val n = nowMs()
        return n - modeAnimStart < 180 || n - previewAnimStart < 120 ||
            n - popupAnimStart < 140 || n - barAnimStart < 140 ||
            n - shiftAnimStart < 160 ||
            pressStart.values.any { n - it < 120 } ||
            releaseStart.values.any { n - it < 160 }
    }

    private fun startAnimLoop() {
        if (animLoopRunning) return
        animLoopRunning = true
        Choreographer.getInstance().postFrameCallback(animFrame)
    }

    private fun kickAnimation() { if (settings.animationsOn) startAnimLoop() }
    private var longPressRunnable: Runnable? = null
    private var repeatRunnable: Runnable? = null
    private var lastShiftTap = 0L

    // ---- public API ----
    fun setSuggestions(list: List<String>) {
        if (list == suggestions) return
        suggestions = list
        barAnimStart = nowMs(); kickAnimation()
        invalidate(0, 0, width, barH.toInt())
    }

    fun setComposingPreview(text: String) {
        if (text == composingPreview) return
        composingPreview = text
        barAnimStart = nowMs(); kickAnimation()
        invalidate(0, 0, width, barH.toInt())
    }

    /** Dismiss any floating popup and cancel pending long-press timers. */
    fun dismissPopups() {
        longPressRunnable?.let { handler.removeCallbacks(it) }
        longPressRunnable = null
        toneLongPress?.let { handler.removeCallbacks(it) }
        toneLongPress = null
        clipLongPress?.let { handler.removeCallbacks(it) }
        clipLongPress = null
        if (altPopup.isNotEmpty() || tonePopup.isNotEmpty()) invalidate()
        altPopup = emptyList(); altSelected = -1; altPointerId = -1
        tonePopup = emptyList(); toneSelected = -1
        previewText = null; previewPointerId = -1
    }

    fun setMode(m: KbMode) {
        dismissPopups()
        mode = m
        if (m == KbMode.EMOJI) {
            emojiScrollY = 0f
            stopFling()
            if (emojiCategory == 0 && recentEmojis.isEmpty()) emojiCategory = 1
        }
        if (m == KbMode.CLIPBOARD) {
            clipScrollY = 0f
            listener?.onClipboardOpen()
        }
        updateBarH()
        layoutKeys()
        requestLayout()
        modeAnimStart = nowMs(); kickAnimation()
        invalidate()
    }

    /** Clipboard history pushed by the IME service (newest first). */
    fun setClipboardItems(items: List<String>) {
        clipboardItems = items
        clipScrollY = clipScrollY.coerceIn(0f, maxClipScroll())
        if (mode == KbMode.CLIPBOARD) invalidate()
    }

    /** Auto-capitalize: arm one-shot shift (never overrides caps lock). */
    fun setAutoShift() {
        if (shiftState != 0) return
        shiftState = 1
        lastShiftTap = 0L // a manual shift tap now turns it off, not caps
        shiftAnimStart = nowMs(); kickAnimation()
        invalidate()
    }

    // Overall height is ALWAYS the main (alpha) keyboard height:
    // 5 rows with the number row on, 4 with it off. The number pad
    // has 5 rows (quick row + 4 pad rows) but compresses them into
    // this same total height, so opening the pad never makes the
    // keyboard taller than the main keyboard.
    private fun totalRows(): Int = if (settings.numberRowOn) 5 else 4

    private fun updateBarH() {
        barH = if (settings.suggestionBarOn || settings.toolbarOn ||
            mode == KbMode.EMOJI || mode == KbMode.CLIPBOARD) 42f * density else 0f
    }

    fun setBanglaMode(b: Boolean) {
        dismissPopups()
        banglaMode = b
        padDigitBangla = null // pad digits follow the language again
        layoutKeys() // labels (EN/BN toggle, অভ্র/English space) depend on mode
        modeAnimStart = nowMs(); kickAnimation()
        invalidate()
    }

    /** Apply user settings + theme live (called on every keyboard open). */
    fun applySettings(s: KbSettings) {
        settings = s
        theme = KbTheme.load(s.themeIndex)
        accentColor = if (s.accentOverride != 0) s.accentOverride else theme.accent
        updateBarH()
        rowH = 56f * density * s.heightPct / 100f
        gapH = 3f * density * s.gapPct / 100f
        gapV = 3.5f * density * s.gapPct / 100f
        corner = s.cornerDp * density
        bgPaint.color = withAlpha(theme.bg, s.bgAlphaPct)
        keyPaint.color = withAlpha(theme.key, s.keyAlphaPct)
        keyPressPaint.color = withAlpha(theme.press, s.keyAlphaPct)
        specialPaint.color = withAlpha(theme.special, s.keyAlphaPct)
        accentPaint.color = accentColor
        popupPaint.color = withAlpha(theme.popup, maxOf(s.keyAlphaPct, 85))
        popupSelPaint.color = withAlpha(theme.press, maxOf(s.keyAlphaPct, 85))
        previewPaint.color = popupPaint.color
        dividerPaint.color = theme.key
        textPaint.color = theme.text
        textPaint.textSize = 20f * density * s.textPct / 100f
        smallTextPaint.color = theme.text
        smallTextPaint.textSize = 14f * density * s.textPct / 100f
        barTextPaint.color = theme.text
        previewTextPaint.color = theme.text
        layoutKeys()
        requestLayout()
        invalidate()
    }

    fun setEnterAction(action: Int) {
        if (action == enterAction) return
        enterAction = action
        invalidate()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        setMeasuredDimension(w, (barH + totalRows() * rowH + gapV * 2).toInt())
    }

    // ---- layouts (precomputed rows; dynamic labels resolved at draw time) ----
    private companion object {
        val TAB_ICONS = arrayOf(
            KbIcon.RECENT, KbIcon.EMOJI, KbIcon.PERSON, KbIcon.PAW, KbIcon.FOOD,
            KbIcon.FLIGHT, KbIcon.SPORTS, KbIcon.OBJECTS, KbIcon.SYMBOLS, KbIcon.FLAG
        )
        // Long-press alternates: accented letters first, then one common
        // symbol per letter (top row carries its digit, Gboard-style).
        val ALT = mapOf(
            "q" to listOf("1"), "w" to listOf("2"),
            "e" to listOf("è", "é", "ê", "ë", "3"),
            "r" to listOf("4"), "t" to listOf("5"),
            "y" to listOf("ý", "ÿ", "6"),
            "u" to listOf("ù", "ú", "û", "ü", "7"),
            "i" to listOf("ì", "í", "î", "ï", "8"),
            "o" to listOf("ò", "ó", "ô", "ö", "õ", "ø", "9"),
            "p" to listOf("0"),
            "a" to listOf("à", "á", "â", "ä", "ã", "å", "æ", "@"),
            "s" to listOf("ß", "ś", "$"), "d" to listOf("#"),
            "f" to listOf("%"), "g" to listOf("&"), "h" to listOf("-"),
            "j" to listOf("+"), "k" to listOf("("),
            "l" to listOf("ł", ")"),
            "z" to listOf("ź", "ż", "!"), "x" to listOf("?"),
            "c" to listOf("ç", "/"), "v" to listOf(":"),
            "b" to listOf(";"), "n" to listOf("ñ", "'"),
            "m" to listOf("\"")
        )
        val BN_DIGITS = "০১২৩৪৫৬৭৮৯" // index = digit value
        val NUMBER_ROW: List<Key> = listOf(
            Key("1", "1", 1f, listOf("!")), Key("2", "2", 1f, listOf("@")),
            Key("3", "3", 1f, listOf("#")), Key("4", "4", 1f, listOf("$")),
            Key("5", "5", 1f, listOf("%")), Key("6", "6", 1f, listOf("^")),
            Key("7", "7", 1f, listOf("&")), Key("8", "8", 1f, listOf("*")),
            Key("9", "9", 1f, listOf("(")), Key("0", "0", 1f, listOf(")"))
        )
        fun letters(s: String): List<Key> =
            s.map { Key(it.toString(), it.toString(), 1f, ALT[it.toString()] ?: emptyList()) }
        fun keys(s: List<String>): List<Key> = s.map { Key(it, it) }
        fun bottomRow(symLabel: String, symAction: String): List<Key> = listOf(
            Key(symLabel, symAction, 1.5f),
            Key("EN", "LANG", 1.1f),
            Key("", "EMOJI", 1f),
            Key(",", ",", 0.9f),
            Key("English", "SPACE", 4.6f),
            Key(".", ".", 0.9f, listOf(",", "?", "!", ";", ":", "'", "\"", "-", "…")),
            Key("", "ENTER", 1.6f)
        )
        val ALPHA_ROWS: List<List<Key>> = listOf(
            letters("qwertyuiop"),
            letters("asdfghjkl"),
            listOf(Key("", "SHIFT", 1.5f)) + letters("zxcvbnm") + listOf(Key("", "DEL", 1.5f)),
            bottomRow("?123", "SYM")
        )
        val ALPHA_ROWS_NUM: List<List<Key>> = listOf(NUMBER_ROW) + ALPHA_ROWS
        val SYM_ROWS: List<List<Key>> = listOf(
            keys(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")),
            keys(listOf("@", "#", "৳", "%", "&", "-", "+", "(", ")", "/")),
            listOf(Key("=\\<", "SYM2", 1.5f)) +
                keys(listOf("*", "\"", "'", ":", ";", "!", "?")) +
                listOf(Key("", "DEL", 1.5f)),
            bottomRow("ABC", "ABC")
        )
        val SYM2_ROWS: List<List<Key>> = listOf(
            keys(listOf("~", "`", "|", "•", "√", "π", "÷", "×", "§", "Δ")),
            keys(listOf("£", "¥", "€", "¢", "^", "°", "=", "{", "}", "\\")),
            listOf(Key("?123", "SYM", 1.5f)) +
                keys(listOf("[", "]", "<", ">", "_", "©", "®")) +
                listOf(Key("", "DEL", 1.5f)),
            bottomRow("ABC", "ABC")
        )
        // Calculator-style number pad (Ridmik-like): operators on the
        // left, big digit grid, % / digit-script toggle / DEL / ENTER
        // on the right. Digit labels resolve at draw time (EN/BN).
        fun padDigit(d: String, alt: String) = Key(d, d, 1.4f, listOf(alt))
        val NUMPAD_ROWS: List<List<Key>> = listOf(
            listOf(Key("+", "+", 1.1f, listOf("=")), padDigit("1", "!"),
                padDigit("2", "@"), padDigit("3", "#"), Key("%", "%", 1.3f)),
            listOf(Key("-", "-", 1.1f, listOf("_")), padDigit("4", "$"),
                padDigit("5", "%"), padDigit("6", "^"), Key("123", "PADLANG", 1.3f)),
            listOf(Key("*", "*", 1.1f, listOf("/")), padDigit("7", "&"),
                padDigit("8", "*"), padDigit("9", "("), Key("", "DEL", 1.3f)),
            listOf(Key("ABC", "ABC", 1.1f),
                Key(".", ".", 1.4f, listOf(",", "?", "!", ";", ":", "'", "\"", "-", "…")),
                padDigit("0", ")"), Key("", "SPACE", 1.4f), Key("", "ENTER", 1.3f))
        )
        // Quick row above the pad: digits in the OTHER script
        // (action PADQ<d>), like Ridmik's Bangla row over English pad.
        val NUMPAD_QUICK: List<Key> = (1..9).map { Key(it.toString(), "PADQ$it") } +
            listOf(Key("0", "PADQ0"))
        val EMOJI_BOTTOM: List<List<Key>> = listOf(
            listOf(
                Key("ABC", "ABC", 1.6f),
                Key("EN", "LANG", 1.1f),
                Key(",", ",", 0.9f),
                Key("English", "SPACE", 4.6f),
                Key(".", ".", 0.9f, listOf(",", "?", "!", ";", ":", "'", "\"", "-", "…")),
                Key("", "DEL", 1.5f),
                Key("", "ENTER", 1.6f)
            )
        )
    }

    private fun currentRows(): List<List<Key>> = when (mode) {
        KbMode.ALPHA -> if (settings.numberRowOn) ALPHA_ROWS_NUM else ALPHA_ROWS
        KbMode.SYMBOLS -> if (symbolPage2) SYM2_ROWS else SYM_ROWS
        KbMode.NUMPAD -> listOf(NUMPAD_QUICK) + NUMPAD_ROWS
        KbMode.EMOJI, KbMode.CLIPBOARD -> EMOJI_BOTTOM
    }

    private fun layoutKeys() {
        placed.clear()
        if (width == 0) return
        val rows = currentRows()
        // Alpha/symbols stretch to the same total height (number row
        // on = 5 rows) so switching pages never resizes the window.
        // Emoji/clipboard: bottom row at the very bottom, panel above.
        val panel = mode == KbMode.EMOJI || mode == KbMode.CLIPBOARD
        // Rows always fill exactly the main-keyboard height
        // (barH + totalRows()*rowH). Pad: quick row is shorter
        // (0.62 weight) so the 4 digit rows stay roomy inside the
        // same total; other modes share the height equally.
        val availH = height - barH - gapV * 2
        val rowWeights = if (mode == KbMode.NUMPAD)
            floatArrayOf(0.62f, 1f, 1f, 1f, 1f) else null
        curRowH = if (panel) rowH else availH / rows.size
        var y = if (panel) height - rowH - gapV else barH + gapV
        for ((rowIdx, row) in rows.withIndex()) {
            val thisRowH = when {
                panel -> rowH
                rowWeights != null -> availH * rowWeights[rowIdx] / rowWeights.sum()
                else -> curRowH
            }
            var totalWeight = 0f
            for (k in row) totalWeight += k.weight
            // Pad rows span the full width; letter rows keep the
            // 10-unit grid so the 9-key home row stays inset.
            val unit = (width - gapH * 2) /
                if (mode == KbMode.NUMPAD) totalWeight else maxOf(totalWeight, 10f)
            var x = gapH + (width - gapH * 2 - unit * totalWeight) / 2f
            for (key in row) {
                val w = unit * key.weight
                placed.add(Placed(key, RectF(x + gapH / 2, y + gapV / 2, x + w - gapH / 2, y + thisRowH - gapV / 2)))
                x += w
            }
            y += thisRowH
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutKeys()
    }

    // ---- drawing ----
    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        // mode switch: content slides up a touch and fades in (180ms)
        val modeP = animProgress(modeAnimStart, 180)
        val saved = canvas.save()
        if (modeP < 1f) {
            canvas.translate(0f, (1f - modeP) * 14f * density)
            canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(),
                (90 + 165 * modeP).toInt())
        }
        if (mode == KbMode.EMOJI) {
            drawEmojiTabs(canvas)
            drawEmojiGrid(canvas)
        } else if (mode == KbMode.CLIPBOARD) {
            drawClipboardHeader(canvas)
            drawClipboardList(canvas)
        } else {
            // Gboard-style: toolbar while idle, suggestions while typing.
            if (toolbarVisible()) drawToolbar(canvas)
            else if (settings.suggestionBarOn) drawSuggestionBar(canvas)
        }
        if (placed.isEmpty()) layoutKeys()
        for (p in placed) drawKey(canvas, p)
        if (altPopup.isNotEmpty()) {
            val popP = animProgress(popupAnimStart, 140)
            val sc = canvas.save()
            val cx = altPopup.first().rect.centerX()
            val cy = altPopup.first().rect.bottom
            canvas.scale(0.85f + 0.15f * popP, 0.85f + 0.15f * popP, cx, cy)
            for ((idx, p) in altPopup.withIndex()) {
                canvas.drawRoundRect(p.rect, corner, corner,
                    if (idx == altSelected) popupSelPaint else popupPaint)
                textPaint.color = theme.text
                val ty = p.rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
                canvas.drawText(p.key.label, p.rect.centerX(), ty, textPaint)
            }
            canvas.restoreToCount(sc)
        }
        textPaint.color = theme.text
        if (previewText != null && altPopup.isEmpty()) {
            val pp = animProgress(previewAnimStart, 120)
            val scale = 0.82f + 0.18f * pp
            val cx = previewRect.centerX(); val cy = previewRect.centerY()
            val sc = canvas.save()
            canvas.scale(scale, scale, cx, cy)
            previewPaint.alpha = (120 + 135 * pp).toInt()
            previewTextPaint.alpha = (120 + 135 * pp).toInt()
            canvas.drawRoundRect(previewRect, corner * 1.4f, corner * 1.4f, previewPaint)
            val ty = cy - (previewTextPaint.descent() + previewTextPaint.ascent()) / 2
            canvas.drawText(previewText!!, cx, ty, previewTextPaint)
            previewPaint.alpha = 255; previewTextPaint.alpha = 255
            canvas.restoreToCount(sc)
        }
        if (tonePopup.isNotEmpty()) drawTonePopup(canvas)
        canvas.restoreToCount(saved)
    }

    private fun drawTonePopup(canvas: Canvas) {
        val first = tonePopup.first().rect
        val last = tonePopup.last().rect
        pillRect.set(first.left - 4f * density, first.top - 4f * density,
            last.right + 4f * density, last.bottom + 4f * density)
        canvas.drawRoundRect(pillRect, corner, corner, popupPaint)
        val ty0 = -(emojiPaint.descent() + emojiPaint.ascent()) / 2
        for ((idx, p) in tonePopup.withIndex()) {
            if (idx == toneSelected) canvas.drawRoundRect(p.rect, corner, corner, popupSelPaint)
            canvas.drawText(p.key.label, p.rect.centerX(), p.rect.centerY() + ty0, emojiPaint)
        }
    }

    private fun drawKey(canvas: Canvas, p: Placed) {
        val action = p.key.action
        val paint = when {
            pressedKeys.contains(p) -> keyPressPaint
            action == "ENTER" -> accentPaint
            action == "SHIFT" && shiftState > 0 -> accentPaint
            action.length > 1 || action in "+-*/%" -> specialPaint
            else -> keyPaint
        }
        // press: key scales down a hair; release: highlight fades out
        val pressP = pressStart[p]?.let { animProgress(it, 120) } ?: 1f
        val inset = if (pressedKeys.contains(p)) (1f - pressP) * 1.5f * density + 1f * density else 0f
        val r = p.rect
        if (inset > 0f) {
            canvas.drawRoundRect(r.left + inset, r.top + inset, r.right - inset, r.bottom - inset,
                corner, corner, paint)
        } else {
            canvas.drawRoundRect(r, corner, corner, paint)
            val rel = releaseStart[p]
            if (rel != null) {
                val rp = animProgress(rel, 160)
                if (rp < 1f) {
                    keyPressPaint.alpha = ((1f - rp) * 255).toInt()
                    canvas.drawRoundRect(r, corner, corner, keyPressPaint)
                    keyPressPaint.alpha = 255
                }
            }
        }
        // shift state transition: accent wash fades in/out
        if (action == "SHIFT") {
            val sp = animProgress(shiftAnimStart, 160)
            if (sp < 1f && shiftState == 0) {
                accentPaint.alpha = ((1f - sp) * 200).toInt()
                canvas.drawRoundRect(r, corner, corner, accentPaint)
                accentPaint.alpha = 255
            }
        }
        // functional keys get crisp vector icons, never emoji glyphs
        val icon: KbIcon? = when (action) {
            "EMOJI" -> KbIcon.EMOJI
            "SHIFT" -> KbIcon.SHIFT
            "DEL" -> KbIcon.BACKSPACE
            "ENTER" -> enterIcon()
            else -> null
        }
        if (icon != null) {
            val dark = action == "ENTER" || (action == "SHIFT" && shiftState > 0)
            Icons.draw(
                canvas, icon, p.rect.centerX(), p.rect.centerY(),
                26f * density,
                if (dark) 0xFF101114.toInt() else theme.text,
                filled = action == "SHIFT" && shiftState > 0
            )
            if (action == "SHIFT" && shiftState == 2) {
                canvas.drawCircle(p.rect.centerX(), p.rect.bottom - 7f * density, 2.5f * density, bgPaint)
            }
            return
        }
        if (action == "SPACE" && mode == KbMode.NUMPAD) {
            drawSpaceGlyph(canvas, p.rect.centerX(), p.rect.centerY())
            return
        }
        if (action == "." && dariShown()) {
            drawDariGlyph(canvas, p.rect.centerX(), p.rect.centerY())
            return
        }
        val label = when {
            action == "LANG" -> if (banglaMode) "BN" else "EN"
            action == "SPACE" -> if (banglaMode) "অভ্র" else "English"
            // Number pad: digit-script toggle shows the script it
            // switches TO; quick row shows the other script's digits.
            action == "PADLANG" -> if (padBanglaDigits()) "123" else "১২৩"
            action.startsWith("PADQ") -> {
                val d = action[4] - '0'
                if (padBanglaDigits()) d.toString() else BN_DIGITS[d].toString()
            }
            // BN mode: number row / digit keys show Bangla digits and
            // the punctuation key shows dari — show == insert. On the
            // pad, digits follow the pad's own script toggle.
            action.length == 1 && action[0].isDigit() &&
                (if (mode == KbMode.NUMPAD) padBanglaDigits() else banglaMode) ->
                BN_DIGITS[action[0] - '0'].toString()
            dariShown() && action == "." -> "।"
            else -> if (mode == KbMode.ALPHA && p.key.isLetter && shiftState > 0)
                p.key.upperLabel else p.key.label
        }
        val tp = if (label.length > 2 && action != "SPACE") smallTextPaint else textPaint
        val oldColor = tp.color
        val oldSize = tp.textSize
        if (mode == KbMode.NUMPAD && label.length == 1) tp.textSize = oldSize * 1.35f
        if (action == "SPACE") tp.color = theme.muted
        val ty = p.rect.centerY() - (tp.descent() + tp.ascent()) / 2
        canvas.drawText(label, p.rect.centerX(), ty, tp)
        if (action == "SPACE" && spaceSwiped) {
            // subtle hint while swipe-moving the cursor
            tp.color = accentColor
            canvas.drawText("‹", p.rect.left + 18f * density, ty, tp)
            canvas.drawText("›", p.rect.right - 18f * density, ty, tp)
        }
        tp.color = oldColor
        tp.textSize = oldSize
    }

    /** The "." key shows/inserts dari in Bangla; on the pad it
     *  follows the pad's own digit-script toggle. */
    private fun dariShown(): Boolean =
        if (mode == KbMode.NUMPAD) padBanglaDigits() else banglaMode

    /**
     * Space symbol ⎵ as a clean Lucide-weight bracket: a horizontal
     * line with short vertical end ticks, optically centred (the
     * line sits just below centre, ticks rise to just above it) so
     * it reads as an icon, not a low underscore.
     */
    private fun drawSpaceGlyph(canvas: Canvas, cx: Float, cy: Float) {
        val s = settings.textPct / 100f
        val hw = 15f * density * s          // half width (30dp total)
        val baseY = cy + 3.5f * density * s // horizontal line
        val tickTop = cy - 3f * density * s // tick tips
        glyphPaint.color = theme.text
        glyphPaint.strokeWidth = 1.9f * density * s
        glyphPath.reset()
        glyphPath.moveTo(cx - hw, tickTop)
        glyphPath.lineTo(cx - hw, baseY)
        glyphPath.lineTo(cx + hw, baseY)
        glyphPath.lineTo(cx + hw, tickTop)
        canvas.drawPath(glyphPath, glyphPaint)
    }

    /**
     * Dari । as a clean vertical stroke matched to the digit cap
     * height beside it (taller on the pad, where digits are 1.35x),
     * centred on the key — not the font glyph, which renders
     * over-tall, hairline-thin and off-baseline.
     */
    private fun drawDariGlyph(canvas: Canvas, cx: Float, cy: Float) {
        val s = settings.textPct / 100f
        val halfH = (if (mode == KbMode.NUMPAD) 9f else 8f) * density * s
        glyphPaint.color = theme.text
        glyphPaint.strokeWidth = 2.1f * density * s
        canvas.drawLine(cx, cy - halfH, cx, cy + halfH, glyphPaint)
    }

    private fun enterIcon(): KbIcon = when (enterAction) {
        EditorInfo.IME_ACTION_SEARCH -> KbIcon.SEARCH
        EditorInfo.IME_ACTION_GO -> KbIcon.NEXT
        EditorInfo.IME_ACTION_SEND -> KbIcon.SEND
        EditorInfo.IME_ACTION_DONE -> KbIcon.DONE
        EditorInfo.IME_ACTION_NEXT -> KbIcon.NEXT
        EditorInfo.IME_ACTION_PREVIOUS -> KbIcon.PREV
        else -> KbIcon.ENTER
    }

    private fun drawSuggestionBar(canvas: Canvas) {
        val barAlpha = (90 + 165 * animProgress(barAnimStart, 140)).toInt()
        if (composingPreview.isNotEmpty()) {
            barTextPaint.textSize = 19f * density
            barTextPaint.color = accentColor
            barTextPaint.isFakeBoldText = true
            val ty = barH / 2 - (barTextPaint.descent() + barTextPaint.ascent()) / 2
            barTextPaint.alpha = barAlpha
            canvas.drawText(composingPreview, width / 2f, ty, barTextPaint)
            barTextPaint.alpha = 255
            barTextPaint.isFakeBoldText = false
        } else if (suggestions.isNotEmpty()) {
            // Current typed word in the MIDDLE, suggestions on both sides.
            barTextPaint.textSize = 16f * density
            val slotW = width / 3f
            val ty = barH / 2 - (barTextPaint.descent() + barTextPaint.ascent()) / 2
            // slot -> suggestion index: left=1, center=0 (typed), right=2
            val slotIndex = intArrayOf(1, 0, 2)
            // Both dividers are always drawn symmetrically around the centered
            // current word, even when there are no side suggestions.
            canvas.drawLine(slotW, barH * 0.25f, slotW, barH * 0.75f, dividerPaint)
            canvas.drawLine(slotW * 2, barH * 0.25f, slotW * 2, barH * 0.75f, dividerPaint)
            for (slot in 0 until 3) {
                val i = slotIndex[slot]
                if (i >= suggestions.size) continue
                barTextPaint.color = if (i == 0) theme.text else theme.muted
                barTextPaint.isFakeBoldText = i == 0
                barTextPaint.alpha = barAlpha
                canvas.drawText(suggestions[i], slotW * slot + slotW / 2, ty, barTextPaint)
                barTextPaint.alpha = 255
            }
            barTextPaint.isFakeBoldText = false
        }
    }

    // ---- toolbar (idle state of the suggestion-bar area) ----
    // Icons only, no text names under them (user request).
    private class ToolbarItem(val id: String, val icon: KbIcon)

    private fun toolbarItems(): List<ToolbarItem> {
        val items = ArrayList<ToolbarItem>(6)
        if (settings.clipboardOn)
            items.add(ToolbarItem("CLIP", KbIcon.CLIPBOARD))
        items.add(ToolbarItem("SETTINGS", KbIcon.SETTINGS))
        items.add(ToolbarItem("THEME", KbIcon.THEME))
        items.add(ToolbarItem("EMOJI", KbIcon.EMOJI))
        items.add(ToolbarItem("MIC", KbIcon.MIC))
        items.add(ToolbarItem("NUMPAD", KbIcon.HASH)) // drawn as "123" icon
        return items
    }

    private fun toolbarVisible(): Boolean =
        settings.toolbarOn && suggestions.isEmpty() && composingPreview.isEmpty() &&
            (mode == KbMode.ALPHA || mode == KbMode.SYMBOLS || mode == KbMode.NUMPAD)

    private fun drawToolbar(canvas: Canvas) {
        val items = toolbarItems()
        val slotW = width / items.size.toFloat()
        for ((i, item) in items.withIndex()) {
            val cx = slotW * i + slotW / 2
            if (i == toolbarPressed) {
                canvas.drawRoundRect(
                    RectF(slotW * i + 4f * density, 4f * density,
                        slotW * (i + 1) - 4f * density, barH - 4f * density),
                    corner, corner, keyPaint)
            }
            val active = item.id == "NUMPAD" && mode == KbMode.NUMPAD
            val color = if (active) accentColor else theme.text
            // icons only, centred in the bar; number pad is the
            // written "123" digits icon, not a hash
            if (item.id == "NUMPAD") {
                Icons.drawNumberPad(canvas, cx, barH / 2f, 23f * density, color)
            } else {
                Icons.draw(canvas, item.icon, cx, barH / 2f, 23f * density, color)
            }
        }
    }

    private fun onToolbarTap(id: String) {
        when (id) {
            "CLIP" -> setMode(KbMode.CLIPBOARD)
            "EMOJI" -> setMode(KbMode.EMOJI)
            "SETTINGS" -> listener?.onOpenSettings()
            "THEME" -> listener?.onCycleTheme()
            "MIC" -> listener?.onVoiceInput()
            "NUMPAD" -> setMode(if (mode == KbMode.NUMPAD) KbMode.ALPHA else KbMode.NUMPAD)
        }
    }

    // ---- clipboard panel ----
    private fun clipRowH() = 54f * density
    private fun clipListTop() = barH
    private fun clipListBottom() = height - rowH - gapV * 2
    private fun maxClipScroll(): Float {
        val content = clipboardItems.size * clipRowH() + 8f * density
        return maxOf(0f, content - (clipListBottom() - clipListTop()))
    }

    private fun drawClipboardHeader(canvas: Canvas) {
        barTextPaint.textSize = 15f * density
        barTextPaint.color = theme.text
        barTextPaint.isFakeBoldText = true
        barTextPaint.textAlign = Paint.Align.LEFT
        val ty = barH / 2 - (barTextPaint.descent() + barTextPaint.ascent()) / 2
        canvas.drawText(if (banglaMode) "ক্লিপবোর্ড" else "Clipboard",
            16f * density, ty, barTextPaint)
        barTextPaint.isFakeBoldText = false
        // clear-all (trash + label) and close (X) on the right
        if (clipboardItems.isNotEmpty()) {
            val clearLabel = if (banglaMode) "সব মুছো" else "Clear all"
            barTextPaint.textSize = 13f * density
            barTextPaint.color = theme.muted
            barTextPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(clearLabel, width - 52f * density, ty, barTextPaint)
            Icons.draw(canvas, KbIcon.TRASH,
                width - 52f * density - barTextPaint.measureText(clearLabel) - 14f * density,
                barH / 2, 19f * density, theme.muted)
        }
        Icons.draw(canvas, KbIcon.CLOSE, width - 24f * density, barH / 2,
            20f * density, theme.text)
        barTextPaint.textAlign = Paint.Align.CENTER
    }

    private fun drawClipboardList(canvas: Canvas) {
        val top = clipListTop(); val bottom = clipListBottom()
        if (clipboardItems.isEmpty()) {
            barTextPaint.textSize = 15f * density
            barTextPaint.color = theme.muted
            canvas.drawText(
                if (banglaMode) "কপি করা লেখা এখানে থাকবে"
                else "Copied text will appear here",
                width / 2f, (top + bottom) / 2, barTextPaint)
            return
        }
        val rh = clipRowH()
        canvas.save()
        canvas.clipRect(0f, top, width.toFloat(), bottom)
        for ((i, item) in clipboardItems.withIndex()) {
            val y = top + 4f * density + i * rh - clipScrollY
            if (y + rh < top || y > bottom) continue
            val rect = RectF(10f * density, y + 3f * density,
                width - 10f * density, y + rh - 3f * density)
            canvas.drawRoundRect(rect, corner, corner,
                if (i == clipPressedIndex) keyPressPaint else keyPaint)
            barTextPaint.textSize = 15f * density
            barTextPaint.color = theme.text
            barTextPaint.textAlign = Paint.Align.LEFT
            val maxW = rect.width() - 28f * density
            val flat = item.replace('\n', ' ')
            val count = barTextPaint.breakText(flat, true, maxW, null)
            val shown = if (count < flat.length) flat.substring(0, count) + "…" else flat
            val ty = rect.centerY() - (barTextPaint.descent() + barTextPaint.ascent()) / 2
            canvas.drawText(shown, rect.left + 14f * density, ty, barTextPaint)
            barTextPaint.textAlign = Paint.Align.CENTER
        }
        canvas.restore()
    }

    // ---- emoji panel ----
    private fun currentEmojis(): List<String> =
        if (emojiCategory == 0) recentEmojis else EmojiData.emojis(emojiCategory - 1)

    private fun drawEmojiTabs(canvas: Canvas) {
        val tabs = TAB_ICONS.size // Recent + 9 categories
        val tabW = width / tabs.toFloat()
        for (i in 0 until tabs) {
            val cx = tabW * i + tabW / 2
            if (i == emojiCategory) {
                canvas.drawRoundRect(
                    RectF(tabW * i + 4f * density, 6f * density, tabW * (i + 1) - 4f * density, barH - 6f * density),
                    corner, corner, keyPaint)
            }
            Icons.draw(
                canvas, TAB_ICONS[i], cx, barH / 2, 24f * density,
                if (i == emojiCategory) accentColor else theme.muted
            )
        }
    }

    private fun emojiGridTop() = barH
    private fun emojiGridBottom() = height - rowH - gapV * 2
    private fun emojiCellW() = width / 8f
    private fun emojiCellH() = 52f * density

    private fun drawEmojiGrid(canvas: Canvas) {
        val list = currentEmojis()
        val top = emojiGridTop(); val bottom = emojiGridBottom()
        val cellW = emojiCellW(); val cellH = emojiCellH()
        if (list.isEmpty()) {
            barTextPaint.color = theme.muted
            barTextPaint.textSize = 15f * density
            canvas.drawText(
                if (banglaMode) "এখনো কোনো সাম্প্রতিক ইমোজি নেই"
                else "No recent emojis yet",
                width / 2f, (top + bottom) / 2, barTextPaint)
            return
        }
        val firstRow = (emojiScrollY / cellH).toInt()
        val visibleRows = ((bottom - top) / cellH).toInt() + 2
        val ty0 = -(emojiPaint.descent() + emojiPaint.ascent()) / 2
        canvas.save()
        canvas.clipRect(0f, top, width.toFloat(), bottom)
        for (row in firstRow until firstRow + visibleRows) {
            val y = top + row * cellH - emojiScrollY
            if (y + cellH < top || y > bottom) continue
            for (col in 0 until 8) {
                val idx = row * 8 + col
                if (idx >= list.size) break
                val cx = col * cellW + cellW / 2
                if (idx == emojiPressedIndex) {
                    canvas.drawRoundRect(
                        RectF(col * cellW + 3f * density, y + 3f * density,
                            (col + 1) * cellW - 3f * density, y + cellH - 3f * density),
                        corner, corner, keyPressPaint)
                }
                canvas.drawText(list[idx], cx, y + cellH / 2 + ty0, emojiPaint)
                if (EmojiData.toneVariants.containsKey(list[idx])) {
                    // small dot = long-press for skin tones
                    canvas.drawCircle((col + 1) * cellW - 7f * density, y + cellH - 7f * density,
                        2.2f * density, accentPaint)
                }
            }
        }
        canvas.restore()
        // scrollbar thumb (hint that more emojis are below)
        val maxScroll = maxEmojiScroll()
        if (maxScroll > 0f) {
            val viewport = bottom - top
            val content = viewport + maxScroll
            val thumbH = maxOf(28f * density, viewport * viewport / content)
            val thumbY = top + (viewport - thumbH) * (emojiScrollY / maxScroll)
            scrollThumbRect.set(width - 6f * density, thumbY, width - 2f * density, thumbY + thumbH)
            canvas.drawRoundRect(scrollThumbRect, 2f * density, 2f * density, keyPressPaint)
        }
        // No category name/count pill (removed per user request);
        // the tab icons alone identify each category.
    }

    private fun maxEmojiScroll(): Float {
        val rows = (currentEmojis().size + 7) / 8
        val content = rows * emojiCellH()
        val viewport = emojiGridBottom() - emojiGridTop()
        return maxOf(0f, content - viewport)
    }

    private fun stopFling() {
        flingRunnable?.let { handler.removeCallbacks(it) }
        flingRunnable = null
    }

    private fun startFling() {
        stopFling()
        if (kotlin.math.abs(emojiVelocity) < 250f) return
        flingRunnable = object : Runnable {
            override fun run() {
                emojiScrollY = (emojiScrollY + emojiVelocity * 0.016f)
                    .coerceIn(0f, maxEmojiScroll())
                emojiVelocity *= 0.92f
                invalidate(0, barH.toInt(), width, emojiGridBottom().toInt())
                if (kotlin.math.abs(emojiVelocity) > 40f &&
                    emojiScrollY > 0f && emojiScrollY < maxEmojiScroll()) {
                    handler.postDelayed(this, 16)
                } else flingRunnable = null
            }
        }
        handler.post(flingRunnable!!)
    }

    private fun pickEmoji(emoji: String) {
        listener?.onText(emoji)
        recentEmojis.remove(emoji)
        recentEmojis.add(0, emoji)
        while (recentEmojis.size > 40) recentEmojis.removeAt(recentEmojis.size - 1)
        prefs.edit().putString("recent_emoji", recentEmojis.joinToString(" ")).apply()
    }

    // ---- touch ----
    private fun invalidateRect(r: RectF) {
        invalidate(r.left.toInt() - 2, r.top.toInt() - 2, r.right.toInt() + 2, r.bottom.toInt() + 2)
    }

    private fun findKey(x: Float, y: Float): Placed? {
        for (p in placed) if (p.rect.contains(x, y)) return p
        // nearest-key fallback inside the key area (fast typing on gaps)
        var best: Placed? = null
        var bestDist = Float.MAX_VALUE
        for (p in placed) {
            val dx = x - p.rect.centerX(); val dy = y - p.rect.centerY()
            val d = dx * dx + dy * dy
            if (d < bestDist) { bestDist = d; best = p }
        }
        return best
    }

    private fun fireKey(key: Key) {
        val l = listener ?: return
        when (key.action) {
            "SHIFT" -> {
                val now = System.currentTimeMillis()
                shiftState = when {
                    shiftState == 2 -> 0
                    now - lastShiftTap < 350 -> 2
                    shiftState == 1 -> 0
                    else -> 1
                }
                lastShiftTap = now
                shiftAnimStart = nowMs(); kickAnimation()
                invalidate() // letter case labels change everywhere
            }
            "DEL" -> l.onBackspace(false)
            "ENTER" -> l.onEnter()
            "SPACE" -> l.onSpace()
            "SYM" -> { symbolPage2 = false; setMode(KbMode.SYMBOLS) }
            "SYM2" -> { symbolPage2 = true; layoutKeys(); invalidate() }
            "ABC" -> setMode(KbMode.ALPHA)
            "PADLANG" -> {
                padDigitBangla = !padBanglaDigits()
                modeAnimStart = nowMs(); kickAnimation()
                invalidate()
            }
            "EMOJI" -> setMode(KbMode.EMOJI)
            "LANG" -> l.onLanguageToggle()
            else -> {
                if (key.action.startsWith("PADQ")) {
                    // quick row inserts the other script's digit directly
                    val d = key.action[4] - '0'
                    l.onText(if (padBanglaDigits()) d.toString()
                        else BN_DIGITS[d].toString())
                    return
                }
                var text = key.action
                if (mode == KbMode.ALPHA && key.isLetter && shiftState > 0) {
                    text = key.upperLabel
                    if (shiftState == 1) { shiftState = 0; invalidate() }
                } else if (text.length == 1 && text[0].isDigit() &&
                    (if (mode == KbMode.NUMPAD) padBanglaDigits() else banglaMode)) {
                    text = BN_DIGITS[text[0] - '0'].toString() // show == insert
                } else if (dariShown() && text == ".") {
                    text = "।" // dari; long-press gives "." (see alternates)
                }
                l.onText(text)
            }
        }
    }

    private fun showPreview(pointerId: Int, p: Placed, x: Float) {
        if (!settings.previewOn || p.key.action.length != 1) {
            previewText = null; previewPointerId = -1; return
        }
        var text = p.key.action
        if (mode == KbMode.ALPHA && p.key.isLetter && shiftState > 0) text = p.key.upperLabel
        else if (text.length == 1 && text[0].isDigit() &&
            (if (mode == KbMode.NUMPAD) padBanglaDigits() else banglaMode))
            text = BN_DIGITS[text[0] - '0'].toString()
        else if (dariShown() && text == ".") text = "।"
        previewText = listener?.previewText(text) ?: text
        previewPointerId = pointerId
        previewAnimStart = nowMs(); kickAnimation()
        movePreview(p, x)
    }

    private fun movePreview(p: Placed, x: Float) {
        val w = maxOf(p.rect.width() * 1.25f, 54f * density)
        val h = rowH * 1.18f
        val cx = x.coerceIn(w / 2 + gapH, width - w / 2 - gapH)
        val bottom = (p.rect.top - gapV).coerceAtLeast(barH + h)
        val old = RectF(previewRect)
        previewRect.set(cx - w / 2, bottom - h, cx + w / 2, bottom)
        invalidateRect(old); invalidateRect(previewRect)
    }

    private fun hidePreview(pointerId: Int) {
        if (pointerId != previewPointerId) return
        previewText = null; previewPointerId = -1
        invalidateRect(previewRect)
    }

    private fun handleDown(pointerId: Int, x: Float, y: Float) {
        // A new touch supersedes any pending long-press and any visible popup.
        longPressRunnable?.let { handler.removeCallbacks(it) }
        longPressRunnable = null
        if (altPopup.isNotEmpty() || tonePopup.isNotEmpty()) dismissPopups()
        if (y < barH) {
            when {
                mode == KbMode.EMOJI -> {
                    val tabs = TAB_ICONS.size
                    val idx = (x / (width / tabs.toFloat())).toInt().coerceIn(0, tabs - 1)
                    if (idx != emojiCategory) {
                        emojiCategory = idx
                        emojiScrollY = 0f
                        invalidate()
                    }
                }
                mode == KbMode.CLIPBOARD -> {
                    when {
                        x > width - 48f * density -> setMode(KbMode.ALPHA) // X
                        clipboardItems.isNotEmpty() && x > width - 170f * density ->
                            listener?.onClipboardClear()
                    }
                }
                toolbarVisible() -> {
                    val items = toolbarItems()
                    val idx = (x / (width / items.size.toFloat())).toInt()
                        .coerceIn(0, items.size - 1)
                    toolbarPressed = idx
                    invalidate(0, 0, width, barH.toInt())
                    onToolbarTap(items[idx].id)
                }
                suggestions.isNotEmpty() && composingPreview.isEmpty() -> {
                    val slot = (x / (width / 3f)).toInt().coerceIn(0, 2)
                    val idx = intArrayOf(1, 0, 2)[slot]
                    if (idx in suggestions.indices) listener?.onSuggestion(suggestions[idx])
                }
            }
            return
        }
        if (mode == KbMode.CLIPBOARD && y < clipListBottom()) {
            clipTouchActive = true
            clipPointerId = pointerId
            clipTouchStartY = y
            clipScrollStart = clipScrollY
            clipMoved = 0f
            clipLongPressed = false
            val idx = ((y - clipListTop() - 4f * density + clipScrollY) / clipRowH()).toInt()
            clipPressedIndex = if (idx in clipboardItems.indices) idx else -1
            if (clipPressedIndex >= 0) {
                val item = clipboardItems[clipPressedIndex]
                clipLongPress = Runnable {
                    clipLongPressed = true
                    listener?.onClipboardDelete(item) // service pushes new list
                }
                handler.postDelayed(clipLongPress!!, 450)
            }
            invalidate()
            return
        }
        if (mode == KbMode.EMOJI && y < emojiGridBottom()) {
            stopFling()
            emojiTouchActive = true
            emojiPointerId = pointerId
            emojiScrollStart = emojiScrollY
            emojiTouchStartY = y; emojiLastY = y; emojiMoved = 0f
            emojiVelocity = 0f; emojiLastMoveTime = System.currentTimeMillis()
            val col = (x / emojiCellW()).toInt().coerceIn(0, 7)
            val row = ((y - emojiGridTop() + emojiScrollY) / emojiCellH()).toInt()
            val idx = row * 8 + col
            val list = currentEmojis()
            emojiPressedIndex = if (idx in list.indices) idx else -1
            // long-press a people/hand emoji -> skin-tone picker
            if (emojiPressedIndex >= 0) {
                val base = list[emojiPressedIndex]
                val variants = EmojiData.toneVariants[base]
                if (variants != null) {
                    val cellCx = col * emojiCellW() + emojiCellW() / 2
                    val cellTop = emojiGridTop() + row * emojiCellH() - emojiScrollY
                    toneLongPress = Runnable {
                        val all = listOf(base) + variants
                        val cols = minOf(6, all.size)
                        val rowsN = (all.size + cols - 1) / cols
                        val cell = emojiCellH()
                        val pw = cols * cell
                        val startX = (cellCx - pw / 2).coerceIn(4f * density, width - pw - 4f * density)
                        val startY = (cellTop - rowsN * cell - 8f * density)
                            .coerceAtLeast(barH + 4f * density)
                        popupAnimStart = nowMs(); kickAnimation()
                        tonePopup = all.mapIndexed { i, e ->
                            val cx0 = startX + (i % cols) * cell
                            val cy0 = startY + (i / cols) * cell
                            Placed(Key(e, e), RectF(cx0, cy0, cx0 + cell, cy0 + cell))
                        }
                        toneSelected = 0
                        invalidate()
                    }
                    handler.postDelayed(toneLongPress!!, 350)
                }
            }
            invalidate(0, barH.toInt(), width, emojiGridBottom().toInt())
            return
        }
        val p = findKey(x, y) ?: return
        pointerKeys[pointerId] = p
        pressedKeys.add(p)
        pressStart[p] = nowMs(); releaseStart.remove(p); kickAnimation()
        invalidateRect(p.rect)
        showPreview(pointerId, p, x)
        if (p.key.action == "SPACE") {
            spacePointerId = pointerId
            spaceStartX = x
            spaceStepsSent = 0
            spaceSwiped = false
        }
        // fire immediately on touch-down: zero perceived typing lag
        // (a space swipe later takes the space back — see handleMove)
        fireKey(p.key)
        if (p.key.action == "DEL") {
            val startTime = System.currentTimeMillis()
            var interval = 45L
            repeatRunnable = object : Runnable {
                override fun run() {
                    val held = System.currentTimeMillis() - startTime
                    if (held > 1500) {
                        listener?.onBackspaceWord() // long hold: delete whole words
                        handler.postDelayed(this, 180)
                    } else {
                        listener?.onBackspace(true)
                        interval = maxOf(25L, interval - 3) // accelerate 45 -> 25 ms
                        handler.postDelayed(this, interval)
                    }
                }
            }
            handler.postDelayed(repeatRunnable!!, 350)
        } else if (p.key.alternates.isNotEmpty() && altPopup.isEmpty()) {
            // ?123 opens the symbols layout only (tap or long-press);
            // the number pad opens from the toolbar 123 icon or
            // auto-detect in numeric fields, never from ?123.
            altPointerId = pointerId
            longPressRunnable = Runnable {
                if (pointerKeys[pointerId] != p) return@Runnable
                // BN punctuation key inserts dari; "." is its first alternate
                val alts = if (banglaMode && p.key.action == ".")
                    listOf(".", ",", "?", "!", ";", ":", "'", "\"", "-", "…")
                else p.key.alternates
                val pw = minOf(width / alts.size.toFloat(), 52f * density)
                var startX = (p.rect.centerX() - pw * alts.size / 2)
                    .coerceIn(gapH, width - pw * alts.size - gapH)
                // top row (number row): popup below the key, else above
                val top = if (p.rect.top - curRowH - gapV < barH) p.rect.bottom + gapV
                    else p.rect.top - curRowH - gapV
                popupAnimStart = nowMs(); kickAnimation()
                altPopup = alts.map { a ->
                    val r = RectF(startX, top, startX + pw - gapH, top + curRowH)
                    startX += pw
                    Placed(Key(a, a), r)
                }
                altSelected = if (banglaMode && p.key.action == ".") 0 else alts.size / 2
                invalidate()
            }
            handler.postDelayed(longPressRunnable!!, 350)
        }
    }

    private fun handleUp(pointerId: Int, x: Float, y: Float, cancelled: Boolean) {
        hidePreview(pointerId)
        if (toolbarPressed >= 0) {
            toolbarPressed = -1
            invalidate(0, 0, width, barH.toInt())
        }
        if (pointerId == spacePointerId) {
            spacePointerId = -1
            if (spaceSwiped) {
                // swiped back to centre: restore the taken-back space
                if (!cancelled && spaceStepsSent == 0) listener?.onText(" ")
                spaceSwiped = false; invalidate()
            }
        }
        if (mode == KbMode.CLIPBOARD && clipTouchActive && pointerId == clipPointerId) {
            clipLongPress?.let { handler.removeCallbacks(it) }
            clipLongPress = null
            if (!cancelled && !clipLongPressed && clipMoved < 10f * density &&
                clipPressedIndex in clipboardItems.indices) {
                val item = clipboardItems[clipPressedIndex]
                setMode(KbMode.ALPHA)
                listener?.onClipboardPaste(item)
            }
            clipPressedIndex = -1
            clipTouchActive = false; clipPointerId = -1
            invalidate()
            return
        }
        if (pointerId == altPointerId) {
            longPressRunnable?.let { handler.removeCallbacks(it) }
            if (!cancelled && altPopup.isNotEmpty() && altSelected >= 0) {
                listener?.onAlternate(altPopup[altSelected].key.action)
            }
            if (altPopup.isNotEmpty()) { altPopup = emptyList(); altSelected = -1; invalidate() }
            altPointerId = -1
        }
        val p = pointerKeys.remove(pointerId)
        if (p != null) {
            if (p.key.action == "DEL") repeatRunnable?.let { handler.removeCallbacks(it) }
            pressedKeys.remove(p)
            pressStart.remove(p); releaseStart[p] = nowMs(); kickAnimation()
            invalidateRect(p.rect)
        }
        if (mode == KbMode.EMOJI && emojiTouchActive && pointerId == emojiPointerId) {
            toneLongPress?.let { handler.removeCallbacks(it) }
            toneLongPress = null
            if (!cancelled && tonePopup.isNotEmpty()) {
                if (toneSelected in tonePopup.indices) pickEmoji(tonePopup[toneSelected].key.action)
            } else if (!cancelled && emojiPressedIndex >= 0 && emojiMoved < 10f * density) {
                val list = currentEmojis()
                if (emojiPressedIndex in list.indices) pickEmoji(list[emojiPressedIndex])
            } else if (!cancelled && emojiMoved >= 10f * density) {
                startFling()
            }
            tonePopup = emptyList(); toneSelected = -1
            emojiPressedIndex = -1
            emojiTouchActive = false; emojiPointerId = -1
            invalidate()
        }
    }

    private fun handleEmojiMove(event: MotionEvent) {
        val i = event.findPointerIndex(emojiPointerId)
        if (i < 0) return
        val x = event.getX(i); val y = event.getY(i)
        if (tonePopup.isNotEmpty()) {
            val idx = tonePopup.indexOfFirst { it.rect.contains(x, y) }
            if (idx >= 0 && idx != toneSelected) { toneSelected = idx; invalidate() }
            return
        }
        // Anchored scrolling: offset follows total finger travel from touch
        // start, so no delta can be lost between MOVE events.
        emojiMoved = kotlin.math.abs(y - emojiTouchStartY)
        val now = System.currentTimeMillis()
        val dt = (now - emojiLastMoveTime).coerceAtLeast(1)
        val dy = emojiLastY - y
        emojiVelocity = emojiVelocity * 0.65f + (dy * 1000f / dt) * 0.35f
        emojiLastMoveTime = now
        emojiLastY = y
        if (emojiMoved > 4f * density) {
            toneLongPress?.let { handler.removeCallbacks(it) }
            toneLongPress = null
            emojiPressedIndex = -1
            emojiScrollY = (emojiScrollStart + (emojiTouchStartY - y))
                .coerceIn(0f, maxEmojiScroll())
            invalidate(0, barH.toInt(), width, emojiGridBottom().toInt())
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            // The IME window parent must never steal our drags (emoji scroll).
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                handleDown(event.getPointerId(i), event.getX(i), event.getY(i))
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == KbMode.CLIPBOARD && clipTouchActive) {
                    val i = event.findPointerIndex(clipPointerId)
                    if (i >= 0) {
                        val y = event.getY(i)
                        clipMoved = kotlin.math.abs(y - clipTouchStartY)
                        if (clipMoved > 8f * density) {
                            clipLongPress?.let { handler.removeCallbacks(it) }
                            clipLongPress = null
                            clipPressedIndex = -1
                            clipScrollY = (clipScrollStart + (clipTouchStartY - y))
                                .coerceIn(0f, maxClipScroll())
                            invalidate()
                        }
                    }
                }
                if (spacePointerId >= 0) {
                    val i = event.findPointerIndex(spacePointerId)
                    if (i >= 0) {
                        val dx = event.getX(i) - spaceStartX
                        val threshold = 26f * density
                        val stepPx = 15f * density
                        val steps = if (kotlin.math.abs(dx) <= threshold) 0
                            else {
                                val n = ((kotlin.math.abs(dx) - threshold) / stepPx).toInt() + 1
                                if (dx > 0) n else -n
                            }
                        if (steps != spaceStepsSent) {
                            val delta = steps - spaceStepsSent
                            val first = !spaceSwiped
                            spaceSwiped = true
                            spaceStepsSent = steps
                            // first step takes back the touch-down space
                            listener?.onCursorMove(delta, first)
                            invalidate()
                        }
                    }
                }
                if (previewText != null) {
                    val pi = event.findPointerIndex(previewPointerId)
                    val pp = pointerKeys[previewPointerId]
                    if (pi >= 0 && pp != null) movePreview(pp, event.getX(pi))
                }
                if (mode == KbMode.EMOJI && emojiTouchActive) {
                    handleEmojiMove(event)
                } else if (altPopup.isNotEmpty()) {
                    val i = event.findPointerIndex(altPointerId)
                    if (i >= 0) {
                        val x = event.getX(i)
                        val idx = altPopup.indexOfFirst { x >= it.rect.left - gapH && x <= it.rect.right + gapH }
                        if (idx >= 0 && idx != altSelected) { altSelected = idx; invalidate() }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = event.actionIndex
                handleUp(event.getPointerId(i), event.getX(i), event.getY(i), false)
            }
            MotionEvent.ACTION_CANCEL -> {
                longPressRunnable?.let { handler.removeCallbacks(it) }
                repeatRunnable?.let { handler.removeCallbacks(it) }
                altPopup = emptyList(); altSelected = -1; altPointerId = -1
                pointerKeys.clear(); pressedKeys.clear(); emojiPressedIndex = -1
                emojiTouchActive = false; emojiPointerId = -1; tonePopup = emptyList(); toneSelected = -1
                toneLongPress?.let { handler.removeCallbacks(it) }; toneLongPress = null
                clipLongPress?.let { handler.removeCallbacks(it) }; clipLongPress = null
                clipTouchActive = false; clipPointerId = -1; clipPressedIndex = -1
                spacePointerId = -1; spaceSwiped = false; toolbarPressed = -1
                stopFling()
                invalidate()
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        dismissPopups()
        longPressRunnable?.let { handler.removeCallbacks(it) }
        repeatRunnable?.let { handler.removeCallbacks(it) }
        toneLongPress?.let { handler.removeCallbacks(it) }
        clipLongPress?.let { handler.removeCallbacks(it) }
        stopFling()
        super.onDetachedFromWindow()
    }
}
