package com.nakib.halkaboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View

/** Actions the keyboard sends to the IME service. */
interface KeyListener {
    fun onText(text: String)
    fun onBackspace()
    fun onEnter()
    fun onSpace()
    fun onToolbar(action: String) // copy, paste, cut, all
    fun onSuggestion(word: String)
    fun onLanguageToggle()
}

enum class KbMode { ALPHA, SYMBOLS, EMOJI }

private data class Key(
    val label: String,
    val action: String, // text to insert, or special: SHIFT, DEL, ENTER, SPACE, SYM, ABC, EMOJI, LANG, COMMA, PERIOD
    val weight: Float = 1f,
    val alternates: List<String> = emptyList()
)

/**
 * The whole keyboard is this ONE custom View, drawn on Canvas.
 * No layouts, no images, no Compose — minimal RAM for 2 GB devices.
 */
class KeyboardView(context: Context) : View(context) {

    var listener: KeyListener? = null
    var mode: KbMode = KbMode.ALPHA
        private set
    var banglaMode: Boolean = false
    var shiftState: Int = 0 // 0 off, 1 once, 2 caps lock

    private var suggestions: List<String> = emptyList()
    private var composingPreview: String = ""

    private val density = resources.displayMetrics.density
    private val barH = 46f * density
    private val rowH = 54f * density
    private val gap = 3f * density

