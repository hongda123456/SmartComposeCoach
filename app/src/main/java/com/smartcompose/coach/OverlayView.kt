package com.smartcompose.coach

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

class OverlayView(context: Context) : View(context) {

    private var coachState: CoachState = CoachState()
    private val density = context.resources.displayMetrics.density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(80, 255, 255, 255)
        strokeWidth = 1.2f * density
        style = Paint.Style.STROKE
    }

    private val targetBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2.4f * density
        style = Paint.Style.STROKE
    }

    private val guideLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F59E0B")
        strokeWidth = 2.2f * density
        style = Paint.Style.STROKE
    }

    private val subjectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 2.4f * density
        style = Paint.Style.STROKE
    }

    private val levelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
    }

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1.5f * density
        style = Paint.Style.STROKE
    }

    private val titleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 14f * density
        isFakeBoldText = true
    }

    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E5E7EB")
        textSize = 11.5f * density
    }

    private val pillRect = RectF()
    private val dashEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)

    fun updateState(newState: CoachState) {
        coachState = newState
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Define safe camera viewfinder band (avoid Samsung top status icons & bottom shutter bar)
        val vfTop = h * 0.14f
        val vfBottom = h * 0.78f
        val vfH = vfBottom - vfTop

        // 1. Draw Adaptive Composition Grid
        when (coachState.gridStyle) {
            GridStyle.THIRDS -> {
                canvas.drawLine(w / 3f, vfTop, w / 3f, vfBottom, gridPaint)
                canvas.drawLine(w * 2f / 3f, vfTop, w * 2f / 3f, vfBottom, gridPaint)
                canvas.drawLine(0f, vfTop + vfH / 3f, w, vfTop + vfH / 3f, gridPaint)
                canvas.drawLine(0f, vfTop + vfH * 2f / 3f, w, vfTop + vfH * 2f / 3f, gridPaint)
            }
            GridStyle.SYMMETRY -> {
                canvas.drawLine(w / 2f, vfTop, w / 2f, vfBottom, gridPaint)
                canvas.drawLine(0f, vfTop + vfH / 2f, w, vfTop + vfH / 2f, gridPaint)
            }
            GridStyle.FLATLAY -> {
                val cx = w / 2f
                val cy = vfTop + vfH / 2f
                val r = 28f * density
                canvas.drawCircle(cx, cy, r, gridPaint)
                canvas.drawLine(cx - r * 1.4f, cy, cx + r * 1.4f, cy, gridPaint)
                canvas.drawLine(cx, cy - r * 1.4f, cx, cy + r * 1.4f, gridPaint)
            }
        }

        // 2. Draw Central Spirit Level (Gyroscope Roll)
        val cx = w / 2f
        val cy = vfTop + vfH / 2f
        val barHalf = 42f * density
        val levelOk = abs(coachState.rollDeg) <= 1.8f

        levelPaint.color = Color.argb(120, 255, 255, 255)
        canvas.drawLine(cx - barHalf * 1.45f, cy, cx - barHalf * 1.12f, cy, levelPaint)
        canvas.drawLine(cx + barHalf * 1.12f, cy, cx + barHalf * 1.45f, cy, levelPaint)

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(coachState.rollDeg)
        levelPaint.color = if (levelOk) Color.parseColor("#10B981") else Color.parseColor("#F59E0B")
        canvas.drawLine(-barHalf, 0f, barHalf, 0f, levelPaint)
        canvas.restore()

        // 3. Draw Target Framing Box & Subject Tracking Dot (when AI Vision detects subject)
        if (coachState.hasSubject && coachState.gridStyle == GridStyle.THIRDS) {
            val tx = coachState.targetX * w
            val ty = vfTop + coachState.targetY * vfH
            val boxR = min(w, vfH) * 0.11f
            val isGood = coachState.status == CoachStatus.GOOD

            targetBoxPaint.color = if (isGood) Color.parseColor("#10B981") else Color.parseColor("#F59E0B")
            targetBoxPaint.pathEffect = if (isGood) null else dashEffect
            canvas.drawRect(tx - boxR, ty - boxR, tx + boxR, ty + boxR, targetBoxPaint)

            val sx = coachState.subjectX * w
            val sy = vfTop + coachState.subjectY * vfH
            canvas.drawCircle(sx, sy, 10f * density, subjectPaint)

            if (hypot(tx - sx, ty - sy) > 26f * density) {
                canvas.drawLine(sx, sy, tx, ty, guideLinePaint)
            }
        }

        // 4. Top Floating Single-Priority Coaching Pill
        val topY = 92f * density
        val sidePad = 14f * density
        val sceneTag = "[${coachState.activeScene.displayName} · ${coachState.score}分] "
        val fullMsg = sceneTag + coachState.primaryTip

        val accentColor = when (coachState.status) {
            CoachStatus.GOOD -> Color.parseColor("#10B981")
            CoachStatus.WARN -> Color.parseColor("#F59E0B")
            CoachStatus.BAD -> Color.parseColor("#F43F5E")
        }
        pillBgPaint.color = Color.argb(215, 11, 13, 18)
        pillBorderPaint.color = accentColor

        val textMaxW = w - sidePad * 4f
        val lines = wrapText(fullMsg, titleTextPaint, textMaxW)
        val lineH = 20f * density
        val pillH = lines.size * lineH + 18f * density
        pillRect.set(sidePad, topY, w - sidePad, topY + pillH)
        canvas.drawRoundRect(pillRect, 16f * density, 16f * density, pillBgPaint)
        canvas.drawRoundRect(pillRect, 16f * density, 16f * density, pillBorderPaint)

        var textY = topY + 22f * density
        for (line in lines) {
            canvas.drawText(line, sidePad + 14f * density, textY, titleTextPaint)
            textY += lineH
        }

        // 5. Subtle Vibe/Pose Tip Pill above Samsung Camera Shutter Bar
        if (coachState.vibeTip.isNotBlank()) {
            val vibeLines = wrapText(coachState.vibeTip, subTextPaint, textMaxW)
            val vLineH = 16f * density
            val vPillH = vibeLines.size * vLineH + 14f * density
            val vTop = vfBottom - vPillH - 10f * density
            pillRect.set(sidePad, vTop, w - sidePad, vTop + vPillH)
            pillBgPaint.color = Color.argb(180, 15, 23, 42)
            pillBorderPaint.color = Color.argb(90, 255, 255, 255)
            canvas.drawRoundRect(pillRect, 12f * density, 12f * density, pillBgPaint)
            canvas.drawRoundRect(pillRect, 12f * density, 12f * density, pillBorderPaint)

            var vy = vTop + 17f * density
            for (line in vibeLines) {
                canvas.drawText(line, sidePad + 12f * density, vy, subTextPaint)
                vy += vLineH
            }
        }
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float): List<String> {
        val result = mutableListOf<String>()
        var current = StringBuilder()
        for (ch in text) {
            val test = current.toString() + ch
            if (paint.measureText(test) > maxWidth && current.isNotEmpty()) {
                result.add(current.toString())
                current = StringBuilder(ch.toString())
            } else {
                current.append(ch)
            }
        }
        if (current.isNotEmpty()) result.add(current.toString())
        return result.take(2)
    }
}
