package com.kinou.gameassist.automap

import android.graphics.*
import android.util.Base64
import com.kinou.gameassist.data.model.ButtonConfig
import com.kinou.gameassist.engine.SafeAreaCoordResolver
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

object HudScreenshotAnnotator {

    fun annotateToBase64Jpeg(
        screenshotFile: File,
        buttons: List<ButtonConfig>,
        safeLeft: Int,
        safeTop: Int,
        safeRight: Int,
        safeBottom: Int,
        maxWidth: Int = 1280
    ): String? {
        if (!screenshotFile.exists()) return null
        val decoded = BitmapFactory.decodeFile(screenshotFile.absolutePath) ?: return null

        val origW = decoded.width.coerceAtLeast(1)
        val origH = decoded.height.coerceAtLeast(1)
        val scale = if (origW > maxWidth) maxWidth.toFloat() / origW.toFloat() else 1f
        val targetW = (origW * scale).roundToInt().coerceAtLeast(1)
        val targetH = (origH * scale).roundToInt().coerceAtLeast(1)

        val scaledBitmap = if (scale < 0.999f) {
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                if (it != decoded) decoded.recycle()
            }
        } else {
            val copy = decoded.copy(Bitmap.Config.ARGB_8888, true)
            decoded.recycle()
            copy
        }

        val mutable = if (scaledBitmap.isMutable) scaledBitmap else {
            scaledBitmap.copy(Bitmap.Config.ARGB_8888, true).also { scaledBitmap.recycle() }
        }

        val sLeft = (safeLeft * scale).roundToInt()
        val sTop = (safeTop * scale).roundToInt()
        val sRight = (safeRight * scale).roundToInt().coerceIn(sLeft + 1, targetW)
        val sBottom = (safeBottom * scale).roundToInt().coerceIn(sTop + 1, targetH)

        val canvas = Canvas(mutable)
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.YELLOW
            style = Paint.Style.STROKE
            strokeWidth = (4f * scale).coerceAtLeast(2.5f)
        }
        val swipePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.CYAN
            style = Paint.Style.STROKE
            strokeWidth = (3.5f * scale).coerceAtLeast(2f)
        }
        val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE60D131D.toInt()
            style = Paint.Style.FILL
        }
        val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.YELLOW
            style = Paint.Style.STROKE
            strokeWidth = (2f * scale).coerceAtLeast(1.5f)
        }
        val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.YELLOW
            textSize = (22f * scale).coerceIn(14f, 28f)
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }

        buttons.forEachIndexed { idx, btn ->
            val (px, py) = SafeAreaCoordResolver.resolveWithBounds(
                btn.x, btn.y, btn.anchor,
                targetW, targetH, sLeft, sTop, sRight, sBottom
            )
            val r = (btn.radius * targetH).coerceIn(18f, 64f)
            canvas.drawCircle(px, py, r, ringPaint)

            if (btn.swipeEndX != null && btn.swipeEndY != null) {
                val (ex, ey) = SafeAreaCoordResolver.resolveWithBounds(
                    btn.swipeEndX!!, btn.swipeEndY!!, btn.anchor,
                    targetW, targetH, sLeft, sTop, sRight, sBottom
                )
                canvas.drawLine(px, py, ex, ey, swipePaint)
                val angle = atan2((ey - py).toDouble(), (ex - px).toDouble())
                val headLen = 14f
                canvas.drawLine(
                    ex, ey,
                    (ex - headLen * cos(angle - 0.5)).toFloat(),
                    (ey - headLen * sin(angle - 0.5)).toFloat(),
                    swipePaint
                )
                canvas.drawLine(
                    ex, ey,
                    (ex - headLen * cos(angle + 0.5)).toFloat(),
                    (ey - headLen * sin(angle + 0.5)).toFloat(),
                    swipePaint
                )
            }

            // Offset badge pill above the ring (or below if near top edge) so icon stays visible
            val tag = "#${idx + 1}"
            val textW = pillTextPaint.measureText(tag)
            val padX = 10f
            val pillW = textW + padX * 2f
            val pillH = pillTextPaint.textSize + 10f
            val pillCenterY = if (py - r - pillH > 6f) py - r - pillH * 0.6f else py + r + pillH * 0.6f
            val pillCenterX = px.coerceIn(pillW * 0.5f + 4f, targetW - pillW * 0.5f - 4f)
            val rect = RectF(
                pillCenterX - pillW * 0.5f,
                pillCenterY - pillH * 0.5f,
                pillCenterX + pillW * 0.5f,
                pillCenterY + pillH * 0.5f
            )
            canvas.drawRoundRect(rect, 8f, 8f, pillBgPaint)
            canvas.drawRoundRect(rect, 8f, 8f, pillStrokePaint)
            val textY = rect.centerY() - (pillTextPaint.descent() + pillTextPaint.ascent()) * 0.5f
            canvas.drawText(tag, rect.centerX(), textY, pillTextPaint)
        }

        val baos = ByteArrayOutputStream()
        mutable.compress(Bitmap.CompressFormat.JPEG, 82, baos)
        mutable.recycle()
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }
}