    private val bgPaint = Paint().apply { color = Color.parseColor("#16181D") }
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2A2E37") }
    private val keyPressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3D434F") }
    private val specialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#21242C") }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F5A623") }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER
    }
    private val smallTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C9CED6"); textAlign = Paint.Align.CENTER
    }
    private val barTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E8EBF0"); textAlign = Paint.Align.CENTER
    }

    private data class Placed(val key: Key, val rect: RectF)
    private var placed: List<Placed> = emptyList()
    private var pressed: Placed? = null
    private var altPopup: List<Placed> = emptyList()
    private var altSelected: Int = -1
    private var emojiPage = 0

    private val handler = Handler(Looper.getMainLooper())
    private var longPressRunnable: Runnable? = null
    private var repeatRunnable: Runnable? = null
    private var lastShiftTap = 0L

    fun setSuggestions(list: List<String>) { suggestions = list; invalidate() }
    fun setComposingPreview(text: String) { composingPreview = text; invalidate() }

    fun setMode(m: KbMode) { mode = m; requestLayout(); invalidate() }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        val rows = if (mode == KbMode.EMOJI) 5 else 4
        setMeasuredDimension(w, (barH + rows * rowH + gap * 2).toInt())
    }

    private fun alphaRows(): List<List<Key>> {
        val alt = mapOf(
            "a" to listOf("à", "á", "â", "ä", "ã", "å", "æ"),
            "e" to listOf("è", "é", "ê", "ë"),
            "i" to listOf("ì", "í", "î", "ï"),
            "o" to listOf("ò", "ó", "ô", "ö", "õ", "ø"),
            "u" to listOf("ù", "ú", "û", "ü"),
            "n" to listOf("ñ"), "c" to listOf("ç"), "s" to listOf("ß", "ś"),
            "y" to listOf("ý", "ÿ"), "l" to listOf("ł"), "z" to listOf("ź", "ż")
        )
        fun letters(s: String) = s.map { Key(it.toString(), it.toString(), 1f, alt[it.toString()] ?: emptyList()) }
        return listOf(
            letters("qwertyuiop"),
            letters("asdfghjkl"),
            listOf(Key("⇧", "SHIFT", 1.5f)) + letters("zxcvbnm") + listOf(Key("⌫", "DEL", 1.5f)),
            listOf(
                Key("?123", "SYM", 1.4f),
                Key(if (banglaMode) "বাং" else "EN", "LANG", 1.1f),
                Key("😀", "EMOJI", 1f),
                Key(",", ",", 0.9f),
                Key(if (banglaMode) "বাংলা (Avro)" else "English", "SPACE", 4.2f),
                Key(".", ".", 0.9f, listOf(",", "?", "!", ";", ":", "'", "\"", "-", "…")),
                Key("⏎", "ENTER", 1.5f)
            )
        )
    }

    private fun symbolRows(): List<List<Key>> {
        fun keys(s: List<String>) = s.map { Key(it, it) }
        return listOf(
            keys(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")),
            keys(listOf("@", "#", "৳", "%", "&", "-", "+", "(", ")", "/")),
            listOf(Key("=\\<", "SYM2", 1.5f)) +
                keys(listOf("*", "\"", "'", ":", ";", "!", "?")) +
                listOf(Key("⌫", "DEL", 1.5f)),
            listOf(
                Key("ABC", "ABC", 1.4f),
                Key(if (banglaMode) "বাং" else "EN", "LANG", 1.1f),
                Key("😀", "EMOJI", 1f),
                Key(",", ",", 0.9f),
                Key(" ", "SPACE", 4.2f),
                Key(".", ".", 0.9f),
                Key("⏎", "ENTER", 1.5f)
            )
        )
    }

    private fun symbol2Rows(): List<List<Key>> {
        fun keys(s: List<String>) = s.map { Key(it, it) }
        return listOf(
            keys(listOf("~", "`", "|", "•", "√", "π", "÷", "×", "§", "Δ")),
            keys(listOf("£", "¥", "€", "¢", "^", "°", "=", "{", "}", "\\")),
            listOf(Key("?123", "SYM", 1.5f)) +
                keys(listOf("[", "]", "<", ">", "_", "©", "®")) +
                listOf(Key("⌫", "DEL", 1.5f)),
            listOf(
                Key("ABC", "ABC", 1.4f),
                Key(if (banglaMode) "বাং" else "EN", "LANG", 1.1f),
                Key("😀", "EMOJI", 1f),
                Key(",", ",", 0.9f),
                Key(" ", "SPACE", 4.2f),
                Key(".", ".", 0.9f),
                Key("⏎", "ENTER", 1.5f)
            )
        )
    }

    private var symbolPage2 = false

    private val emojis = listOf(
        "😀", "😁", "😂", "🤣", "😊", "😍", "😘", "😎", "🤔", "😴",
        "😭", "😡", "🥺", "😱", "🤯", "🥳", "😇", "🙃", "😉", "😌",
        "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "💔", "💯", "🔥",
        "👍", "👎", "👏", "🙏", "🤲", "💪", "👌", "✌️", "🤟", "👋",
        "🎉", "🎂", "🎁", "🌹", "🌸", "☀️", "🌙", "⭐", "⚡", "🌧️",
        "🍔", "🍕", "🍟", "🍗", "🍚", "🍵", "☕", "🥤", "🍎", "🍌",
        "⚽", "🏏", "🎮", "🎵", "📱", "💻", "📚", "✏️", "💰", "🚗",
        "🐱", "🐶", "🐦", "🐟", "🦋", "🌳", "🏠", "🕌", "🇧🇩", "✅",
        "❌", "⚠️", "💡", "🔔", "⏰", "📅", "✈️", "🚀", "🎯", "🏆",
        "😴", "🤒", "🤧", "😷", "🥵", "🥶", "🤠", "👑", "💎", "🎈",
        "🙂", "😐", "😑", "🙄", "😏", "😬", "🤐", "🤫", "🤭", "🫡",
        "🥰", "😋", "😛", "😜", "🤪", "😝", "🤑", "🤗", "🤨", "🧐"
    )

    private fun emojiRows(): List<List<Key>> {
        val perPage = 40
        val pages = (emojis.size + perPage - 1) / perPage
        if (emojiPage >= pages) emojiPage = 0
        val slice = emojis.subList(emojiPage * perPage, minOf((emojiPage + 1) * perPage, emojis.size))
        val rows = mutableListOf<List<Key>>()
        var i = 0
        while (i < slice.size) {
            rows.add(slice.subList(i, minOf(i + 10, slice.size)).map { Key(it, it) })
            i += 10
        }
        while (rows.size < 4) rows.add(emptyList())
        rows.add(listOf(
            Key("ABC", "ABC", 1.6f),
            Key("◀", "EMOJI_PREV", 1f),
            Key("${emojiPage + 1}/$pages", "NONE", 1.4f),
            Key("▶", "EMOJI_NEXT", 1f),
            Key(" ", "SPACE", 3f),
            Key("⌫", "DEL", 1.6f)
        ))
        return rows
    }

    private fun currentRows(): List<List<Key>> = when (mode) {
        KbMode.ALPHA -> alphaRows()
        KbMode.SYMBOLS -> if (symbolPage2) symbol2Rows() else symbolRows()
        KbMode.EMOJI -> emojiRows()
    }

    private fun layoutKeys() {
        val rows = currentRows()
        val result = mutableListOf<Placed>()
        var y = barH + gap
        for (row in rows) {
            if (row.isEmpty()) { y += rowH; continue }
            val totalWeight = row.sumOf { it.weight.toDouble() }.toFloat()
            // center shorter rows (e.g. asdfghjkl)
            val unit = (width - gap * 2) / maxOf(totalWeight, 10f)
            var x = gap + (width - gap * 2 - unit * totalWeight) / 2f
            for (key in row) {
                val w = unit * key.weight
                result.add(Placed(key, RectF(x + gap / 2, y + gap / 2, x + w - gap / 2, y + rowH - gap / 2)))
                x += w
            }
            y += rowH
        }
        placed = result
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutKeys()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        drawBar(canvas)
        if (placed.isEmpty()) layoutKeys()
        textPaint.textSize = 19f * density
        smallTextPaint.textSize = 13f * density
        for (p in placed) {
            val isSpecial = p.key.action.length > 1
            val paint = when {
                p == pressed -> keyPressPaint
                p.key.action == "ENTER" -> accentPaint
                p.key.action == "SHIFT" && shiftState > 0 -> accentPaint
                isSpecial -> specialPaint
                else -> keyPaint
            }
            canvas.drawRoundRect(p.rect, 8f * density, 8f * density, paint)
            var label = p.key.label
            if (mode == KbMode.ALPHA && label.length == 1 && label[0].isLetter() && shiftState > 0)
                label = label.uppercase()
            val paintForText = if (label.length > 2 && p.key.action != "SPACE") smallTextPaint else textPaint
            if (p.key.action == "ENTER" || (p.key.action == "SHIFT" && shiftState > 0)) {
                paintForText.color = Color.parseColor("#16181D")
            }
            val ty = p.rect.centerY() - (paintForText.descent() + paintForText.ascent()) / 2
            canvas.drawText(label, p.rect.centerX(), ty, paintForText)
            paintForText.color = if (paintForText == smallTextPaint)
                Color.parseColor("#C9CED6") else Color.WHITE
            if (p.key.action == "SHIFT" && shiftState == 2) {
                canvas.drawCircle(p.rect.centerX(), p.rect.bottom - 7f * density, 2.5f * density,
                    Paint().apply { color = Color.parseColor("#16181D") })
            }
        }
        // alternates popup
        for ((idx, p) in altPopup.withIndex()) {
            canvas.drawRoundRect(p.rect, 8f * density, 8f * density,
                if (idx == altSelected) accentPaint else keyPressPaint)
            val ty = p.rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
            textPaint.color = if (idx == altSelected) Color.parseColor("#16181D") else Color.WHITE
            canvas.drawText(p.key.label, p.rect.centerX(), ty, textPaint)
            textPaint.color = Color.WHITE
        }
    }

    private val toolbar = listOf("⧉ Copy" to "copy", "Paste" to "paste", "Cut" to "cut", "All" to "all")

    private fun drawBar(canvas: Canvas) {
        barTextPaint.textSize = 13.5f * density
        val toolW = width * 0.115f
        for ((i, t) in toolbar.withIndex()) {
            val cx = toolW * i + toolW / 2
            val ty = barH / 2 - (barTextPaint.descent() + barTextPaint.ascent()) / 2
            barTextPaint.color = Color.parseColor("#9AA3B2")
            canvas.drawText(t.first, cx, ty, barTextPaint)
        }
        val startX = toolW * toolbar.size
        val areaW = width - startX
        if (composingPreview.isNotEmpty()) {
            barTextPaint.textSize = 18f * density
            barTextPaint.color = Color.parseColor("#F5A623")
            val ty = barH / 2 - (barTextPaint.descent() + barTextPaint.ascent()) / 2
            canvas.drawText(composingPreview, startX + areaW / 2, ty, barTextPaint)
        } else if (suggestions.isNotEmpty()) {
            barTextPaint.textSize = 16f * density
            barTextPaint.color = Color.parseColor("#E8EBF0")
            val slotW = areaW / 3f
            for ((i, s) in suggestions.take(3).withIndex()) {
                val ty = barH / 2 - (barTextPaint.descent() + barTextPaint.ascent()) / 2
                canvas.drawText(s, startX + slotW * i + slotW / 2, ty, barTextPaint)
                if (i > 0) {
                    canvas.drawLine(startX + slotW * i, barH * 0.25f, startX + slotW * i, barH * 0.75f,
                        Paint().apply { color = Color.parseColor("#2A2E37"); strokeWidth = density })
                }
            }
        }
    }

    private fun barTap(x: Float): Boolean {
        val toolW = width * 0.115f
        if (x < toolW * toolbar.size) {
            val idx = (x / toolW).toInt().coerceIn(0, toolbar.size - 1)
            listener?.onToolbar(toolbar[idx].second)
            return true
        }
        if (suggestions.isNotEmpty() && composingPreview.isEmpty()) {
            val startX = toolW * toolbar.size
            val slotW = (width - startX) / 3f
            val idx = ((x - startX) / slotW).toInt()
            if (idx in suggestions.indices) listener?.onSuggestion(suggestions[idx])
            return true
        }
        return true
    }

    private fun findKey(x: Float, y: Float): Placed? =
        placed.firstOrNull { it.rect.contains(x, y) }
            ?: placed.minByOrNull {
                val dx = x - it.rect.centerX(); val dy = y - it.rect.centerY()
                dx * dx + dy * dy
            }?.takeIf { y > barH }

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
                invalidate()
            }
            "DEL" -> l.onBackspace()
            "ENTER" -> l.onEnter()
            "SPACE" -> l.onSpace()
            "SYM" -> { symbolPage2 = false; setMode(KbMode.SYMBOLS) }
            "SYM2" -> { symbolPage2 = true; layoutKeys(); invalidate() }
            "ABC" -> setMode(KbMode.ALPHA)
            "EMOJI" -> setMode(KbMode.EMOJI)
            "EMOJI_NEXT" -> { emojiPage++; layoutKeys(); invalidate() }
            "EMOJI_PREV" -> { if (emojiPage > 0) emojiPage--; layoutKeys(); invalidate() }
            "LANG" -> l.onLanguageToggle()
            "NONE" -> {}
            else -> {
                var text = key.action
                if (mode == KbMode.ALPHA && text.length == 1 && text[0].isLetter() && shiftState > 0) {
                    text = text.uppercase()
                    if (shiftState == 1) shiftState = 0
                }
                l.onText(text)
                invalidate()
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x; val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (y < barH) { barTap(x); return true }
                val p = findKey(x, y) ?: return true
                pressed = p
                invalidate()
                if (p.key.action == "DEL") {
                    fireKey(p.key)
                    repeatRunnable = object : Runnable {
                        override fun run() {
                            listener?.onBackspace()
                            handler.postDelayed(this, 55)
                        }
                    }
                    handler.postDelayed(repeatRunnable!!, 400)
                } else if (p.key.alternates.isNotEmpty()) {
                    longPressRunnable = Runnable {
                        val alts = p.key.alternates
                        val pw = minOf(width / alts.size.toFloat(), 52f * density)
                        var startX = (p.rect.centerX() - pw * alts.size / 2)
                            .coerceIn(gap, width - pw * alts.size - gap)
                        val top = (p.rect.top - rowH - gap).coerceAtLeast(barH)
                        altPopup = alts.map { a ->
                            val r = RectF(startX, top, startX + pw - gap, top + rowH)
                            startX += pw
                            Placed(Key(a, a), r)
                        }
                        altSelected = alts.size / 2
                        invalidate()
                    }
                    handler.postDelayed(longPressRunnable!!, 380)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (altPopup.isNotEmpty()) {
                    val idx = altPopup.indexOfFirst { x >= it.rect.left - gap && x <= it.rect.right + gap }
                    if (idx >= 0 && idx != altSelected) { altSelected = idx; invalidate() }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                longPressRunnable?.let { handler.removeCallbacks(it) }
                repeatRunnable?.let { handler.removeCallbacks(it) }
                val p = pressed
                pressed = null
                if (event.actionMasked == MotionEvent.ACTION_UP && p != null) {
                    if (altPopup.isNotEmpty() && altSelected >= 0) {
                        listener?.onText(altPopup[altSelected].key.action)
                    } else if (p.key.action != "DEL") {
                        fireKey(p.key)
                    }
                }
                altPopup = emptyList(); altSelected = -1
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        longPressRunnable?.let { handler.removeCallbacks(it) }
        repeatRunnable?.let { handler.removeCallbacks(it) }
        super.onDetachedFromWindow()
    }
}
