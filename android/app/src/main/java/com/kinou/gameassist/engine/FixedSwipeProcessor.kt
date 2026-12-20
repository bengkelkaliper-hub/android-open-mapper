package com.kinou.gameassist.engine

import com.kinou.gameassist.injector.ShizukuTouchInjector
import java.util.concurrent.atomic.AtomicInteger

class FixedSwipeProcessor(
    private val injector: ShizukuTouchInjector,
    private val onPointerFinished: (btnId: String, pointerId: Int) -> Unit
) {
    private class SwipeSlot {
        @Volatile var active = false
        var pointerId = 0
        var btnId = ""
        var startX = 0f
        var startY = 0f
        var endX = 0f
        var endY = 0f
        var startNanos = 0L
        var durationNanos = 100_000_000L
        var holdEndNanos = 16_000_000L
    }

    private val slots = Array(8) { SwipeSlot() }
    private val activeCount = AtomicInteger(0)

    fun startSwipe(
        btnId: String,
        pointerId: Int,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
        holdEndMs: Long
    ): Boolean {
        val slot = slots.firstOrNull { !it.active } ?: return false
        val now = System.nanoTime()
        slot.btnId = btnId
        slot.pointerId = pointerId
        slot.startX = startX
        slot.startY = startY
        slot.endX = endX
        slot.endY = endY
        slot.startNanos = now
        slot.durationNanos = durationMs.coerceIn(16L, 2000L) * 1_000_000L
        slot.holdEndNanos = holdEndMs.coerceIn(0L, 500L) * 1_000_000L
        slot.active = true
        activeCount.incrementAndGet()
        injector.touchDown(pointerId, startX, startY)
        return true
    }

    fun process(nowNanos: Long) {
        if (activeCount.get() <= 0) return
        for (slot in slots) {
            if (!slot.active) continue
            val elapsed = nowNanos - slot.startNanos
            val totalNanos = slot.durationNanos + slot.holdEndNanos

            if (elapsed >= totalNanos) {
                injector.touchUp(slot.pointerId, slot.endX, slot.endY)
                val btnId = slot.btnId
                val pid = slot.pointerId
                slot.active = false
                activeCount.decrementAndGet()
                onPointerFinished(btnId, pid)
            } else {
                val rawT = (elapsed.toFloat() / slot.durationNanos.toFloat()).coerceIn(0f, 1f)
                // Cubic Ease-Out: cepat di awal, halus berhenti di titik akhir
                val inv = 1f - rawT
                val eased = 1f - (inv * inv * inv)
                val cx = slot.startX + (slot.endX - slot.startX) * eased
                val cy = slot.startY + (slot.endY - slot.startY) * eased
                injector.touchMove(slot.pointerId, cx, cy)
            }
        }
    }

    fun clearAll() {
        for (slot in slots) {
            if (slot.active) {
                injector.touchUp(slot.pointerId, slot.endX, slot.endY)
                slot.active = false
            }
        }
        activeCount.set(0)
    }
}
