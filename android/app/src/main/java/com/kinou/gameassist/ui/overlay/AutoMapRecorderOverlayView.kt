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
    private val onArmSingleCapture: () -> Unit,
    private val onDisarmSingleCapture: () -> Unit,
    private val onRemoveLastCapture: () -> Unit,
    private val onSwitchLayer: (RecordingLayer) -> Unit,
    private val onInstantScan: (RecordingLayer) -> Unit,
    private val onFinish: () -> Unit,
    private val onCancel: () -> Unit
) : View(context) {

    enum class PanelMode { CAPTURE_BAR, ARMED, SCANNING }

    private val density = resources.displayMetrics.density
    val pillWidth = (348 * density).toInt()
    val pillHeightBar = (72 * density).toInt()
    val pillHeightArmed = (54 * density).toInt()

    var mode: PanelMode = PanelMode.CAPTURE_BAR
        private set
    private var scanningLabel: String = "⏳ Scanning HUD..."
    private var state = AutoMapRecordingState(isRecording = true)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEE0D131D.toInt()
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00F0FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11f * density
        isFakeBoldText = true
    }
    private val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val btnStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.3f * density
    }
    private val btnTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * density
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    // Capture bar hit rects
    private val layerToggleRect = RectF()
    private val plusRect = RectF()
    private val minusRect = RectF()
    private val aiRect = RectF()
    private val doneRect = RectF()
    private val closeRect = RectF()

    // Armed mode cancel rect
    private val disarmRect = RectF()

    private var downRawX = 0f
    private var downRawY = 0f
    private var startParamX = 0
    private var startParamY = 0
    private var isDragging = false

    fun setPanelMode(newMode: PanelMode, statusText: String? = null) {
        mode = newMode
        if (statusText != null) scanningLabel = statusText
        val targetH = if (newMode == PanelMode.CAPTURE_BAR) pillHeightBar else pillHeightArmed
        if (params.height != targetH || params.width != pillWidth) {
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
        if (mode != PanelMode.SCANNING) {
            val targetMode = if (newState.isArmed) PanelMode.ARMED else PanelMode.CAPTURE_BAR
            if (targetMode != mode) {
                setPanelMode(targetMode)
                return
            }
        }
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
        borderPaint.color = when (mode) {
            PanelMode.ARMED -> 0xFF00FF66.toInt()
            PanelMode.SCANNING -> 0xFFFFAA00.toInt()
            PanelMode.CAPTURE_BAR -> 0xFF00F0FF.toInt()
        }
        canvas.drawRoundRect(outer, 14f * density, 14f * density, bgPaint)
        canvas.drawRoundRect(outer, 14f * density, 14f * density, borderPaint)

        when (mode) {
            PanelMode.CAPTURE_BAR -> drawCaptureBar(canvas, w, h)
            PanelMode.ARMED -> drawArmedBar(canvas, w, h)
            PanelMode.SCANNING -> drawScanning(canvas, w, h)
        }
    }

    private fun drawCaptureBar(canvas: Canvas, w: Float, h: Float) {
        val pad = 8f * density
        val layerTag = if (state.activeLayer == RecordingLayer.ON_FOOT) "ON-FOOT" else "DRIVING"
        titlePaint.color = 0xFF00F0FF.toInt()
        canvas.drawText(
            "🎯 $layerTag · Foot:${state.onFootStrokes} | Drv:${state.drivingStrokes}",
            12f * density,
            19f * density,
            titlePaint
        )

        layerToggleRect.set(w - 102f * density, 5f * density, w - pad, 24f * density)
        val toggleLabel = if (state.activeLayer == RecordingLayer.ON_FOOT) "-> Mobil" else "-> Jalan"
        val toggleColor = if (state.activeLayer == RecordingLayer.ON_FOOT) 0xFFFFAA00.toInt() else 0xFF00FF66.toInt()
        drawPillButton(canvas, layerToggleRect, toggleLabel, toggleColor, 9.5f * density)

        // Bottom row: [ + ] [ - ] [ ⚡ AI ] [ ✓ Selesai ] [ ✖ ]
        val rowTop = 29f * density
        val rowBot = h - 7f * density
        plusRect.set(pad, rowTop, 74f * density, rowBot)
        minusRect.set(80f * density, rowTop, 142f * density, rowBot)
        aiRect.set(148f * density, rowTop, 206f * density, rowBot)
        doneRect.set(212f * density, rowTop, 300f * density, rowBot)
        closeRect.set(306f * density, rowTop, w - pad, rowBot)

        drawPillButton(canvas, plusRect, "+ Rekam", 0xFF00FF66.toInt(), 11f * density)
        drawPillButton(canvas, minusRect, "- Hapus", 0xFFFF3366.toInt(), 10.5f * density)
        drawPillButton(canvas, aiRect, "⚡ AI", 0xFFFFAA00.toInt(), 10.5f * density)
        drawPillButton(canvas, doneRect, "✓ Selesai", 0xFF00F0FF.toInt(), 10.5f * density)
        drawPillButton(canvas, closeRect, "✖", 0xFF8899AA.toInt(), 11f * density)
    }

    private fun drawArmedBar(canvas: Canvas, w: Float, h: Float) {
        val pad = 8f * density
        btnTextPaint.color = 0xFF00FF66.toInt()
        btnTextPaint.textSize = 11.5f * density
        btnTextPaint.textAlign = Paint.Align.LEFT
        val textY = h * 0.5f - (btnTextPaint.descent() + btnTextPaint.ascent()) * 0.5f
        canvas.drawText("👆 SENTUH 1 TOMBOL DI LAYAR GAME...", 12f * density, textY, btnTextPaint)
        btnTextPaint.textAlign = Paint.Align.CENTER

        disarmRect.set(w - 72f * density, 9f * density, w - pad, h - 9f * density)
        drawPillButton(canvas, disarmRect, "Batal", 0xFFFF3366.toInt(), 10.5f * density)
    }

    private fun drawScanning(canvas: Canvas, w: Float, h: Float) {
        btnTextPaint.color = 0xFFFFAA00.toInt()
        btnTextPaint.textSize = 11.5f * density
        val y = h * 0.5f - (btnTextPaint.descent() + btnTextPaint.ascent()) * 0.5f
        canvas.drawText(scanningLabel, w * 0.5f, y, btnTextPaint)
    }

    private fun drawPillButton(canvas: Canvas, rect: RectF, label: String, accent: Int, textSizePx: Float) {
        btnPaint.color = 0xFF17202E.toInt()
        canvas.drawRoundRect(rect, 8f * density, 8f * density, btnPaint)
        btnStrokePaint.color = accent
        canvas.drawRoundRect(rect, 8f * density, 8f * density, btnStrokePaint)
        btnTextPaint.color = accent
        btnTextPaint.textSize = textSizePx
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
                    PanelMode.CAPTURE_BAR -> when {
                        plusRect.contains(x, y) -> onArmSingleCapture()
                        minusRect.contains(x, y) -> onRemoveLastCapture()
                        layerToggleRect.contains(x, y) -> {
                            val next = if (state.activeLayer == RecordingLayer.ON_FOOT) RecordingLayer.DRIVING else RecordingLayer.ON_FOOT
                            onSwitchLayer(next)
                        }
                        aiRect.contains(x, y) -> onInstantScan(state.activeLayer)
                        doneRect.contains(x, y) -> onFinish()
                        closeRect.contains(x, y) -> onCancel()
                    }
                    PanelMode.ARMED -> {
                        if (disarmRect.contains(x, y)) onDisarmSingleCapture()
                    }
                    PanelMode.SCANNING -> {}
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
