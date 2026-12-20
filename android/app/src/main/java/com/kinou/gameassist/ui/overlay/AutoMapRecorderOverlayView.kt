package com.kinou.gameassist.ui.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.kinou.gameassist.automap.AutoMapRecordingState
import com.kinou.gameassist.automap.ExclusionRect
import com.kinou.gameassist.automap.RecordingLayer
import kotlin.math.abs

@SuppressLint("ViewConstructor")
class AutoMapRecorderOverlayView(
    context: Context,
    private val windowManager: WindowManager,
    private val params: WindowManager.LayoutParams,
    private val onInstantScan: (RecordingLayer) -> Unit,
    private val onStartRecording: () -> Unit,
    private val onSwitchLayer: (RecordingLayer) -> Unit,
    private val onCaptureScreenshot: (RecordingLayer) -> Unit,
    private val onFinish: () -> Unit,
    private val onCancel: () -> Unit
) : View(context) {

    enum class PanelMode { QUICK_ACTION, SCANNING, RECORDING }

    private val density = resources.displayMetrics.density
    val pillWidth = (340 * density).toInt()
    val pillHeightQuick = (92 * density).toInt()
    val pillHeightRec = (68 * density).toInt()

    var mode: PanelMode = PanelMode.QUICK_ACTION
        private set
    private var scanningLabel: String = "⏳ Scanning HUD..."
    private var state = AutoMapRecordingState(isRecording = false)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEE0D131D.toInt()
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00F0FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
    }
    private val recDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF2255.toInt()
        style = Paint.Style.FILL
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11.5f * density
        isFakeBoldText = true
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFB0C4DE.toInt()
        textSize = 10f * density
    }
    private val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val btnStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val btnTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10.5f * density
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    // Quick Action hit rects
    private val scanFootRect = RectF()
    private val scanDriveRect = RectF()
    private val recStartRect = RectF()
    private val quickCancelRect = RectF()

    // Recording hit rects
    private val switchRect = RectF()
    private val camRect = RectF()
    private val doneRect = RectF()
    private val cancelRect = RectF()

    private var downRawX = 0f
    private var downRawY = 0f
    private var startParamX = 0
    private var startParamY = 0
    private var isDragging = false

    fun setPanelMode(newMode: PanelMode, statusText: String? = null) {
        mode = newMode
        if (statusText != null) scanningLabel = statusText
        val targetH = if (newMode == PanelMode.QUICK_ACTION) pillHeightQuick else pillHeightRec
        if (params.height != targetH) {
            params.width = pillWidth
            params.height = targetH
            if (isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(this, params)
                } catch (_: Exception) {}
            }
        }
        postInvalidate()
    }

    fun updateState(newState: AutoMapRecordingState) {
        state = newState
        postInvalidate()
    }

    fun currentNormalizedRect(screenW: Int, screenH: Int): ExclusionRect {
        val sw = screenW.coerceAtLeast(1).toFloat()
        val sh = screenH.coerceAtLeast(1).toFloat()
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val l = (loc[0] / sw).coerceIn(0f, 1f)
        val t = (loc[1] / sh).coerceIn(0f, 1f)
        val r = ((loc[0] + width) / sw).coerceIn(l, 1f)
        val b = ((loc[1] + height) / sh).coerceIn(t, 1f)
        return ExclusionRect(l, t, r, b)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val outer = RectF(1.5f * density, 1.5f * density, w - 1.5f * density, h - 1.5f * density)
        canvas.drawRoundRect(outer, 14f * density, 14f * density, bgPaint)
        canvas.drawRoundRect(outer, 14f * density, 14f * density, borderPaint)

        when (mode) {
            PanelMode.QUICK_ACTION -> drawQuickAction(canvas, w, h)
            PanelMode.SCANNING -> drawScanning(canvas, w, h)
            PanelMode.RECORDING -> drawRecording(canvas, w, h)
        }
    }

    private fun drawQuickAction(canvas: Canvas, w: Float, h: Float) {
        val pad = 8f * density
        titlePaint.color = 0xFF00F0FF.toInt()
        canvas.drawText("⚡ AUTO-MAP HUD (1-TAP)", 12f * density, 18f * density, titlePaint)
        titlePaint.color = Color.WHITE

        val r1Top = 26f * density
        val r1Bot = 54f * density
        val halfW = (w - pad * 3f) * 0.5f
        scanFootRect.set(pad, r1Top, pad + halfW, r1Bot)
        scanDriveRect.set(pad * 2f + halfW, r1Top, w - pad, r1Bot)

        drawPillButton(canvas, scanFootRect, "⚡ Scan On-Foot", 0xFF00FF66.toInt())
        drawPillButton(canvas, scanDriveRect, "⚡ Scan Driving", 0xFFFFAA00.toInt())

        val r2Top = 60f * density
        val r2Bot = h - 7f * density
        recStartRect.set(pad, r2Top, w - 48f * density, r2Bot)
        quickCancelRect.set(w - 42f * density, r2Top, w - pad, r2Bot)

        drawPillButton(canvas, recStartRect, "⏺ Rekam Main (2-5 Menit)", 0xFF00F0FF.toInt())
        drawPillButton(canvas, quickCancelRect, "✖", 0xFFFF3366.toInt())
    }

    private fun drawScanning(canvas: Canvas, w: Float, h: Float) {
        btnTextPaint.color = 0xFF00F0FF.toInt()
        val y = h * 0.5f - (btnTextPaint.descent() + btnTextPaint.ascent()) * 0.5f
        canvas.drawText(scanningLabel, w * 0.5f, y, btnTextPaint)
    }

    private fun drawRecording(canvas: Canvas, w: Float, h: Float) {
        val dotX = 14f * density
        val dotY = 16f * density
        canvas.drawCircle(dotX, dotY, 4.5f * density, recDotPaint)

        val mins = state.elapsedSeconds / 60
        val secs = state.elapsedSeconds % 60
        val timeStr = String.format("%02d:%02d", mins, secs)
        val layerLabel = if (state.activeLayer == RecordingLayer.ON_FOOT) "ON-FOOT" else "DRIVING"
        canvas.drawText("REC $timeStr · $layerLabel", 24f * density, 20f * density, titlePaint)

        val infoStr = "Tap:${state.totalStrokes} (F:${state.onFootStrokes}/D:${state.drivingStrokes})"
        canvas.drawText(infoStr, 178f * density, 20f * density, subPaint)

        val btnTop = 30f * density
        val btnBottom = h - 8f * density
        val pad = 8f * density

        switchRect.set(pad, btnTop, 152f * density, btnBottom)
        camRect.set(158f * density, btnTop, 198f * density, btnBottom)
        doneRect.set(204f * density, btnTop, 290f * density, btnBottom)
        cancelRect.set(296f * density, btnTop, w - pad, btnBottom)

        val switchLabel = if (state.activeLayer == RecordingLayer.ON_FOOT) "-> Mode Mobil" else "-> Jalan Kaki"
        val switchColor = if (state.activeLayer == RecordingLayer.ON_FOOT) 0xFFFFAA00.toInt() else 0xFF00FF66.toInt()
        drawPillButton(canvas, switchRect, switchLabel, switchColor)

        val hasShot = if (state.activeLayer == RecordingLayer.ON_FOOT) state.hasOnFootScreenshot else state.hasDrivingScreenshot
        drawPillButton(canvas, camRect, if (hasShot) "📷✓" else "📷", 0xFF00F0FF.toInt())
        drawPillButton(canvas, doneRect, "✓ Selesai", 0xFF00FF66.toInt())
        drawPillButton(canvas, cancelRect, "✖", 0xFFFF3366.toInt())
    }

    private fun drawPillButton(canvas: Canvas, rect: RectF, label: String, accent: Int) {
        btnPaint.color = 0xFF17202E.toInt()
        canvas.drawRoundRect(rect, 8f * density, 8f * density, btnPaint)
        btnStrokePaint.color = accent
        canvas.drawRoundRect(rect, 8f * density, 8f * density, btnStrokePaint)
        btnTextPaint.color = accent
        val y = rect.centerY() - (btnTextPaint.descent() + btnTextPaint.ascent()) * 0.5f
        canvas.drawText(label, rect.centerX(), y, btnTextPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startParamX = params.x
                startParamY = params.y
                isDragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - downRawX).toInt()
                val dy = (event.rawY - downRawY).toInt()
                if (!isDragging && (abs(dx) > 10 * density || abs(dy) > 10 * density)) {
                    isDragging = true
                }
                if (isDragging && isAttachedToWindow) {
                    params.x = startParamX + dx
                    params.y = startParamY + dy
                    try {
                        windowManager.updateViewLayout(this, params)
                    } catch (_: Exception) {}
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (isDragging) {
                    isDragging = false
                    return true
                }
                val x = event.x
                val y = event.y
                when (mode) {
                    PanelMode.QUICK_ACTION -> when {
                        scanFootRect.contains(x, y) -> onInstantScan(RecordingLayer.ON_FOOT)
                        scanDriveRect.contains(x, y) -> onInstantScan(RecordingLayer.DRIVING)
                        recStartRect.contains(x, y) -> onStartRecording()
                        quickCancelRect.contains(x, y) -> onCancel()
                    }
                    PanelMode.SCANNING -> {}
                    PanelMode.RECORDING -> when {
                        switchRect.contains(x, y) -> {
                            val next = if (state.activeLayer == RecordingLayer.ON_FOOT) RecordingLayer.DRIVING else RecordingLayer.ON_FOOT
                            onSwitchLayer(next)
                        }
                        camRect.contains(x, y) -> onCaptureScreenshot(state.activeLayer)
                        doneRect.contains(x, y) -> onFinish()
                        cancelRect.contains(x, y) -> onCancel()
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
