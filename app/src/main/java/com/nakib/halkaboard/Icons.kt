package com.nakib.halkaboard

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Minimal outline icons using the exact geometry of Lucide icons
 * (https://lucide.dev, lucide-static v1.94.0, ISC License —
 * Copyright (c) Lucide Contributors). Path data below is copied verbatim
 * from the official Lucide SVGs (24x24 viewBox, fill none, round caps/joins).
 *
 * Stroke weight: 1.75 units on the 24 grid (slightly thinner than the
 * Lucide default of 2, per user request for a minimal look). At draw time
 * the canvas is scaled by size/24, so the on-screen stroke is exactly
 * 1.75/24 * sizePx — never multiplied twice, never filled, no shadow.
 */
enum class KbIcon {
    EMOJI, SHIFT, BACKSPACE, ENTER, SEARCH, SEND, DONE, NEXT, PREV, GLOBE,
    RECENT, PERSON, PAW, FOOD, FLIGHT, SPORTS, OBJECTS, SYMBOLS, FLAG,
    CLIPBOARD, SETTINGS, THEME, MIC, HASH, TRASH, CLOSE, COPY, UNDO, PIN
}

object Icons {
    private const val STROKE_UNITS = 1.75f

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = STROKE_UNITS
    }

    // Official Lucide path data ("p:<svg path>") and circles ("c:cx cy r").
    private val DATA: Map<KbIcon, Array<String>> = mapOf(
        KbIcon.EMOJI to arrayOf("p:M15 10V9", "p:M16.472 15a6 6 0 0 1-8.943 0", "p:M9 10V9", "c:12 12 10"), // lucide:smile
        KbIcon.SHIFT to arrayOf("p:M9 19a1 1 0 0 0 1 1h4a1 1 0 0 0 1-1v-6a1 1 0 0 1 1-1h3.293a.707.707 0 0 0 .5-1.207l-7.086-7.086a1 1 0 0 0-1.414 0l-7.086 7.086a.707.707 0 0 0 .5 1.207H8a1 1 0 0 1 1 1z"), // lucide:arrow-big-up
        KbIcon.BACKSPACE to arrayOf("p:M10 5a2 2 0 0 0-1.344.519l-6.328 5.74a1 1 0 0 0 0 1.481l6.328 5.741A2 2 0 0 0 10 19h10a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2z", "p:m12 9 6 6", "p:m18 9-6 6"), // lucide:delete
        KbIcon.ENTER to arrayOf("p:M20 4v7a4 4 0 0 1-4 4H4", "p:m9 10-5 5 5 5"), // lucide:corner-down-left
        KbIcon.SEARCH to arrayOf("p:m21 21-4.34-4.34", "c:11 11 8"), // lucide:search
        KbIcon.SEND to arrayOf("p:M22 12H6", "p:M3.1 5.43a1 1 0 0 1 1.28-1.35l17 7a1 1 0 0 1 0 1.84l-17 7a1 1 0 0 1-1.28-1.35l2.5-5.28a3 3 0 0 0 0-2.58z"), // lucide:send-horizontal
        KbIcon.DONE to arrayOf("p:M20 6 9 17l-5-5"), // lucide:check
        KbIcon.NEXT to arrayOf("p:m9 18 6-6-6-6"), // lucide:chevron-right
        KbIcon.PREV to arrayOf("p:m15 18-6-6 6-6"), // lucide:chevron-left
        KbIcon.GLOBE to arrayOf("p:M12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20", "p:M2 12h20", "c:12 12 10"), // lucide:globe
        KbIcon.RECENT to arrayOf("p:M12 6v6l4 2", "c:12 12 10"), // lucide:clock
        KbIcon.PERSON to arrayOf("p:M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2", "c:12 7 4"), // lucide:user
        KbIcon.PAW to arrayOf("p:M9 10a5 5 0 0 1 5 5v3.5a3.5 3.5 0 0 1-6.84 1.045q-.64-2.065-2.7-2.705A3.5 3.5 0 0 1 5.5 10Z", "c:11 4 2", "c:18 8 2", "c:20 16 2"), // lucide:paw-print
        KbIcon.FOOD to arrayOf("p:M3 2v7c0 1.1.9 2 2 2h4a2 2 0 0 0 2-2V2", "p:M7 2v20", "p:M21 15V2a5 5 0 0 0-5 5v6c0 1.1.9 2 2 2zm0 0v7"), // lucide:utensils
        KbIcon.FLIGHT to arrayOf("p:M17.8 19.2 16 11l3.5-3.5C21 6 21.5 4 21 3c-1-.5-3 0-4.5 1.5L13 8 4.8 6.2c-.5-.1-.9.1-1.1.5l-.3.5c-.2.5-.1 1 .3 1.3L9 12l-2 3H4l-1 1 3 2 2 3 1-1v-3l3-2 3.5 5.3c.3.4.8.5 1.3.3l.5-.2c.4-.3.6-.7.5-1.2"), // lucide:plane
        KbIcon.SPORTS to arrayOf("p:M10 14.66V17a1 1 0 0 1-1 1 2 2 0 0 0-2 2v2", "p:M14 14.66V17a1 1 0 0 0 1 1 2 2 0 0 1 2 2v2", "p:M17.916 10H19.5A2.5 2.5 0 0 0 22 7.5V5a1 1 0 0 0-1-1h-3", "p:M4 22h16", "p:M6 9a6 6 0 0 0 12 0V3a1 1 0 0 0-1-1H7a1 1 0 0 0-1 1z", "p:M6.084 10H4.5A2.5 2.5 0 0 1 2 7.5V5a1 1 0 0 1 1-1h3"), // lucide:trophy
        KbIcon.OBJECTS to arrayOf("p:M15 14c.2-1 .7-1.7 1.5-2.5 1-.9 1.5-2.2 1.5-3.5A6 6 0 0 0 6 8c0 1 .2 2.2 1.5 3.5.7.7 1.3 1.5 1.5 2.5", "p:M9 18h6", "p:M10 22h4"), // lucide:lightbulb
        KbIcon.SYMBOLS to arrayOf("p:M2 9.5a5.5 5.5 0 0 1 9.591-3.676.56.56 0 0 0 .818 0A5.49 5.49 0 0 1 22 9.5c0 2.29-1.5 4-3 5.5l-5.492 5.313a2 2 0 0 1-3 .019L5 15c-1.5-1.5-3-3.2-3-5.5"), // lucide:heart
        KbIcon.FLAG to arrayOf("p:M4 22V4a1 1 0 0 1 .4-.8A6 6 0 0 1 8 2c3 0 5 2 7.333 2q2 0 3.067-.8A1 1 0 0 1 20 4v10a1 1 0 0 1-.4.8A6 6 0 0 1 16 16c-3 0-5-2-8-2a6 6 0 0 0-4 1.528"), // lucide:flag
        // Toolbar / clipboard icons (Lucide geometry, same 1.75 stroke):
        KbIcon.CLIPBOARD to arrayOf("p:M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2", "p:M9 2h6a1 1 0 0 1 1 1v2a1 1 0 0 1-1 1H9a1 1 0 0 1-1-1V3a1 1 0 0 1 1-1z"), // lucide:clipboard (rect x8 y2 w8 h4 rx1 as path)
        KbIcon.SETTINGS to arrayOf("p:M21 4h-7", "p:M10 4H3", "p:M21 12h-9", "p:M8 12H3", "p:M21 20h-5", "p:M12 20H3", "p:M14 2v4", "p:M8 10v4", "p:M16 18v4"), // lucide:sliders-horizontal
        KbIcon.THEME to arrayOf("c:12 12 10", "p:M12 18a6 6 0 0 0 0-12v12z"), // lucide:contrast
        KbIcon.MIC to arrayOf("p:M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3Z", "p:M19 10v2a7 7 0 0 1-14 0v-2", "p:M12 19v3"), // lucide:mic
        KbIcon.HASH to arrayOf("p:M4 9h16", "p:M4 15h16", "p:M10 3 8 21", "p:M16 3l-2 18"), // lucide:hash
        KbIcon.TRASH to arrayOf("p:M3 6h18", "p:M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6", "p:M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2", "p:M10 11v6", "p:M14 11v6"), // lucide:trash-2
        KbIcon.CLOSE to arrayOf("p:M18 6 6 18", "p:m6 6 12 12"), // lucide:x
        KbIcon.UNDO to arrayOf("p:M9 14 4 9l5-5", "p:M4 9h10.5a5.5 5.5 0 0 1 0 11H11"), // lucide:undo-2
        KbIcon.PIN to arrayOf("p:M12 17v5", "p:M9 3h6l1 7 3 3H5l3-3z"), // lucide:pin (simplified)
        KbIcon.COPY to arrayOf("p:M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H10a2 2 0 0 1-2-2V10a2 2 0 0 1 2-2z", "p:M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2"), // lucide:copy (rect x8 y8 w14 h14 rx2 as path)
    )

    private val paths: Map<KbIcon, Path> by lazy {
        DATA.mapValues { (_, parts) ->
            val path = Path()
            for (part in parts) {
                if (part.startsWith("c:")) {
                    val n = part.substring(2).split(" ").map { it.toFloat() }
                    path.addCircle(n[0], n[1], n[2], Path.Direction.CW)
                } else {
                    SvgPath.parseInto(path, part.substring(2))
                }
            }
            path
        }
    }

    /**
     * Draw [icon] centred at (cx, cy); [size] is the full 24-unit icon box
     * in px. Outline only — [filled] is accepted for API compatibility but
     * intentionally ignored: active states change colour, never weight.
     */
    fun draw(canvas: Canvas, icon: KbIcon, cx: Float, cy: Float, size: Float,
             color: Int, filled: Boolean = false) {
        stroke.color = color
        canvas.save()
        canvas.translate(cx - size / 2f, cy - size / 2f)
        val s = size / 24f
        canvas.scale(s, s)
        canvas.drawPath(paths.getValue(icon), stroke)
        canvas.restore()
    }

    // ---- filled toolbar icons (user direction 2026-12-20: filled,
    // but NOT bold) ----
    // Solid silhouettes drawn at the same 24-unit box and visual size
    // as the thin Lucide outlines above: shapes stay slim (no thick
    // strokes, no oversized glyphs), detail comes from cut-outs
    // (even-odd subpaths) instead of heavy outlines. Only the
    // toolbar bar uses these; keyboard functional icons (shift,
    // backspace, enter) keep the thin outline style.
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val fillPath = Path().apply { fillType = Path.FillType.EVEN_ODD }
    private val tmpRect = RectF()

    private fun rr(l: Float, t: Float, r: Float, b: Float, rad: Float) {
        tmpRect.set(l, t, r, b)
        fillPath.addRoundRect(tmpRect, rad, rad, Path.Direction.CW)
    }

    private fun circle(cx: Float, cy: Float, r: Float) =
        fillPath.addCircle(cx, cy, r, Path.Direction.CW)

    /**
     * Filled variant of a toolbar icon, centred at (cx, cy), same
     * [size] box as [draw]. Unknown icons fall back to outline.
     */
    fun drawFilled(canvas: Canvas, icon: KbIcon, cx: Float, cy: Float,
                   size: Float, color: Int) {
        fillPath.reset()
        fillPath.fillType = Path.FillType.EVEN_ODD
        when (icon) {
            KbIcon.CLIPBOARD -> {
                rr(5f, 3.5f, 19f, 21.5f, 2.5f)          // board
                rr(9f, 1.8f, 15f, 6.2f, 1.6f)           // clip (merges)
                rr(8.2f, 10f, 15.8f, 11.7f, 0.85f)      // cut-out lines
                rr(8.2f, 13.6f, 15.8f, 15.3f, 0.85f)
                rr(8.2f, 17.2f, 13.4f, 18.9f, 0.85f)
                rr(10.6f, 3.4f, 13.4f, 4.7f, 0.65f)     // clip hole
            }
            KbIcon.SETTINGS -> {
                // sliders: slim bars + solid knobs with centre holes
                rr(3f, 5.1f, 21f, 6.9f, 0.9f)
                rr(3f, 11.1f, 21f, 12.9f, 0.9f)
                rr(3f, 17.1f, 21f, 18.9f, 0.9f)
                circle(15.5f, 6f, 2.9f); circle(15.5f, 6f, 1.15f)
                circle(8.5f, 12f, 2.9f); circle(8.5f, 12f, 1.15f)
                circle(17f, 18f, 2.9f); circle(17f, 18f, 1.15f)
            }
            KbIcon.THEME -> {
                circle(12f, 12f, 9.3f)
                // cut the left half back out (contrast), slim ring left
                fillPath.addArc(RectF(3.9f, 3.9f, 20.1f, 20.1f), 90f, 180f)
                fillPath.close()
            }
            KbIcon.EMOJI -> {
                circle(12f, 12f, 9.3f)
                circle(8.7f, 10f, 1.25f)                // eyes
                circle(15.3f, 10f, 1.25f)
                // smile cut-out: arc band
                fillPath.addArc(RectF(7.2f, 8.6f, 16.8f, 18.2f), 25f, 130f)
                fillPath.arcTo(RectF(8.7f, 9.9f, 15.3f, 16.5f), 155f, -130f, false)
                fillPath.close()
            }
            KbIcon.MIC -> {
                rr(9f, 2.2f, 15f, 13.5f, 3f)            // capsule
                // cradle arc as a slim band
                fillPath.addArc(RectF(4.8f, 5.5f, 19.2f, 19.9f), 0f, 180f)
                fillPath.arcTo(RectF(7f, 7.7f, 17f, 17.7f), 180f, -180f, false)
                fillPath.close()
                rr(11.1f, 18.6f, 12.9f, 21.2f, 0.6f)    // stem
                rr(8.2f, 20.6f, 15.8f, 22.2f, 0.8f)     // base
            }
            KbIcon.UNDO -> {
                // curved arrow: slim arc band + solid arrow head
                fillPath.addArc(RectF(5.5f, 5f, 20.5f, 20f), -95f, 215f)
                fillPath.arcTo(RectF(8.3f, 7.8f, 17.7f, 17.2f), 120f, -215f, false)
                fillPath.close()
                fillPath.moveTo(2.6f, 10.6f)   // arrow head
                fillPath.lineTo(9.6f, 3.4f)
                fillPath.lineTo(10.4f, 11.6f)
                fillPath.close()
            }
            KbIcon.PIN -> {
                // pushpin silhouette: head, collar, needle
                rr(8.6f, 2.4f, 15.4f, 5.2f, 1.2f)
                fillPath.moveTo(9.6f, 5.2f)
                fillPath.lineTo(14.4f, 5.2f)
                fillPath.lineTo(17.6f, 12.4f)
                fillPath.lineTo(6.4f, 12.4f)
                fillPath.close()
                rr(5.6f, 12.4f, 18.4f, 14.8f, 1.1f)
                fillPath.moveTo(11.1f, 14.8f)
                fillPath.lineTo(12.9f, 14.8f)
                fillPath.lineTo(12f, 21.8f)
                fillPath.close()
            }
            else -> { draw(canvas, icon, cx, cy, size, color); return }
        }
        fill.color = color
        canvas.save()
        canvas.translate(cx - size / 2f, cy - size / 2f)
        val s = size / 24f
        canvas.scale(s, s)
        canvas.drawPath(fillPath, fill)
        canvas.restore()
    }

    /**
     * Filled number-pad toolbar icon: solid rounded box with "123"
     * knocked out in [cutout] (the bar background), same slim size
     * as the outline version — filled, not bold.
     */
    fun drawNumberPadFilled(canvas: Canvas, cx: Float, cy: Float,
                            size: Float, color: Int, cutout: Int) {
        // Slightly smaller than the other toolbar icons: the wide box
        // otherwise looks bigger than its neighbours (user request).
        val size = size * 0.84f
        val w = size * 1.32f
        val h = size * 0.94f
        boxRect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        fill.color = color
        canvas.drawRoundRect(boxRect, size * 0.24f, size * 0.24f, fill)
        digitsPaint.color = cutout
        digitsPaint.textSize = size * 0.54f
        digitsPaint.letterSpacing = 0.02f
        val ty = cy - (digitsPaint.descent() + digitsPaint.ascent()) / 2f
        canvas.drawText("123", cx, ty, digitsPaint)
    }

    private val digitsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val boxRect = RectF()

    /**
     * Number-pad toolbar icon: "123" written inside a thin rounded
     * box (the Gboard/Ridmik-style digits icon), same 1.75/24 stroke
     * weight as the Lucide icons, never bold, no label.
     */
    fun drawNumberPad(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        val size = size * 0.84f // match filled icon's smaller optical size
        val w = size * 1.32f
        val h = size * 0.94f
        boxRect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        stroke.color = color
        stroke.strokeWidth = STROKE_UNITS / 24f * size
        val r = size * 0.24f
        canvas.drawRoundRect(boxRect, r, r, stroke)
        stroke.strokeWidth = STROKE_UNITS // restore for scaled draws
        digitsPaint.color = color
        digitsPaint.textSize = size * 0.54f
        digitsPaint.letterSpacing = 0.02f
        val ty = cy - (digitsPaint.descent() + digitsPaint.ascent()) / 2f
        canvas.drawText("123", cx, ty, digitsPaint)
    }
}

