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
}

enum class KbMode { ALPHA, SYMBOLS, EMOJI }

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

    private val density = resources.displayMetrics.density
    // geometry driven by user settings (see applySettings)
    private var barH = 38f * density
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
        layoutKeys()
        requestLayout()
        modeAnimStart = nowMs(); kickAnimation()
        invalidate()
    }

    fun setBanglaMode(b: Boolean) {
        dismissPopups()
        banglaMode = b
        layoutKeys() // labels (EN/BN toggle, অভ্র/English space) depend on mode
        modeAnimStart = nowMs(); kickAnimation()
        invalidate()
    }

    /** Apply user settings + theme live (called on every keyboard open). */
    fun applySettings(s: KbSettings) {
        settings = s
        theme = KbTheme.load(s.themeIndex)
        accentColor = if (s.accentOverride != 0) s.accentOverride else theme.accent
        barH = if (s.suggestionBarOn || mode == KbMode.EMOJI) 38f * density else 0f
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
        setMeasuredDimension(w, (barH + 4 * rowH + gapV * 2).toInt())
    }

    // ---- layouts (precomputed rows; dynamic labels resolved at draw time) ----
    private companion object {
        val TAB_ICONS = arrayOf(
            KbIcon.RECENT, KbIcon.EMOJI, KbIcon.PERSON, KbIcon.PAW, KbIcon.FOOD,
            KbIcon.FLIGHT, KbIcon.SPORTS, KbIcon.OBJECTS, KbIcon.SYMBOLS, KbIcon.FLAG
        )
        val ALT = mapOf(
            "a" to listOf("à", "á", "â", "ä", "ã", "å", "æ"),
            "e" to listOf("è", "é", "ê", "ë"),
            "i" to listOf("ì", "í", "î", "ï"),
            "o" to listOf("ò", "ó", "ô", "ö", "õ", "ø"),
            "u" to listOf("ù", "ú", "û", "ü"),
            "n" to listOf("ñ"), "c" to listOf("ç"), "s" to listOf("ß", "ś"),
            "y" to listOf("ý", "ÿ"), "l" to listOf("ł"), "z" to listOf("ź", "ż")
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
        val EMOJI_BOTTOM: List<List<Key>> = listOf(
            listOf(
                Key("ABC", "ABC", 1.6f),
                Key("EN", "LANG", 1.1f),
                Key(",", ",", 0.9f),
                Key("English", "SPACE", 4.6f),
                Key(".", ".", 0.9f),
                Key("", "DEL", 1.5f),
                Key("", "ENTER", 1.6f)
            )
        )
    }

    private fun currentRows(): List<List<Key>> = when (mode) {
        KbMode.ALPHA -> ALPHA_ROWS
        KbMode.SYMBOLS -> if (symbolPage2) SYM2_ROWS else SYM_ROWS
        KbMode.EMOJI -> EMOJI_BOTTOM
    }

    private fun layoutKeys() {
        placed.clear()
        if (width == 0) return
        val rows = currentRows()
        // emoji mode: bottom row sits at the very bottom, grid above it
        var y = if (mode == KbMode.EMOJI) height - rowH - gapV else barH + gapV
        for (row in rows) {
            var totalWeight = 0f
            for (k in row) totalWeight += k.weight
            val unit = (width - gapH * 2) / maxOf(totalWeight, 10f)
            var x = gapH + (width - gapH * 2 - unit * totalWeight) / 2f
            for (key in row) {
                val w = unit * key.weight
                placed.add(Placed(key, RectF(x + gapH / 2, y + gapV / 2, x + w - gapH / 2, y + rowH - gapV / 2)))
                x += w
            }
            y += rowH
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
        } else if (settings.suggestionBarOn) {
            drawSuggestionBar(canvas)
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
            action.length > 1 -> specialPaint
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
        val label = when (action) {
            "LANG" -> if (banglaMode) "BN" else "EN"
            "SPACE" -> if (banglaMode) "অভ্র" else "English"
            else -> if (mode == KbMode.ALPHA && p.key.isLetter && shiftState > 0)
                p.key.upperLabel else p.key.label
        }
        val tp = if (label.length > 2 && action != "SPACE") smallTextPaint else textPaint
        val oldColor = tp.color
        if (action == "SPACE") tp.color = theme.muted
        val ty = p.rect.centerY() - (tp.descent() + tp.ascent()) / 2
        canvas.drawText(label, p.rect.centerX(), ty, tp)
        tp.color = oldColor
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
            canvas.drawText("No recent emojis yet", width / 2f, (top + bottom) / 2, barTextPaint)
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
        // category name + count pill
        if (emojiCategory > 0) {
            val label = EmojiData.categoryNames[emojiCategory - 1] +
                " · " + EmojiData.count(emojiCategory - 1)
            barTextPaint.textSize = 12f * density
            barTextPaint.color = theme.muted
            val tw = barTextPaint.measureText(label)
            pillRect.set(8f * density, bottom - 26f * density, 8f * density + tw + 16f * density, bottom - 6f * density)
            canvas.drawRoundRect(pillRect, 10f * density, 10f * density, specialPaint)
            canvas.drawText(label, pillRect.centerX(),
                pillRect.centerY() - (barTextPaint.descent() + barTextPaint.ascent()) / 2, barTextPaint)
        }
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
            "EMOJI" -> setMode(KbMode.EMOJI)
            "LANG" -> l.onLanguageToggle()
            else -> {
                var text = key.action
                if (mode == KbMode.ALPHA && key.isLetter && shiftState > 0) {
                    text = key.upperLabel
                    if (shiftState == 1) { shiftState = 0; invalidate() }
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
            if (mode == KbMode.EMOJI) {
                val tabs = TAB_ICONS.size
                val idx = (x / (width / tabs.toFloat())).toInt().coerceIn(0, tabs - 1)
                if (idx != emojiCategory) {
                    emojiCategory = idx
                    emojiScrollY = 0f
                    invalidate()
                }
            } else if (suggestions.isNotEmpty() && composingPreview.isEmpty()) {
                val slot = (x / (width / 3f)).toInt().coerceIn(0, 2)
                val idx = intArrayOf(1, 0, 2)[slot]
                if (idx in suggestions.indices) listener?.onSuggestion(suggestions[idx])
            }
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
        // fire immediately on touch-down: zero perceived typing lag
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
            altPointerId = pointerId
            longPressRunnable = Runnable {
                if (pointerKeys[pointerId] != p) return@Runnable
                val alts = p.key.alternates
                val pw = minOf(width / alts.size.toFloat(), 52f * density)
                var startX = (p.rect.centerX() - pw * alts.size / 2)
                    .coerceIn(gapH, width - pw * alts.size - gapH)
                val top = (p.rect.top - rowH - gapV).coerceAtLeast(barH)
                popupAnimStart = nowMs(); kickAnimation()
                altPopup = alts.map { a ->
                    val r = RectF(startX, top, startX + pw - gapH, top + rowH)
                    startX += pw
                    Placed(Key(a, a), r)
                }
                altSelected = alts.size / 2
                invalidate()
            }
            handler.postDelayed(longPressRunnable!!, 350)
        }
    }

    private fun handleUp(pointerId: Int, x: Float, y: Float, cancelled: Boolean) {
        hidePreview(pointerId)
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
        stopFling()
        super.onDetachedFromWindow()
    }
}
