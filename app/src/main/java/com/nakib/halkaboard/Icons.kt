package com.nakib.halkaboard

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * Production-style vector icons (Material icon language) drawn directly on
 * Canvas — no emoji font, no image assets. Each icon is defined once in a
 * 24x24 unit box (-12..12) and scaled at draw time, so the hot draw path
 * allocates nothing.
 */
enum class KbIcon {
    EMOJI, SHIFT, BACKSPACE, ENTER, SEARCH, SEND, DONE, NEXT, PREV, GLOBE,
    RECENT, PERSON, PAW, FOOD, FLIGHT, SPORTS, OBJECTS, SYMBOLS, FLAG
}

object Icons {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arcRect = RectF()

    private fun path(block: Path.() -> Unit): Path = Path().apply(block)

    // ---- precomputed unit paths (24x24 box) ----
    private val shiftPath = path {
        moveTo(0f, -10f); lineTo(8f, -1.5f); lineTo(4.2f, -1.5f); lineTo(4.2f, 9f)
        lineTo(-4.2f, 9f); lineTo(-4.2f, -1.5f); lineTo(-8f, -1.5f); close()
    }
    private val backspacePath = path {
        moveTo(-3.5f, -7.5f); lineTo(10f, -7.5f); lineTo(10f, 7.5f); lineTo(-3.5f, 7.5f)
        lineTo(-11f, 0f); close()
    }
    private val enterPath = path {
        moveTo(9f, -8f); lineTo(9f, 2.5f); lineTo(-6.5f, 2.5f)
    }
    private val enterHead = path {
        moveTo(-2.5f, -1.5f); lineTo(-6.5f, 2.5f); lineTo(-2.5f, 6.5f)
    }
    private val sendPath = path {
        moveTo(-10.5f, 0.5f); lineTo(10.5f, -9.5f); lineTo(3.5f, 10.5f); lineTo(-0.5f, 3.5f); close()
    }
    private val donePath = path {
        moveTo(-8.5f, 0.5f); lineTo(-2.5f, 6.5f); lineTo(9f, -6.5f)
    }
    private val nextPath = path {
        moveTo(-9f, 0f); lineTo(7f, 0f)
        moveTo(2.5f, -5.5f); lineTo(8.5f, 0f); lineTo(2.5f, 5.5f)
    }
    private val prevPath = path {
        moveTo(9f, 0f); lineTo(-7f, 0f)
        moveTo(-2.5f, -5.5f); lineTo(-8.5f, 0f); lineTo(-2.5f, 5.5f)
    }
    private val heartPath = path {
        moveTo(0f, 8.5f)
        cubicTo(-11f, 1f, -9.5f, -8f, -4.8f, -8f)
        cubicTo(-1.8f, -8f, 0f, -5.8f, 0f, -4.2f)
        cubicTo(0f, -5.8f, 1.8f, -8f, 4.8f, -8f)
        cubicTo(9.5f, -8f, 11f, 1f, 0f, 8.5f)
        close()
    }
    private val flagPath = path {
        moveTo(-7f, -10f); lineTo(-7f, 10f)
        moveTo(-7f, -9.5f)
        cubicTo(-2f, -11.5f, 2f, -7.5f, 8.5f, -9.5f)
        lineTo(8.5f, 0.5f)
        cubicTo(2f, 2.5f, -2f, -1.5f, -7f, 0.5f)
    }
    private val bulbPath = path {
        // bulb outline as arc + neck, drawn with lines/arcs in draw()
        moveTo(-3.5f, 4.5f); lineTo(3.5f, 4.5f)
        moveTo(-3f, 7.5f); lineTo(3f, 7.5f)
        moveTo(-2f, 10.5f); lineTo(2f, 10.5f)
    }
    private val personShoulders = path {
        moveTo(-8.5f, 9.5f)
        cubicTo(-8.5f, 3.5f, -4.5f, 1.5f, 0f, 1.5f)
        cubicTo(4.5f, 1.5f, 8.5f, 3.5f, 8.5f, 9.5f)
    }
    private val flightPath = path {
        // simplified paper-plane / flight silhouette
        moveTo(0f, -10.5f)
        cubicTo(1.8f, -10.5f, 2.6f, -8.8f, 2.6f, -6.5f)
        lineTo(2.6f, -2f); lineTo(10f, 2.5f); lineTo(10f, 5.5f); lineTo(2.6f, 3.2f)
        lineTo(2.6f, 7f); lineTo(5f, 9f); lineTo(5f, 11f); lineTo(0f, 9.8f)
        lineTo(-5f, 11f); lineTo(-5f, 9f); lineTo(-2.6f, 7f); lineTo(-2.6f, 3.2f)
        lineTo(-10f, 5.5f); lineTo(-10f, 2.5f); lineTo(-2.6f, -2f); lineTo(-2.6f, -6.5f)
        cubicTo(-2.6f, -8.8f, -1.8f, -10.5f, 0f, -10.5f)
        close()
    }
    private val forkPath = path {
        moveTo(-7.5f, -10f); lineTo(-7.5f, -4f)
        moveTo(-4.5f, -10f); lineTo(-4.5f, -4f)
        moveTo(-7.5f, -4f); cubicTo(-7.5f, -1f, -4.5f, -1f, -4.5f, -4f)
        moveTo(-6f, -1.2f); lineTo(-6f, 10f)
    }
    private val ballPentagon: Path
    private val ballSpokes: Path
    init {
        val pent = Path(); val spokes = Path()
        for (i in 0 until 5) {
            val a = Math.toRadians(-90.0 + i * 72.0)
            val x = (3.6 * Math.cos(a)).toFloat()
            val y = (3.6 * Math.sin(a)).toFloat()
            if (i == 0) pent.moveTo(x, y) else pent.lineTo(x, y)
            spokes.moveTo(x, y); spokes.lineTo(x * 2.45f, y * 2.45f)
        }
        pent.close()
        ballPentagon = pent; ballSpokes = spokes
    }
    private val knifePath = path {
        moveTo(6.5f, -10f)
        cubicTo(9.5f, -6f, 9.5f, -1f, 6.5f, 1.5f)
        lineTo(6.5f, 10f)
    }