/** Tiny SVG path parser: M L H V C S Q T A Z, absolute and relative. */
private object SvgPath {
    private val TOKEN = Regex("""[MmLlHhVvCcSsQqTtAaZz]|[-+]?(?:\d*\.\d+|\d+\.?)(?:[eE][-+]?\d+)?""")

    fun parseInto(path: Path, d: String) {
        val tokens = TOKEN.findAll(d).map { it.value }.toList()
        var i = 0
        var cmd = ' '
        var x = 0f; var y = 0f
        var startX = 0f; var startY = 0f
        var prevCx = 0f; var prevCy = 0f
        var prevCmd = ' '
        fun hasNum() = i < tokens.size && tokens[i][0].let { it.isDigit() || it == '-' || it == '+' || it == '.' }
        fun num(): Float = tokens[i++].toFloat()
        while (i < tokens.size) {
            if (tokens[i][0].isLetter()) { cmd = tokens[i++][0] }
            val rel = cmd.isLowerCase()
            when (cmd.uppercaseChar()) {
                'M' -> {
                    var first = true
                    while (hasNum()) {
                        var nx = num(); var ny = num()
                        if (rel) { nx += x; ny += y }
                        if (first) { path.moveTo(nx, ny); startX = nx; startY = ny; first = false }
                        else path.lineTo(nx, ny)
                        x = nx; y = ny
                    }
                }
                'L' -> while (hasNum()) {
                    var nx = num(); var ny = num()
                    if (rel) { nx += x; ny += y }
                    path.lineTo(nx, ny); x = nx; y = ny
                }
                'H' -> while (hasNum()) {
                    var nx = num(); if (rel) nx += x
                    path.lineTo(nx, y); x = nx
                }
                'V' -> while (hasNum()) {
                    var ny = num(); if (rel) ny += y
                    path.lineTo(x, ny); y = ny
                }
                'C' -> while (hasNum()) {
                    var x1 = num(); var y1 = num(); var x2 = num(); var y2 = num()
                    var nx = num(); var ny = num()
                    if (rel) { x1 += x; y1 += y; x2 += x; y2 += y; nx += x; ny += y }
                    path.cubicTo(x1, y1, x2, y2, nx, ny)
                    prevCx = x2; prevCy = y2; x = nx; y = ny
                }
                'S' -> while (hasNum()) {
                    var x2 = num(); var y2 = num(); var nx = num(); var ny = num()
                    if (rel) { x2 += x; y2 += y; nx += x; ny += y }
                    val x1 = if (prevCmd in "CcSs") 2 * x - prevCx else x
                    val y1 = if (prevCmd in "CcSs") 2 * y - prevCy else y
                    path.cubicTo(x1, y1, x2, y2, nx, ny)
                    prevCx = x2; prevCy = y2; x = nx; y = ny
                }
                'Q' -> while (hasNum()) {
                    var x1 = num(); var y1 = num(); var nx = num(); var ny = num()
                    if (rel) { x1 += x; y1 += y; nx += x; ny += y }
                    path.quadTo(x1, y1, nx, ny)
                    prevCx = x1; prevCy = y1; x = nx; y = ny
                }
                'T' -> while (hasNum()) {
                    var nx = num(); var ny = num()
                    if (rel) { nx += x; ny += y }
                    val x1 = if (prevCmd in "QqTt") 2 * x - prevCx else x
                    val y1 = if (prevCmd in "QqTt") 2 * y - prevCy else y
                    path.quadTo(x1, y1, nx, ny)
                    prevCx = x1; prevCy = y1; x = nx; y = ny
                }
                'A' -> while (hasNum()) {
                    val rx = num(); val ry = num(); val rot = num()
                    val large = num() != 0f; val sweep = num() != 0f
                    var nx = num(); var ny = num()
                    if (rel) { nx += x; ny += y }
                    arcTo(path, x, y, rx, ry, rot, large, sweep, nx, ny)
                    x = nx; y = ny
                }
                'Z' -> { path.close(); x = startX; y = startY }
            }
            prevCmd = cmd
        }
    }

