package me.nanova.ai_quota

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

internal fun renderBatteryBarBitmap(
    progress: Float,
    @ColorInt fillColor: Int,
    @ColorInt trackColor: Int,
    widthDp: Float,
    heightDp: Float,
    density: Float,
    rtl: Boolean,
): Bitmap {
    val width = (widthDp * density).roundToInt().coerceAtLeast(1)
    val height = (heightDp * density).roundToInt().coerceAtLeast(1)
    val bitmap = createBitmap(width, height)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = trackColor }
    val radius = 16f * density
    canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
    val filledWidth = width * progress.coerceIn(0f, 1f)
    if (filledWidth > 0f) {
        canvas.clipPath(Path().apply {
            addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, Path.Direction.CW)
        })
        paint.color = fillColor
        val start = if (rtl) width - filledWidth else 0f
        val fillRadius = radius.coerceAtMost(filledWidth / 2f)
        canvas.drawRoundRect(start, 0f, start + filledWidth, height.toFloat(), fillRadius, radius, paint)
    }
    return bitmap
}

internal fun renderWavyProgressBitmap(
    progress: Float,
    @ColorInt activeColor: Int,
    @ColorInt trackColor: Int,
    widthDp: Float,
    heightDp: Float,
    density: Float,
): Bitmap {
    val widthPx = (widthDp * density).roundToInt().coerceAtLeast(16)
    val heightPx = (heightDp * density).roundToInt().coerceAtLeast(8)
    val bitmap = createBitmap(widthPx, heightPx)
    val canvas = Canvas(bitmap)

    val strokePx = (3.2f * density).coerceIn(2f, heightPx * 0.45f)
    val pad = strokePx / 2f + 1f
    val centerY = heightPx / 2f
    val maxAmplitude = ((heightPx - strokePx) / 2f - 1f).coerceAtLeast(0f)
    val amplitude = (2.4f * density).coerceAtMost(maxAmplitude)
    val wavelength = (18f * density).coerceAtLeast(8f)
    val gap = (4f * density)

    val usableWidth = (widthPx - pad * 2f).coerceAtLeast(1f)
    val clamped = progress.coerceIn(0f, 1f)
    val activeEnd = pad + usableWidth * clamped

    val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = trackColor
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        strokeCap = Paint.Cap.ROUND
    }
    val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = activeColor
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    val trackStart = if (clamped > 0f) (activeEnd + gap).coerceAtMost(widthPx - pad) else pad
    if (clamped < 1f && trackStart < widthPx - pad) {
        canvas.drawLine(trackStart, centerY, widthPx - pad, centerY, trackPaint)
    }

    if (clamped > 0f && activeEnd > pad) {
        val path = Path()
        val span = (activeEnd - pad).coerceAtLeast(1f)
        val steps = (span / (1.5f * density).coerceAtLeast(1f)).roundToInt().coerceAtLeast(2)
        for (i in 0..steps) {
            val x = pad + span * i / steps
            val y = centerY + amplitude * sin((x - pad) * 2.0 * PI / wavelength).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, activePaint)
    }

    return bitmap
}

internal fun renderCircularProgressBitmap(
    context: Context,
    progress: Float,
    @ColorInt activeColor: Int,
    @ColorInt trackColor: Int,
    @ColorInt textColor: Int,
    sizeDp: Float,
    strokeDp: Float,
    density: Float,
    label: String? = null,
    @DrawableRes iconRes: Int? = null,
    @ColorInt iconTint: Int? = null,
): Bitmap {
    val sizePx = (sizeDp * density).roundToInt().coerceAtLeast(16)
    val strokePx = (strokeDp * density).coerceAtLeast(2f)
    val bitmap = createBitmap(sizePx, sizePx)
    val canvas = Canvas(bitmap)

    val inset = strokePx / 2f + 1f
    val rect = RectF(inset, inset, sizePx - inset, sizePx - inset)
    val clamped = progress.coerceIn(0f, 1f)
    val sweep = 360f * clamped
    val gapAngle = if (clamped in 0.02f..0.98f) 14f else 0f

    val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = trackColor
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        strokeCap = Paint.Cap.ROUND
    }
    val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = activeColor
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        strokeCap = Paint.Cap.ROUND
    }

    if (clamped <= 0f) {
        canvas.drawArc(rect, 0f, 360f, false, trackPaint)
    } else if (clamped < 1f) {
        val trackSweep = (360f - sweep - gapAngle * 2f).coerceAtLeast(0f)
        if (trackSweep > 0f) {
            canvas.drawArc(rect, -90f + sweep + gapAngle, trackSweep, false, trackPaint)
        }
    }

    if (clamped > 0f) {
        canvas.drawArc(rect, -90f, sweep.coerceAtLeast(1f), false, activePaint)
    }

    if (iconRes != null) {
        ContextCompat.getDrawable(context, iconRes)?.mutate()?.let { drawable ->
            iconTint?.let { drawable.setTint(it) }
            val iconSize = (sizePx * 0.42f).roundToInt()
            val left = (sizePx - iconSize) / 2
            val top = (sizePx - iconSize) / 2
            drawable.setBounds(left, top, left + iconSize, top + iconSize)
            drawable.draw(canvas)
        }
    } else if (label != null) {
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            textAlign = Paint.Align.CENTER
            textSize = sizePx * 0.25f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val fm = textPaint.fontMetrics
        val baseline = sizePx / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, sizePx / 2f, baseline, textPaint)
    }

    return bitmap
}