    /**
     * Draw [icon] centred at (cx, cy); [size] is the full icon box in px.
     * [filled] renders solid (active shift / send / paw).
     */
    fun draw(canvas: Canvas, icon: KbIcon, cx: Float, cy: Float, size: Float,
             color: Int, filled: Boolean = false) {
        val s = size / 24f
        stroke.color = color
        stroke.strokeWidth = 1.45f * s // normal Material weight, not bold
        fill.color = color
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(s, s)
        when (icon) {
            KbIcon.EMOJI -> {
                canvas.drawCircle(0f, 0f, 9.2f, stroke)
                canvas.drawCircle(-3.4f, -2.6f, 1.05f, fill)
                canvas.drawCircle(3.4f, -2.6f, 1.05f, fill)
                arcRect.set(-5.2f, -3.4f, 5.2f, 6.4f)
                canvas.drawArc(arcRect, 25f, 130f, false, stroke)
            }
            KbIcon.SHIFT -> canvas.drawPath(shiftPath, if (filled) fill else stroke)
            KbIcon.BACKSPACE -> {
                canvas.drawPath(backspacePath, stroke)
                canvas.drawLine(0.5f, -3.2f, 6.5f, 3.2f, stroke)
                canvas.drawLine(6.5f, -3.2f, 0.5f, 3.2f, stroke)
            }
            KbIcon.ENTER -> {
                canvas.drawPath(enterPath, stroke)
                canvas.drawPath(enterHead, stroke)
            }
            KbIcon.SEARCH -> {
                canvas.drawCircle(-3f, -3f, 6.2f, stroke)
                canvas.drawLine(1.8f, 1.8f, 8.5f, 8.5f, stroke)
            }
            KbIcon.SEND -> canvas.drawPath(sendPath, fill)
            KbIcon.DONE -> canvas.drawPath(donePath, stroke)
            KbIcon.NEXT -> canvas.drawPath(nextPath, stroke)
            KbIcon.PREV -> canvas.drawPath(prevPath, stroke)
            KbIcon.GLOBE -> {
                canvas.drawCircle(0f, 0f, 9.2f, stroke)
                arcRect.set(-4.2f, -9.2f, 4.2f, 9.2f)
                canvas.drawOval(arcRect, stroke)
                canvas.drawLine(-9.2f, 0f, 9.2f, 0f, stroke)
            }
            KbIcon.RECENT -> {
                canvas.drawCircle(0f, 0f, 9.2f, stroke)
                canvas.drawLine(0f, -5.5f, 0f, 0f, stroke)
                canvas.drawLine(0f, 0f, 4.2f, 2.4f, stroke)
            }
            KbIcon.PERSON -> {
                canvas.drawCircle(0f, -4.6f, 4.1f, stroke)
                canvas.drawPath(personShoulders, stroke)
            }
            KbIcon.PAW -> {
                arcRect.set(-5.6f, 0.5f, 5.6f, 9.8f)
                canvas.drawOval(arcRect, fill)
                canvas.drawCircle(-7.6f, -1.6f, 2.5f, fill)
                canvas.drawCircle(-2.8f, -5.4f, 2.7f, fill)
                canvas.drawCircle(2.8f, -5.4f, 2.7f, fill)
                canvas.drawCircle(7.6f, -1.6f, 2.5f, fill)
            }
            KbIcon.FOOD -> {
                canvas.drawPath(forkPath, stroke)
                canvas.drawPath(knifePath, stroke)
            }
            KbIcon.FLIGHT -> canvas.drawPath(flightPath, fill)
            KbIcon.SPORTS -> {
                canvas.drawCircle(0f, 0f, 9.2f, stroke)
                canvas.drawPath(ballPentagon, stroke)
                canvas.drawPath(ballSpokes, stroke)
            }
            KbIcon.OBJECTS -> {
                arcRect.set(-6.4f, -10.5f, 6.4f, 2.8f)
                canvas.drawArc(arcRect, 130f, 280f, false, stroke)
                canvas.drawLine(-3.5f, 1.8f, -3.5f, 4.5f, stroke)
                canvas.drawLine(3.5f, 1.8f, 3.5f, 4.5f, stroke)
                canvas.drawPath(bulbPath, stroke)
            }
            KbIcon.SYMBOLS -> canvas.drawPath(heartPath, stroke)
            KbIcon.FLAG -> canvas.drawPath(flagPath, stroke)
        }
        canvas.restore()
    }
}