    /** SVG elliptical arc (endpoint form) -> Android arcTo. */
    private fun arcTo(path: Path, x1: Float, y1: Float, rxIn: Float, ryIn: Float,
                      rotDeg: Float, large: Boolean, sweep: Boolean, x2: Float, y2: Float) {
        var rx = abs(rxIn); var ry = abs(ryIn)
        if (rx == 0f || ry == 0f || (x1 == x2 && y1 == y2)) { path.lineTo(x2, y2); return }
        val phi = Math.toRadians(rotDeg.toDouble())
        val cosPhi = cos(phi); val sinPhi = sin(phi)
        val dx = (x1 - x2) / 2.0; val dy = (y1 - y2) / 2.0
        val x1p = cosPhi * dx + sinPhi * dy
        val y1p = -sinPhi * dx + cosPhi * dy
        val lambda = x1p * x1p / (rx * rx) + y1p * y1p / (ry * ry)
        if (lambda > 1) { val f = sqrt(lambda); rx = (rx * f).toFloat(); ry = (ry * f).toFloat() }
        val num = rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p
        val den = rx * rx * y1p * y1p + ry * ry * x1p * x1p
        var co = sqrt(max(0.0, num / den))
        if (large == sweep) co = -co
        val cxp = co * rx * y1p / ry
        val cyp = -co * ry * x1p / rx
        val cx = cosPhi * cxp - sinPhi * cyp + (x1 + x2) / 2.0
        val cy = sinPhi * cxp + cosPhi * cyp + (y1 + y2) / 2.0
        fun angle(ux: Double, uy: Double, vx: Double, vy: Double): Double {
            val dot = (ux * vx + uy * vy) / sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy))
            var a = acos(dot.coerceIn(-1.0, 1.0))
            if (ux * vy - uy * vx < 0) a = -a
            return a
        }
        val ux = (x1p - cxp) / rx; val uy = (y1p - cyp) / ry
        val vx = (-x1p - cxp) / rx; val vy = (-y1p - cyp) / ry
        val startAngle = angle(1.0, 0.0, ux, uy)
        var sweepAngle = angle(ux, uy, vx, vy)
        if (!sweep && sweepAngle > 0) sweepAngle -= 2 * PI
        if (sweep && sweepAngle < 0) sweepAngle += 2 * PI
        // Approximate rotated ellipse with axis-aligned arc when rot != 0:
        // Lucide icons here use rot=0, so this is exact for our data.
        val rect = RectF((cx - rx).toFloat(), (cy - ry).toFloat(),
                         (cx + rx).toFloat(), (cy + ry).toFloat())
        path.arcTo(rect, Math.toDegrees(startAngle).toFloat(),
                   Math.toDegrees(sweepAngle).toFloat(), false)
    }
}
