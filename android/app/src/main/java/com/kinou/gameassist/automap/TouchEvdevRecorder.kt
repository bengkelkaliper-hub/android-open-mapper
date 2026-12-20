package com.kinou.gameassist.automap

import android.content.Context
import android.os.Build
import android.view.Surface
import android.view.WindowManager
import com.kinou.gameassist.engine.BinaryInputParser
import com.kinou.gameassist.engine.LinuxInputReader
import com.kinou.gameassist.util.AppLog
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class TouchEvdevRecorder(
    private val context: Context,
    private val scope: CoroutineScope,
    private val screenWidth: Int,
    private val screenHeight: Int,
    private val safeLeft: Int,
    private val safeTop: Int,
    private val safeRight: Int,
    private val safeBottom: Int
) {
    companion object {
        private const val TAG = "AutoMap"
        private const val ABS_X = 0x0000
        private const val ABS_Y = 0x0001
        private const val ABS_MT_SLOT = 0x002f
        private const val ABS_MT_POSITION_X = 0x0035
        private const val ABS_MT_POSITION_Y = 0x0036
        private const val ABS_MT_TRACKING_ID = 0x0039
        private const val BTN_TOUCH = 0x014a
        private const val SYN_REPORT = 0x0000
        private const val SYN_MT_REPORT = 0x0002

        private val FOCUS_PKG_REGEX = Regex("""u0\s+([a-zA-Z0-9_.]+)/""")
        private val IGNORED_PACKAGES = setOf(
            "com.kinou.gameassist",
            "com.android.systemui",
            "com.miui.home",
            "com.google.android.apps.nexuslauncher",
            "com.android.launcher3",
            "com.sec.android.app.launcher"
        )

        fun parseForegroundPackage(dumpsysOutput: String): String? {
            if (dumpsysOutput.isBlank()) return null
            val lines = dumpsysOutput.lineSequence()
                .filter { it.contains("mCurrentFocus") || it.contains("mFocusedApp") }
                .toList()
            for (line in lines) {
                val pkg = FOCUS_PKG_REGEX.find(line)?.groupValues?.get(1) ?: continue
                if (pkg !in IGNORED_PACKAGES && !pkg.contains("launcher", ignoreCase = true)) {
                    return pkg
                }
            }
            return null
        }

        fun detectForegroundPackage(): String? {
            val out = runShizukuCommandBytes(arrayOf("dumpsys", "window"), 2000L)
                ?.toString(Charsets.UTF_8) ?: return null
            return parseForegroundPackage(out)
        }

        fun captureCleanScreenshotFile(context: Context, fileName: String): File? {
            val procBytes = runShizukuCommandBytes(arrayOf("screencap", "-p"), 5000L) ?: return null
            if (procBytes.size <= 512) return null
            val dir = File(context.cacheDir, "automap").apply { mkdirs() }
            val outFile = File(dir, fileName)
            FileOutputStream(outFile).use { it.write(procBytes) }
            return outFile
        }

        private fun runShizukuCommandBytes(cmd: Array<String>, timeoutMs: Long): ByteArray? {
            val proc = LinuxInputReader.spawnShizukuProcess(cmd) ?: return null
            val out = ByteArrayOutputStream()
            val t = Thread({
                try {
                    proc.inputStream.copyTo(out)
                } catch (_: Exception) {}
            }, "AutoMapStaticCmd").apply { isDaemon = true; start() }
            t.join(timeoutMs)
            try { proc.inputStream.close() } catch (_: Exception) {}
            try { proc.outputStream.close() } catch (_: Exception) {}
            try { proc.errorStream.close() } catch (_: Exception) {}
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) proc.destroyForcibly()
                else proc.destroy()
            } catch (_: Exception) {}
            return if (t.isAlive) null else out.toByteArray()
        }
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private val _state = MutableStateFlow(AutoMapRecordingState())
    val state: StateFlow<AutoMapRecordingState> = _state.asStateFlow()

    private val isRecording = AtomicBoolean(false)
    private val strokeIdGen = AtomicInteger(1)
    private val completedStrokes = CopyOnWriteArrayList<TouchStroke>()
    private val layerSwitchEvents = CopyOnWriteArrayList<Pair<Long, RecordingLayer>>()

    @Volatile private var activeLayer: RecordingLayer = RecordingLayer.ON_FOOT
    @Volatile private var onFootScreenshotPath: String? = null
    @Volatile private var drivingScreenshotPath: String? = null
    @Volatile private var readerProcess: Process? = null
    @Volatile private var readerJob: Job? = null
    @Volatile private var timerJob: Job? = null
    @Volatile private var touchSpec: TouchDeviceSpec? = null

    // Single-touch + / - capture mode
    @Volatile private var singleCaptureOnly: Boolean = false
    @Volatile private var isArmed: Boolean = false
    @Volatile private var exclusionRectProvider: (() -> ExclusionRect?)? = null
    @Volatile private var onSingleCaptureDone: ((TouchStroke, Int) -> Unit)? = null

    private class ActiveSlot {
        var trackingId: Int = -1
        var rawX: Int = -1
        var rawY: Int = -1
        var dirty: Boolean = false
        var strokeId: Int = 0
        var strokeLayer: RecordingLayer = RecordingLayer.ON_FOOT
        val samples = mutableListOf<TouchSample>()
    }

    private val slots = Array(10) { ActiveSlot() }
    private var currentSlotIdx = 0
    private val singleTouchFallbackSlot = ActiveSlot()
    private var singleTouchDown = false

    fun start(): Boolean {
        singleCaptureOnly = false
        isArmed = false
        exclusionRectProvider = null
        onSingleCaptureDone = null
        return startInternal()
    }

    fun startSingleCaptureSession(
        exclusionProvider: () -> ExclusionRect?,
        onCaptured: (TouchStroke, Int) -> Unit
    ): Boolean {
        singleCaptureOnly = true
        isArmed = false
        exclusionRectProvider = exclusionProvider
        onSingleCaptureDone = onCaptured
        return startInternal()
    }

    fun armSingleCapture() {
        if (!isRecording.get()) return
        isArmed = true
        _state.value = _state.value.copy(isArmed = true)
    }

    fun disarmSingleCapture() {
        isArmed = false
        _state.value = _state.value.copy(isArmed = false)
    }

    fun removeLastCaptured(layer: RecordingLayer): Boolean {
        val idx = completedStrokes.indexOfLast { it.layer == layer }
        if (idx < 0) return false
        completedStrokes.removeAt(idx)
        val onFootCount = completedStrokes.count { it.layer == RecordingLayer.ON_FOOT }
        val drivingCount = completedStrokes.count { it.layer == RecordingLayer.DRIVING }
        _state.value = _state.value.copy(
            totalStrokes = completedStrokes.size,
            onFootStrokes = onFootCount,
            drivingStrokes = drivingCount,
            lastCapturedHint = "Dihapus 1 tombol (${layer.name})"
        )
        return true
    }

    private fun startInternal(): Boolean {
        if (!isRecording.compareAndSet(false, true)) return false

        completedStrokes.clear()
        layerSwitchEvents.clear()
        activeLayer = RecordingLayer.ON_FOOT
        onFootScreenshotPath = null
        drivingScreenshotPath = null
        resetSlots()

        val startTimeMs = System.currentTimeMillis()
        _state.value = AutoMapRecordingState(isRecording = true, isArmed = isArmed, activeLayer = RecordingLayer.ON_FOOT)

        timerJob = scope.launch(Dispatchers.Default) {
            while (isActive && isRecording.get()) {
                val elapsed = ((System.currentTimeMillis() - startTimeMs) / 1000L).toInt()
                _state.value = _state.value.copy(elapsedSeconds = elapsed)
                delay(1000L)
            }
        }

        readerJob = scope.launch(Dispatchers.IO) {
            try {
                val geteventOut = runOneShotCommand(arrayOf("getevent", "-p"), 2500L)
                val spec = geteventOut?.let { TouchCoordinateTransformer.parseTouchDeviceFromGetevent(it) }
                if (spec == null) {
                    AppLog.w(TAG, "No touchscreen evdev node found")
                    _state.value = _state.value.copy(errorMessage = "Touchscreen node not found via Shizuku")
                    return@launch
                }
                touchSpec = spec
                _state.value = _state.value.copy(touchDeviceName = spec.name)

                val is64Bit = isKernel64Bit()
                // Read-only cat without EVIOCGRAB so normal touch events reach the game
                val proc = LinuxInputReader.spawnShizukuProcess(arrayOf("cat", spec.nodePath))
                if (proc == null) {
                    _state.value = _state.value.copy(errorMessage = "Failed to open ${spec.nodePath} via Shizuku")
                    return@launch
                }
                readerProcess = proc
                readBinaryTouchStream(proc.inputStream, is64Bit, spec)
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                AppLog.w(TAG, "Recorder error: ${e.message}")
            }
        }

        return true
    }

    fun switchLayer(layer: RecordingLayer) {
        if (!isRecording.get() || activeLayer == layer) return
        activeLayer = layer
        layerSwitchEvents.add(System.currentTimeMillis() to layer)
        _state.value = _state.value.copy(activeLayer = layer)
    }

    fun captureScreenshot(layer: RecordingLayer) {
        if (!isRecording.get()) return
        scope.launch(Dispatchers.IO) {
            try {
                val dir = File(context.cacheDir, "automap").apply { mkdirs() }
                val outFile = File(dir, "${layer.name.lowercase()}.png")
                val proc = LinuxInputReader.spawnShizukuProcess(arrayOf("screencap", "-p")) ?: return@launch
                val bytes = readBytesWithTimeout(proc, 5000L) ?: return@launch
                if (bytes.size > 512) {
                    FileOutputStream(outFile).use { it.write(bytes) }
                    if (layer == RecordingLayer.ON_FOOT) {
                        onFootScreenshotPath = outFile.absolutePath
                        _state.value = _state.value.copy(hasOnFootScreenshot = true)
                    } else {
                        drivingScreenshotPath = outFile.absolutePath
                        _state.value = _state.value.copy(hasDrivingScreenshot = true)
                    }
                    AppLog.i(TAG, "Captured ${layer.name} screenshot (${bytes.size} bytes)")
                }
            } catch (e: Exception) {
                AppLog.w(TAG, "screencap failed: ${e.message}")
            }
        }
    }

    fun stop(excludedRects: List<ExclusionRect> = emptyList()): RecordedSession {
        isRecording.set(false)
        timerJob?.cancel()
        readerJob?.cancel()
        destroyProcessQuietly(readerProcess)
        readerProcess = null

        flushAllOpenSlots()

        _state.value = _state.value.copy(isRecording = false)
        return RecordedSession(
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom,
            strokes = completedStrokes.toList(),
            layerSwitchEventsMs = layerSwitchEvents.toList(),
            onFootScreenshotPath = onFootScreenshotPath,
            drivingScreenshotPath = drivingScreenshotPath,
            excludedRects = excludedRects
        )
    }

    private fun readBinaryTouchStream(inStream: InputStream, is64Bit: Boolean, spec: TouchDeviceSpec) {
        val structSize = if (is64Bit) BinaryInputParser.STRUCT_SIZE_64 else BinaryInputParser.STRUCT_SIZE_32
        val buf = ByteArray(structSize)
        val ev = BinaryInputParser.RawInputEvent()

        while (isRecording.get()) {
            var read = 0
            while (read < structSize && isRecording.get()) {
                val c = inStream.read(buf, read, structSize - read)
                if (c < 0) return
                read += c
            }
            if (read < structSize) return

            val ok = if (is64Bit) {
                BinaryInputParser.parseBinaryEvent64(buf, 0, ev)
            } else {
                BinaryInputParser.parseBinaryEvent32(buf, 0, ev)
            }
            if (!ok) continue

            handleTouchEvent(ev.type, ev.code, ev.value.toInt(), spec)
        }
    }

    private fun handleTouchEvent(type: Int, code: Int, value: Int, spec: TouchDeviceSpec) {
        when (type) {
            BinaryInputParser.EV_ABS -> {
                when (code) {
                    ABS_MT_SLOT -> {
                        currentSlotIdx = value.coerceIn(0, slots.lastIndex)
                    }
                    ABS_MT_TRACKING_ID -> {
                        val slot = slots[currentSlotIdx]
                        if (value >= 0) {
                            if (slot.trackingId >= 0) finalizeSlot(slot)
                            slot.trackingId = value
                            slot.strokeId = strokeIdGen.getAndIncrement()
                            slot.strokeLayer = activeLayer
                            slot.samples.clear()
                            slot.dirty = true
                        } else {
                            finalizeSlot(slot)
                            slot.trackingId = -1
                        }
                    }
                    ABS_MT_POSITION_X -> {
                        val slot = slots[currentSlotIdx]
                        slot.rawX = value
                        slot.dirty = true
                    }
                    ABS_MT_POSITION_Y -> {
                        val slot = slots[currentSlotIdx]
                        slot.rawY = value
                        slot.dirty = true
                    }
                    ABS_X -> if (!spec.hasMtPosition) {
                        singleTouchFallbackSlot.rawX = value
                        singleTouchFallbackSlot.dirty = true
                    }
                    ABS_Y -> if (!spec.hasMtPosition) {
                        singleTouchFallbackSlot.rawY = value
                        singleTouchFallbackSlot.dirty = true
                    }
                }
            }
            BinaryInputParser.EV_KEY -> {
                if (code == BTN_TOUCH && !spec.hasMtPosition) {
                    if (value != 0 && !singleTouchDown) {
                        singleTouchDown = true
                        singleTouchFallbackSlot.trackingId = 1
                        singleTouchFallbackSlot.strokeId = strokeIdGen.getAndIncrement()
                        singleTouchFallbackSlot.strokeLayer = activeLayer
                        singleTouchFallbackSlot.samples.clear()
                    } else if (value == 0 && singleTouchDown) {
                        singleTouchDown = false
                        finalizeSlot(singleTouchFallbackSlot)
                        singleTouchFallbackSlot.trackingId = -1
                    }
                }
            }
            BinaryInputParser.EV_SYN -> {
                if (code == SYN_REPORT || code == SYN_MT_REPORT) {
                    val rot = currentDisplayRotation()
                    val now = System.currentTimeMillis()
                    if (spec.hasMtPosition) {
                        for (slot in slots) {
                            if (slot.trackingId >= 0 && slot.dirty && slot.rawX >= 0 && slot.rawY >= 0) {
                                slot.dirty = false
                                val (nx, ny) = TouchCoordinateTransformer.normalizeAndRotate(slot.rawX, slot.rawY, spec, rot)
                                slot.samples.add(TouchSample(nx, ny, now))
                            }
                        }
                    } else if (singleTouchDown && singleTouchFallbackSlot.dirty && singleTouchFallbackSlot.rawX >= 0 && singleTouchFallbackSlot.rawY >= 0) {
                        singleTouchFallbackSlot.dirty = false
                        val (nx, ny) = TouchCoordinateTransformer.normalizeAndRotate(singleTouchFallbackSlot.rawX, singleTouchFallbackSlot.rawY, spec, rot)
                        singleTouchFallbackSlot.samples.add(TouchSample(nx, ny, now))
                    }
                }
            }
        }
    }

    private fun finalizeSlot(slot: ActiveSlot) {
        if (slot.samples.isNotEmpty()) {
            val stroke = TouchStroke(
                id = slot.strokeId,
                layer = slot.strokeLayer,
                samples = slot.samples.toList()
            )
            if (singleCaptureOnly) {
                if (!isArmed) {
                    slot.samples.clear()
                    slot.dirty = false
                    return
                }
                val excl = exclusionRectProvider?.invoke()
                if (excl != null && excl.contains(stroke.startX, stroke.startY)) {
                    // Touch landed on the floating bar itself: keep armed for the real game button
                    slot.samples.clear()
                    slot.dirty = false
                    return
                }
                isArmed = false
                completedStrokes.add(stroke)
                val onFootCount = completedStrokes.count { it.layer == RecordingLayer.ON_FOOT }
                val drivingCount = completedStrokes.count { it.layer == RecordingLayer.DRIVING }
                val layerTotal = if (stroke.layer == RecordingLayer.ON_FOOT) onFootCount else drivingCount
                _state.value = _state.value.copy(
                    isArmed = false,
                    totalStrokes = completedStrokes.size,
                    onFootStrokes = onFootCount,
                    drivingStrokes = drivingCount,
                    lastCapturedHint = "#$layerTotal (${stroke.layer.name})"
                )
                onSingleCaptureDone?.invoke(stroke, layerTotal)
                slot.samples.clear()
                slot.dirty = false
                return
            }

            completedStrokes.add(stroke)
            val onFootCount = completedStrokes.count { it.layer == RecordingLayer.ON_FOOT }
            val drivingCount = completedStrokes.count { it.layer == RecordingLayer.DRIVING }
            _state.value = _state.value.copy(
                totalStrokes = completedStrokes.size,
                onFootStrokes = onFootCount,
                drivingStrokes = drivingCount
            )
        }
        slot.samples.clear()
        slot.dirty = false
    }

    private fun flushAllOpenSlots() {
        for (slot in slots) {
            if (slot.trackingId >= 0) {
                finalizeSlot(slot)
                slot.trackingId = -1
            }
        }
        if (singleTouchDown) {
            finalizeSlot(singleTouchFallbackSlot)
            singleTouchFallbackSlot.trackingId = -1
            singleTouchDown = false
        }
    }

    private fun resetSlots() {
        currentSlotIdx = 0
        for (s in slots) {
            s.trackingId = -1
            s.rawX = -1
            s.rawY = -1
            s.dirty = false
            s.samples.clear()
        }
        singleTouchDown = false
        singleTouchFallbackSlot.trackingId = -1
        singleTouchFallbackSlot.samples.clear()
    }

    private fun currentDisplayRotation(): Int {
        return try {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
            @Suppress("DEPRECATION")
            dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation
                ?: windowManager.defaultDisplay.rotation
        } catch (_: Exception) {
            Surface.ROTATION_0
        }
    }

    private fun isKernel64Bit(): Boolean {
        val arch = System.getProperty("os.arch")?.lowercase() ?: ""
        return arch.contains("64") || Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
    }

    private fun runOneShotCommand(cmd: Array<String>, timeoutMs: Long): String? {
        val proc = LinuxInputReader.spawnShizukuProcess(cmd) ?: return null
        val bytes = readBytesWithTimeout(proc, timeoutMs) ?: return null
        return bytes.toString(Charsets.UTF_8)
    }

    private fun readBytesWithTimeout(proc: Process, timeoutMs: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val t = Thread({
            try {
                proc.inputStream.copyTo(out)
            } catch (_: Exception) {}
        }, "AutoMapCmdRead").apply { isDaemon = true; start() }
        t.join(timeoutMs)
        destroyProcessQuietly(proc)
        return if (t.isAlive) null else out.toByteArray()
    }

    private fun destroyProcessQuietly(proc: Process?) {
        if (proc == null) return
        try { proc.inputStream.close() } catch (_: Exception) {}
        try { proc.outputStream.close() } catch (_: Exception) {}
        try { proc.errorStream.close() } catch (_: Exception) {}
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) proc.destroyForcibly()
            else proc.destroy()
        } catch (_: Exception) {}
    }
}
