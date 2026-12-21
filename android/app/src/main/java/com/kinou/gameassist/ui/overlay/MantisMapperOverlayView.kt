package com.kinou.gameassist.ui.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.kinou.gameassist.automap.RecordingLayer
import com.kinou.gameassist.data.model.ButtonConfig
import com.kinou.gameassist.data.model.ButtonMode
import com.kinou.gameassist.data.model.ButtonRole
import com.kinou.gameassist.data.model.CameraConfig
import com.kinou.gameassist.data.model.CameraMode
import com.kinou.gameassist.data.model.GameLayer
import com.kinou.gameassist.data.model.GameProfile
import com.kinou.gameassist.data.model.JoystickConfig
import com.kinou.gameassist.data.model.deepCopy
import com.kinou.gameassist.engine.SafeAreaCoordResolver
import java.util.UUID
import kotlin.math.hypot

@SuppressLint("ViewConstructor")
class MantisMapperOverlayView(
    context: Context,
    initialProfile: GameProfile,
    private val safeLeft: Int,
    private val safeTop: Int,
    private val safeRight: Int,
    private val safeBottom: Int,
    private val onRunAiScan: (RecordingLayer, GameProfile) -> Unit,
    private val onSaveAndPlay: (GameProfile) -> Unit,
    private val onClose: () -> Unit
) : View(context) {

    var profile: GameProfile = initialProfile.deepCopy()
        private set

    private val density = resources.displayMetrics.density
    private var activeLayerIndex = 0
    private var isPlacingButton = false
    private var selectedItem: Any? = null // ButtonConfig, "JOYSTICK", "CAMERA", "PWM_LEFT", "PWM_RIGHT", null
    private var draggedItem: Any? = null
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f

    // Top Mantis toolbar rects
    private val btnPlusRect = RectF()
    private val btnMinusRect = RectF()
    private val btnCamModeRect = RectF()
    private val btnSensDecRect = RectF()
    private val btnSensIncRect = RectF()
    private val btnLayerRect = RectF()
    private val btnAiRect = RectF()
    private val btnExclusiveRect = RectF()
    private val btnSaveRect = RectF()
    private val btnCloseRect = RectF()

    // Bottom quick chips for selected button (Mode, Per-button Drag-Aim, Multi-Touch, Layer Switch)
    private val btnModeToggleRect = RectF()
    private val btnFireAimToggleRect = RectF()
    private val btnMultiTouchRect = RectF()
    private val btnSwitchLayerRect = RectF()
    private val btnCamApplyAllRect = RectF()
    private val multiLinkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA00F0FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
    }

    private fun isEffectiveDragAim(btn: ButtonConfig): Boolean {
        val key = btn.gamepadButton.trim().uppercase()
        return btn.dragToAim || (profile.camera.dragFireToAim && (key == "BUTTON_R2" || key == "TRIGGER_R2" || btn.role == ButtonRole.FIRE))
    }

    private val barBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE80A0E16.toInt()
        style = Paint.Style.FILL
    }
    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
    }
    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * density
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val joyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x3300FF66.toInt()
        style = Paint.Style.FILL
    }
    private val joyStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00FF66.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    private val camFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFAA00.toInt()
        style = Paint.Style.FILL
    }
    private val camStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFAA00.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    private val btnFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x7700F0FF.toInt()
        style = Paint.Style.FILL
    }
    private val btnSelectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FF0055.toInt()
        style = Paint.Style.FILL
    }
    private val circleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val selectRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00FF66.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
    }
    private val keyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12f * density
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE0F7FA.toInt()
        textSize = 9.5f * density
        textAlign = Paint.Align.CENTER
    }
    private val bannerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDD00FF66.toInt()
        style = Paint.Style.FILL
    }
    private val bannerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 12.5f * density
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val f = detector.scaleFactor
            when (val item = selectedItem) {
                is ButtonConfig -> {
                    item.radius = (item.radius * f).coerceIn(0.025f, 0.11f)
                    invalidate()
                    return true
                }
                "JOYSTICK" -> {
                    profile.joystick.radius = (profile.joystick.radius * f).coerceIn(0.06f, 0.24f)
                    invalidate()
                    return true
                }
            }
            return false
        }
    })

    private val freeKeyOrder = listOf(
        "BUTTON_R2", "BUTTON_A", "BUTTON_X", "BUTTON_B", "BUTTON_L2",
        "BUTTON_R1", "BUTTON_L1", "BUTTON_Y", "DPAD_UP", "DPAD_RIGHT",
        "DPAD_DOWN", "DPAD_LEFT", "BUTTON_THUMBL", "BUTTON_THUMBR", "BUTTON_SELECT"
    )

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        if (profile.layers.isNotEmpty()) {
            val defIdx = profile.layers.indexOfFirst { it.id == profile.defaultLayerId }.coerceAtLeast(0)
            loadLayer(defIdx)
        }
    }

    fun replaceProfile(newProfile: GameProfile) {
        profile = newProfile.deepCopy()
        selectedItem = null
        isPlacingButton = false
        if (profile.layers.isNotEmpty()) {
            val defIdx = profile.layers.indexOfFirst { it.id == profile.defaultLayerId }.coerceAtLeast(0)
            loadLayer(defIdx)
        }
        invalidate()
    }

    private fun loadLayer(idx: Int) {
        if (idx !in profile.layers.indices) return
        activeLayerIndex = idx
        val l = profile.layers[idx]
        profile.joystick = l.joystick.copy()
        profile.camera = l.camera.copy()
        profile.buttons = l.buttons.map { it.copy() }.toMutableList()
    }

    private fun flushLayer() {
        if (activeLayerIndex !in profile.layers.indices) return
        val l = profile.layers[activeLayerIndex]
        l.joystick = profile.joystick.copy()
        l.camera = profile.camera.copy()
        l.buttons = profile.buttons.map { it.copy() }.toMutableList()
    }

    private fun otherLayerId(): String? {
        if (profile.layers.size <= 1) return null
        return profile.layers[(activeLayerIndex + 1) % profile.layers.size].id
    }

    private fun switchOrCreateDrivingLayer() {
        if (profile.layers.isEmpty()) {
            val onFootButtons = profile.buttons.map { it.copy() }.toMutableList()
            if (onFootButtons.none { it.switchToLayerId == "driving" }) {
                onFootButtons.firstOrNull {
                    it.gamepadButton.trim().uppercase() == "BUTTON_Y"
                }?.let {
                    it.switchToLayerId = "driving"
                    it.switchLayerDelayMs = 120L
                }
            }
            val onFoot = GameLayer(
                id = "on_foot",
                name = "On-Foot",
                joystick = profile.joystick.copy(),
                camera = profile.camera.copy(),
                buttons = onFootButtons
            )
            val driving = GameLayer(
                id = "driving",
                name = "Driving",
                joystick = JoystickConfig(
                    enabled = true,
                    centerX = 0.30f, centerY = -0.22f,
                    radius = 0.13f, deadzone = 0.10f, raaKeepAlive = false,
                    anchor = "BOTTOM_LEFT",
                    pwmSteeringEnabled = true,
                    pwmLeftX = 0.18f, pwmLeftY = -0.20f,
                    pwmRightX = 0.44f, pwmRightY = -0.20f
                ),
                camera = CameraConfig(enabled = false),
                buttons = mutableListOf(
                    ButtonConfig("drv_gas", "Gas", "BUTTON_R2", -0.16f, -0.22f, 0.055f, ButtonMode.HOLD, ButtonRole.NORMAL, anchor = "BOTTOM_RIGHT"),
                    ButtonConfig("drv_brk", "Brake", "BUTTON_L2", -0.34f, -0.22f, 0.050f, ButtonMode.HOLD, ButtonRole.NORMAL, anchor = "BOTTOM_RIGHT"),
                    ButtonConfig("drv_exit", "Exit", "BUTTON_Y", -0.22f, 0.20f, 0.045f, ButtonMode.TAP, ButtonRole.NORMAL, anchor = "TOP_RIGHT", switchToLayerId = "on_foot", switchLayerDelayMs = 120L)
                )
            )
            profile.layers = mutableListOf(onFoot, driving)
            profile.defaultLayerId = "on_foot"
            activeLayerIndex = 0
        }
        flushLayer()
        val next = (activeLayerIndex + 1) % profile.layers.size
        loadLayer(next)
        selectedItem = null
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        invalidate()
    }

    private fun currentRecordingLayer(): RecordingLayer {
        val layerId = profile.layers.getOrNull(activeLayerIndex)?.id
        return if (layerId == "driving") RecordingLayer.DRIVING else RecordingLayer.ON_FOOT
    }

    private fun resolvePos(x: Float, y: Float, anchor: String?, w: Float, h: Float): Pair<Float, Float> {
        val wi = w.toInt().coerceAtLeast(1)
        val hi = h.toInt().coerceAtLeast(1)
        val sL = safeLeft.coerceIn(0, wi - 1)
        val sT = safeTop.coerceIn(0, hi - 1)
        val sR = safeRight.coerceIn(sL + 1, wi)
        val sB = safeBottom.coerceIn(sT + 1, hi)
        return SafeAreaCoordResolver.resolveWithBounds(x, y, anchor, wi, hi, sL, sT, sR, sB)
    }

    private fun encodePos(px: Float, py: Float, anchor: String?, w: Float, h: Float): Pair<Float, Float> {
        val wf = w.coerceAtLeast(1f)
        val hf = h.coerceAtLeast(1f)
        if (anchor.isNullOrBlank()) return (px / wf) to (py / hf)
        val sL = safeLeft.toFloat().coerceIn(0f, wf - 1f)
        val sT = safeTop.toFloat().coerceIn(0f, hf - 1f)
        val sR = safeRight.toFloat().coerceIn(sL + 1f, wf)
        val sB = safeBottom.toFloat().coerceIn(sT + 1f, hf)
        val enc = SafeAreaCoordResolver.encodeWithAnchor(px, py, anchor, sL, sT, sR, sB)
        return enc.x to enc.y
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. Draw Joystick or PWM Steering
        val joy = profile.joystick
        if (joy.enabled) {
            if (joy.pwmSteeringEnabled) {
                val (lx, ly) = resolvePos(joy.pwmLeftX, joy.pwmLeftY, joy.anchor, w, h)
                val (rx, ry) = resolvePos(joy.pwmRightX, joy.pwmRightY, joy.anchor, w, h)
                val r = 0.052f * h
                drawControlCircle(canvas, lx, ly, r, "STEER ◀", "L-Stick", joyFillPaint, joyStrokePaint, selectedItem == "PWM_LEFT")
                drawControlCircle(canvas, rx, ry, r, "STEER ▶", "L-Stick", joyFillPaint, joyStrokePaint, selectedItem == "PWM_RIGHT")
            } else {
                val (jx, jy) = resolvePos(joy.centerX, joy.centerY, joy.anchor, w, h)
                val jr = joy.radius * h
                drawControlCircle(canvas, jx, jy, jr, "L-STICK", "Gerak", joyFillPaint, joyStrokePaint, selectedItem == "JOYSTICK")
            }
        }

        // 2. Draw Right-Stick Camera Circle (clean Mantis style!)
        val cam = profile.camera
        if (cam.enabled) {
            val cx = (cam.rectX1 + cam.rectX2) * 0.5f * w
            val cy = (cam.rectY1 + cam.rectY2) * 0.5f * h
            val cr = (0.075f * h).coerceIn(36f * density, 70f * density)
            val modeTag = when (cam.mode) {
                CameraMode.AIM -> "R-AIM"
                CameraMode.JOYSTICK -> "R-STICK"
                CameraMode.SWIPE -> "R-SWIPE"
            }
            drawControlCircle(canvas, cx, cy, cr, modeTag, "Sens ${String.format("%.1fx", cam.sensitivityX)}", camFillPaint, camStrokePaint, selectedItem == "CAMERA")
        }

        // 3. Draw Buttons (+ multi-touch dashed links)
        val buttonGroups = profile.buttons.groupBy { it.gamepadButton.trim().uppercase() }
        for ((_, group) in buttonGroups) {
            if (group.size > 1) {
                for (i in 0 until group.size - 1) {
                    val (x1, y1) = resolvePos(group[i].x, group[i].y, group[i].anchor, w, h)
                    val (x2, y2) = resolvePos(group[i + 1].x, group[i + 1].y, group[i + 1].anchor, w, h)
                    canvas.drawLine(x1, y1, x2, y2, multiLinkPaint)
                }
            }
        }
        for (b in profile.buttons) {
            val (bx, by) = resolvePos(b.x, b.y, b.anchor, w, h)
            val br = b.radius * h
            val isSel = b === selectedItem
            val canonicalKey = b.gamepadButton.trim().uppercase()
            val group = buttonGroups[canonicalKey].orEmpty()
            val multiIdx = if (group.size > 1) group.indexOfFirst { it === b } + 1 else 0
            val baseKey = b.gamepadButton.replace("BUTTON_", "").replace("TRIGGER_", "")
            val keyShort = if (multiIdx > 0) "$baseKey #$multiIdx" else baseKey
            val baseSub = if (b.switchToLayerId != null) "${b.label} ⇄" else b.label
            val sub = if (isEffectiveDragAim(b)) "🎯 $baseSub" else baseSub
            drawControlCircle(
                canvas, bx, by, br,
                keyShort, sub,
                if (isSel) btnSelectedPaint else btnFillPaint,
                circleStrokePaint,
                isSel
            )
        }

        // 4. Top Mantis Toolbar
        drawToolbar(canvas, w)

        // 5. Place Mode Banner or Selected Button Hint
        if (isPlacingButton) {
            btnModeToggleRect.setEmpty()
            btnFireAimToggleRect.setEmpty()
            btnMultiTouchRect.setEmpty()
            btnSwitchLayerRect.setEmpty()
            btnCamApplyAllRect.setEmpty()
            val bw = 310f * density
            val bh = 30f * density
            val br = RectF((w - bw) * 0.5f, 54f * density, (w + bw) * 0.5f, 54f * density + bh)
            canvas.drawRoundRect(br, 15f * density, 15f * density, bannerPaint)
            val ty = br.centerY() - (bannerTextPaint.descent() + bannerTextPaint.ascent()) * 0.5f
            canvas.drawText("👆 SENTUH LAYAR UNTUK PASANG TOMBOL", br.centerX(), ty, bannerTextPaint)
        } else {
            val selBtn = selectedItem as? ButtonConfig
            if (selBtn != null) {
                btnCamApplyAllRect.setEmpty()
                val bh = 32f * density
                val top = h - bh - 14f * density
                val hasMultiLayer = profile.layers.size > 1
                val w1 = 136f * density
                val w2 = 112f * density
                val w3 = 76f * density
                val w4 = if (hasMultiLayer) 106f * density else 0f
                val gap = 6f * density
                val totalW = w1 + gap + w2 + gap + w3 + (if (hasMultiLayer) gap + w4 else 0f)
                val startX = (w - totalW) * 0.5f
                btnModeToggleRect.set(startX, top, startX + w1, top + bh)
                btnFireAimToggleRect.set(startX + w1 + gap, top, startX + w1 + gap + w2, top + bh)
                btnMultiTouchRect.set(startX + w1 + gap + w2 + gap, top, startX + w1 + gap + w2 + gap + w3, top + bh)
                drawPill(
                    canvas, btnModeToggleRect,
                    "${selBtn.gamepadButton.replace("BUTTON_", "")} · ${selBtn.mode.name}",
                    0xFF00F0FF.toInt()
                )
                val isDrag = isEffectiveDragAim(selBtn)
                drawPill(
                    canvas, btnFireAimToggleRect,
                    if (isDrag) "🎯 Aim: ON" else "🎯 Aim: OFF",
                    if (isDrag) 0xFF00FF66.toInt() else 0xFFFFAA00.toInt(),
                    filled = isDrag
                )
                drawPill(
                    canvas, btnMultiTouchRect,
                    "+ Multi",
                    0xFFBB86FC.toInt()
                )
                if (hasMultiLayer) {
                    val lStart = btnMultiTouchRect.right + gap
                    btnSwitchLayerRect.set(lStart, top, lStart + w4, top + bh)
                    val linked = selBtn.switchToLayerId != null
                    drawPill(
                        canvas, btnSwitchLayerRect,
                        if (linked) "⇄ Layer: ON" else "⇄ Layer: OFF",
                        if (linked) 0xFF00FF66.toInt() else 0xFFBB86FC.toInt(),
                        filled = linked
                    )
                } else {
                    btnSwitchLayerRect.setEmpty()
                }
            } else if (selectedItem == "CAMERA" && profile.layers.size > 1) {
                btnModeToggleRect.setEmpty()
                btnFireAimToggleRect.setEmpty()
                btnMultiTouchRect.setEmpty()
                btnSwitchLayerRect.setEmpty()
                val bw = 260f * density
                val bh = 32f * density
                val top = h - bh - 14f * density
                btnCamApplyAllRect.set((w - bw) * 0.5f, top, (w + bw) * 0.5f, top + bh)
                drawPill(canvas, btnCamApplyAllRect, "📋 Terapkan Kamera ke Semua Layer", 0xFFFFAA00.toInt(), filled = true)
            } else {
                btnModeToggleRect.setEmpty()
                btnFireAimToggleRect.setEmpty()
                btnMultiTouchRect.setEmpty()
                btnSwitchLayerRect.setEmpty()
                btnCamApplyAllRect.setEmpty()
            }
        }
    }

    private fun drawControlCircle(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        title: String,
        sub: String,
        fill: Paint,
        stroke: Paint,
        selected: Boolean
    ) {
        canvas.drawCircle(cx, cy, r, fill)
        canvas.drawCircle(cx, cy, r, stroke)
        if (selected) {
            canvas.drawCircle(cx, cy, r + 4f * density, selectRingPaint)
        }
        canvas.drawText(title, cx, cy - 2f * density, keyTextPaint)
        canvas.drawText(sub.take(14), cx, cy + 12f * density, subTextPaint)
    }

    private fun drawToolbar(canvas: Canvas, w: Float) {
        val barH = 46f * density
        canvas.drawRect(0f, 0f, w, barH, barBgPaint)

        val top = 6f * density
        val bot = barH - 6f * density
        val gap = 5f * density
        var x = 8f * density

        fun place(widthDp: Float, rect: RectF, label: String, accent: Int, activeFill: Boolean = false) {
            val pw = widthDp * density
            rect.set(x, top, x + pw, bot)
            drawPill(canvas, rect, label, accent, activeFill)
            x += pw + gap
        }

        place(42f, btnPlusRect, "+", 0xFF00FF66.toInt(), isPlacingButton)
        place(42f, btnMinusRect, "-", 0xFFFF3366.toInt())

        val modeLabel = if (!profile.camera.enabled) {
            "Cam OFF"
        } else when (profile.camera.mode) {
            CameraMode.AIM -> "Aim"
            CameraMode.JOYSTICK -> "Joy"
            CameraMode.SWIPE -> "Swp"
        }
        place(
            62f,
            btnCamModeRect,
            modeLabel,
            if (profile.camera.enabled) 0xFFFFAA00.toInt() else 0xFF8899AA.toInt()
        )
        place(32f, btnSensDecRect, "◀", 0xFFFFAA00.toInt())
        place(32f, btnSensIncRect, "▶", 0xFFFFAA00.toInt())

        val layerName = profile.layers.getOrNull(activeLayerIndex)?.name ?: "On-Foot"
        place(76f, btnLayerRect, "$layerName ⇄", 0xFFBB86FC.toInt())
        place(52f, btnAiRect, "⚡ AI", 0xFFFFD54F.toInt())

        val isExcl = profile.settings.exclusiveController
        place(
            66f,
            btnExclusiveRect,
            if (isExcl) "🔒 Blok" else "🔓 Bocor",
            if (isExcl) 0xFF00FF66.toInt() else 0xFFFF3366.toInt(),
            activeFill = isExcl
        )

        // Right-aligned Save & Close
        val closeW = 38f * density
        val saveW = 76f * density
        btnCloseRect.set(w - 8f * density - closeW, top, w - 8f * density, bot)
        btnSaveRect.set(btnCloseRect.left - gap - saveW, top, btnCloseRect.left - gap, bot)
        drawPill(canvas, btnSaveRect, "✓ Main!", 0xFF00F0FF.toInt(), true)
        drawPill(canvas, btnCloseRect, "✖", 0xFF8899AA.toInt())
    }

    private fun drawPill(canvas: Canvas, rect: RectF, label: String, accent: Int, filled: Boolean = false) {
        pillBgPaint.color = if (filled) accent else 0xFF17202E.toInt()
        canvas.drawRoundRect(rect, 8f * density, 8f * density, pillBgPaint)
        pillStrokePaint.color = accent
        canvas.drawRoundRect(rect, 8f * density, 8f * density, pillStrokePaint)
        pillTextPaint.color = if (filled) Color.BLACK else accent
        val y = rect.centerY() - (pillTextPaint.descent() + pillTextPaint.ascent()) * 0.5f
        canvas.drawText(label, rect.centerX(), y, pillTextPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (scaleDetector.isInProgress) return true

        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val tx = event.x
        val ty = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                // 1. Toolbar buttons
                if (ty <= 48f * density) {
                    when {
                        btnPlusRect.contains(tx, ty) -> {
                            isPlacingButton = !isPlacingButton
                            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            invalidate()
                        }
                        btnMinusRect.contains(tx, ty) -> {
                            val sel = selectedItem as? ButtonConfig
                            if (sel != null) {
                                profile.buttons.remove(sel)
                                selectedItem = null
                            } else if (profile.buttons.isNotEmpty()) {
                                profile.buttons.removeAt(profile.buttons.lastIndex)
                            }
                            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            invalidate()
                        }
                        btnCamModeRect.contains(tx, ty) -> {
                            val cam = profile.camera
                            if (!cam.enabled) {
                                val donor = profile.layers.firstOrNull { it.camera.enabled }?.camera
                                if (donor != null) {
                                    cam.rectX1 = donor.rectX1; cam.rectY1 = donor.rectY1
                                    cam.rectX2 = donor.rectX2; cam.rectY2 = donor.rectY2
                                    cam.sensitivityX = donor.sensitivityX; cam.sensitivityY = donor.sensitivityY
                                    cam.smoothing = donor.smoothing; cam.deadzone = donor.deadzone
                                }
                                cam.enabled = true
                                cam.mode = CameraMode.AIM
                            } else {
                                when (cam.mode) {
                                    CameraMode.AIM -> cam.mode = CameraMode.JOYSTICK
                                    CameraMode.JOYSTICK -> cam.mode = CameraMode.SWIPE
                                    CameraMode.SWIPE -> cam.enabled = false
                                }
                            }
                            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            invalidate()
                        }
                        btnSensDecRect.contains(tx, ty) -> {
                            profile.camera.sensitivityX = (profile.camera.sensitivityX - 0.15f).coerceIn(0.2f, 4.0f)
                            profile.camera.sensitivityY = (profile.camera.sensitivityY - 0.12f).coerceIn(0.2f, 4.0f)
                            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            invalidate()
                        }
                        btnSensIncRect.contains(tx, ty) -> {
                            profile.camera.sensitivityX = (profile.camera.sensitivityX + 0.15f).coerceIn(0.2f, 4.0f)
                            profile.camera.sensitivityY = (profile.camera.sensitivityY + 0.12f).coerceIn(0.2f, 4.0f)
                            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            invalidate()
                        }
                        btnLayerRect.contains(tx, ty) -> switchOrCreateDrivingLayer()
                        btnAiRect.contains(tx, ty) -> {
                            flushLayer()
                            onRunAiScan(currentRecordingLayer(), profile.deepCopy())
                        }
                        btnExclusiveRect.contains(tx, ty) -> {
                            profile.settings.exclusiveController = !profile.settings.exclusiveController
                            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            invalidate()
                        }
                        btnSaveRect.contains(tx, ty) -> {
                            clampCameraRect(profile.camera)
                            if (profile.layers.isNotEmpty()) {
                                flushLayer()
                                val defIdx = profile.layers.indexOfFirst { it.id == profile.defaultLayerId }.coerceAtLeast(0)
                                val defL = profile.layers[defIdx]
                                clampCameraRect(defL.camera)
                                profile.joystick = defL.joystick.copy()
                                profile.camera = defL.camera.copy()
                                profile.buttons = defL.buttons.map { it.copy() }.toMutableList()
                            }
                            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                            onSaveAndPlay(profile)
                        }
                        btnCloseRect.contains(tx, ty) -> onClose()
                    }
                    return true
                }

                // 2. Place new button at exact touched point
                if (isPlacingButton) {
                    val used = profile.buttons.map { it.gamepadButton }.toSet()
                    val nextKey = freeKeyOrder.firstOrNull { it !in used } ?: "BUTTON_A"
                    val newBtn = ButtonConfig(
                        id = "mantis_${UUID.randomUUID().toString().take(6)}",
                        label = nextKey.replace("BUTTON_", ""),
                        gamepadButton = nextKey,
                        x = (tx / w).coerceIn(0.02f, 0.98f),
                        y = (ty / h).coerceIn(0.05f, 0.96f),
                        radius = 0.048f,
                        mode = if (nextKey == "BUTTON_R2" || nextKey == "BUTTON_L2") ButtonMode.HOLD else ButtonMode.TAP,
                        role = if (nextKey == "BUTTON_R2" && currentRecordingLayer() == RecordingLayer.ON_FOOT) ButtonRole.FIRE else ButtonRole.NORMAL,
                        anchor = null
                    )
                    profile.buttons.add(newBtn)
                    selectedItem = newBtn
                    isPlacingButton = false
                    performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    invalidate()
                    return true
                }

                // 3. Bottom mode toggle chips
                if (btnModeToggleRect.contains(tx, ty)) {
                    val selBtn = selectedItem as? ButtonConfig
                    if (selBtn != null) {
                        selBtn.mode = if (selBtn.mode == ButtonMode.HOLD) ButtonMode.TAP else ButtonMode.HOLD
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        invalidate()
                        return true
                    }
                }
                if (btnFireAimToggleRect.contains(tx, ty)) {
                    val selBtn = selectedItem as? ButtonConfig
                    if (selBtn != null) {
                        val nextOn = !isEffectiveDragAim(selBtn)
                        selBtn.dragToAim = nextOn
                        if (nextOn) {
                            selBtn.mode = ButtonMode.HOLD
                        } else {
                            val key = selBtn.gamepadButton.trim().uppercase()
                            if (key == "BUTTON_R2" || key == "TRIGGER_R2" || selBtn.role == ButtonRole.FIRE) {
                                profile.camera.dragFireToAim = false
                            }
                        }
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        invalidate()
                        return true
                    }
                }
                if (btnSwitchLayerRect.contains(tx, ty)) {
                    val selBtn = selectedItem as? ButtonConfig
                    if (selBtn != null) {
                        selBtn.switchToLayerId = if (selBtn.switchToLayerId == null) otherLayerId() else null
                        selBtn.switchLayerDelayMs = 120L
                        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        invalidate()
                        return true
                    }
                }
                if (btnCamApplyAllRect.contains(tx, ty)) {
                    flushLayer()
                    val camCopy = profile.camera.copy(enabled = true)
                    profile.camera.enabled = true
                    for (layer in profile.layers) {
                        layer.camera = camCopy.copy()
                    }
                    performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    android.widget.Toast.makeText(context, "✓ Kamera Zone diterapkan ke semua layer!", android.widget.Toast.LENGTH_SHORT).show()
                    invalidate()
                    return true
                }

                // 4. Hit-test buttons
                for (b in profile.buttons.reversed()) {
                    val (bx, by) = resolvePos(b.x, b.y, b.anchor, w, h)
                    val br = b.radius * h
                    if (hypot(tx - bx, ty - by) <= br * 1.25f) {
                        selectedItem = b
                        draggedItem = b
                        dragOffsetX = tx - bx
                        dragOffsetY = ty - by
                        invalidate()
                        return true
                    }
                }

                // 5. Hit-test Joystick / PWM Steer
                val joy = profile.joystick
                if (joy.enabled) {
                    if (joy.pwmSteeringEnabled) {
                        val (lx, ly) = resolvePos(joy.pwmLeftX, joy.pwmLeftY, joy.anchor, w, h)
                        val (rx, ry) = resolvePos(joy.pwmRightX, joy.pwmRightY, joy.anchor, w, h)
                        val r = 0.058f * h
                        if (hypot(tx - lx, ty - ly) <= r) {
                            selectedItem = "PWM_LEFT"; draggedItem = "PWM_LEFT"
                            dragOffsetX = tx - lx; dragOffsetY = ty - ly
                            invalidate(); return true
                        }
                        if (hypot(tx - rx, ty - ry) <= r) {
                            selectedItem = "PWM_RIGHT"; draggedItem = "PWM_RIGHT"
                            dragOffsetX = tx - rx; dragOffsetY = ty - ry
                            invalidate(); return true
                        }
                    } else {
                        val (jx, jy) = resolvePos(joy.centerX, joy.centerY, joy.anchor, w, h)
                        if (hypot(tx - jx, ty - jy) <= joy.radius * h) {
                            selectedItem = "JOYSTICK"; draggedItem = "JOYSTICK"
                            dragOffsetX = tx - jx; dragOffsetY = ty - jy
                            invalidate(); return true
                        }
                    }
                }

                // 6. Hit-test Camera Circle
                val cam = profile.camera
                if (cam.enabled) {
                    val cx = (cam.rectX1 + cam.rectX2) * 0.5f * w
                    val cy = (cam.rectY1 + cam.rectY2) * 0.5f * h
                    val cr = (0.075f * h).coerceIn(36f * density, 70f * density)
                    if (hypot(tx - cx, ty - cy) <= cr * 1.2f) {
                        selectedItem = "CAMERA"; draggedItem = "CAMERA"
                        dragOffsetX = tx - cx; dragOffsetY = ty - cy
                        invalidate(); return true
                    }
                }

                selectedItem = null
                draggedItem = null
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                when (val item = draggedItem) {
                    is ButtonConfig -> {
                        val px = (tx - dragOffsetX).coerceIn(w * 0.02f, w * 0.98f)
                        val py = (ty - dragOffsetY).coerceIn(h * 0.05f, h * 0.98f)
                        val (nx, ny) = encodePos(px, py, item.anchor, w, h)
                        item.x = nx; item.y = ny
                        invalidate()
                    }
                    "JOYSTICK" -> {
                        val px = (tx - dragOffsetX).coerceIn(w * 0.04f, w * 0.52f)
                        val py = (ty - dragOffsetY).coerceIn(h * 0.08f, h * 0.96f)
                        val (nx, ny) = encodePos(px, py, profile.joystick.anchor, w, h)
                        profile.joystick.centerX = nx; profile.joystick.centerY = ny
                        invalidate()
                    }
                    "PWM_LEFT" -> {
                        val px = (tx - dragOffsetX).coerceIn(w * 0.03f, w * 0.48f)
                        val py = (ty - dragOffsetY).coerceIn(h * 0.10f, h * 0.96f)
                        val (nx, ny) = encodePos(px, py, profile.joystick.anchor, w, h)
                        profile.joystick.pwmLeftX = nx; profile.joystick.pwmLeftY = ny
                        invalidate()
                    }
                    "PWM_RIGHT" -> {
                        val px = (tx - dragOffsetX).coerceIn(w * 0.03f, w * 0.48f)
                        val py = (ty - dragOffsetY).coerceIn(h * 0.10f, h * 0.96f)
                        val (nx, ny) = encodePos(px, py, profile.joystick.anchor, w, h)
                        profile.joystick.pwmRightX = nx; profile.joystick.pwmRightY = ny
                        invalidate()
                    }
                    "CAMERA" -> {
                        val cam = profile.camera
                        val halfW = ((cam.rectX2 - cam.rectX1) * 0.5f).coerceAtLeast(0.08f)
                        val halfH = ((cam.rectY2 - cam.rectY1) * 0.5f).coerceAtLeast(0.12f)
                        val ncx = ((tx - dragOffsetX) / w).coerceIn(halfW + 0.02f, 0.98f - halfW)
                        val ncy = ((ty - dragOffsetY) / h).coerceIn(halfH + 0.05f, 0.96f - halfH)
                        cam.rectX1 = ncx - halfW; cam.rectX2 = ncx + halfW
                        cam.rectY1 = ncy - halfH; cam.rectY2 = ncy + halfH
                        invalidate()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                draggedItem = null
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val sel = selectedItem as? ButtonConfig ?: return super.onKeyDown(keyCode, event)
        val keyName = keyCodeToGamepadName(keyCode) ?: return super.onKeyDown(keyCode, event)
        sel.gamepadButton = keyName
        sel.label = keyName.replace("BUTTON_", "")
        if (keyName == "BUTTON_Y" && profile.layers.size > 1 && profile.buttons.none { it.switchToLayerId != null }) {
            sel.switchToLayerId = otherLayerId()
            sel.switchLayerDelayMs = 120L
        }
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        invalidate()
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val sel = selectedItem as? ButtonConfig ?: return super.onGenericMotionEvent(event)
        if ((event.source and InputDevice.SOURCE_JOYSTICK) != 0 || (event.source and InputDevice.SOURCE_GAMEPAD) != 0) {
            val lt = maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE))
            val rt = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
            val hx = event.getAxisValue(MotionEvent.AXIS_HAT_X)
            val hy = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
            val keyName = when {
                rt > 0.5f -> "BUTTON_R2"
                lt > 0.5f -> "BUTTON_L2"
                hy <= -0.5f -> "DPAD_UP"
                hy >= 0.5f -> "DPAD_DOWN"
                hx <= -0.5f -> "DPAD_LEFT"
                hx >= 0.5f -> "DPAD_RIGHT"
                else -> null
            }
            if (keyName != null) {
                sel.gamepadButton = keyName
                sel.label = keyName.replace("BUTTON_", "")
                performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                invalidate()
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    private fun keyCodeToGamepadName(keyCode: Int): String? = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A -> "BUTTON_A"
        KeyEvent.KEYCODE_BUTTON_B -> "BUTTON_B"
        KeyEvent.KEYCODE_BUTTON_X -> "BUTTON_X"
        KeyEvent.KEYCODE_BUTTON_Y -> "BUTTON_Y"
        KeyEvent.KEYCODE_BUTTON_L1 -> "BUTTON_L1"
        KeyEvent.KEYCODE_BUTTON_R1 -> "BUTTON_R1"
        KeyEvent.KEYCODE_BUTTON_L2 -> "BUTTON_L2"
        KeyEvent.KEYCODE_BUTTON_R2 -> "BUTTON_R2"
        KeyEvent.KEYCODE_BUTTON_THUMBL -> "BUTTON_THUMBL"
        KeyEvent.KEYCODE_BUTTON_THUMBR -> "BUTTON_THUMBR"
        KeyEvent.KEYCODE_BUTTON_START -> "BUTTON_START"
        KeyEvent.KEYCODE_BUTTON_SELECT -> "BUTTON_SELECT"
        KeyEvent.KEYCODE_DPAD_UP -> "DPAD_UP"
        KeyEvent.KEYCODE_DPAD_DOWN -> "DPAD_DOWN"
        KeyEvent.KEYCODE_DPAD_LEFT -> "DPAD_LEFT"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "DPAD_RIGHT"
        else -> null
    }

    private fun clampCameraRect(cam: CameraConfig) {
        cam.rectX1 = cam.rectX1.coerceIn(0.02f, 0.90f)
        cam.rectY1 = cam.rectY1.coerceIn(0.02f, 0.90f)
        cam.rectX2 = cam.rectX2.coerceIn((cam.rectX1 + 0.08f).coerceAtMost(0.98f), 0.98f)
        cam.rectY2 = cam.rectY2.coerceIn((cam.rectY1 + 0.08f).coerceAtMost(0.98f), 0.98f)
    }
}
