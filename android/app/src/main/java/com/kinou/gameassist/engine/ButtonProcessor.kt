package com.kinou.gameassist.engine

import com.kinou.gameassist.data.model.ButtonConfig
import com.kinou.gameassist.data.model.ButtonMode
import com.kinou.gameassist.data.model.ButtonRole
import com.kinou.gameassist.data.model.GameSettings
import com.kinou.gameassist.injector.ShizukuTouchInjector
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

class ButtonProcessor(
    private val injector: ShizukuTouchInjector,
    private val scope: CoroutineScope,
    var hapticManager: HapticManager? = null
) {
    companion object {
        const val POINTER_BUTTON_START = 3
        const val MAX_POINTERS = 10

        private val FIRE_KEYWORDS = arrayOf("fire", "tir", "shoot", "shot", "dispar", "tiro", "schuss", "fuego", "attak", "attack")
        private val RELOAD_KEYWORDS = arrayOf("reload", "recharg", "recarg", "recarreg", "nachlad", "ricarica", "charger")
        private val ADS_KEYWORDS = arrayOf("ads", "visee", "visée", "aim", "scope", "mira", "apuntar")

        fun isFireButtonStatic(btn: ButtonConfig): Boolean {
            val role = (btn.role as ButtonRole?) ?: ButtonRole.NORMAL
            if (role == ButtonRole.FIRE) return true
            if (role != ButtonRole.NORMAL) return false
            val matchId = FIRE_KEYWORDS.any { btn.id.contains(it, ignoreCase = true) }
            val matchLabel = FIRE_KEYWORDS.any { btn.label.contains(it, ignoreCase = true) }
            val matchGamepad = btn.gamepadButton.equals("BUTTON_R2", ignoreCase = true) ||
                               btn.gamepadButton.equals("TRIGGER_R2", ignoreCase = true) ||
                               btn.gamepadButton.equals("AXIS_GAS", ignoreCase = true) ||
                               btn.gamepadButton.equals("AXIS_RTRIGGER", ignoreCase = true)
            return matchId || matchLabel || matchGamepad
        }

        fun isReloadButtonStatic(btn: ButtonConfig): Boolean {
            val role = (btn.role as ButtonRole?) ?: ButtonRole.NORMAL
            if (role == ButtonRole.RELOAD) return true
            if (role != ButtonRole.NORMAL) return false
            val matchId = RELOAD_KEYWORDS.any { btn.id.contains(it, ignoreCase = true) }
            val matchLabel = RELOAD_KEYWORDS.any { btn.label.contains(it, ignoreCase = true) }
            val matchGamepad = btn.gamepadButton.equals("BUTTON_X", ignoreCase = true) && (matchId || matchLabel)
            return matchId || matchLabel || matchGamepad
        }

        fun isAdsButtonStatic(btn: ButtonConfig): Boolean {
            val role = (btn.role as ButtonRole?) ?: ButtonRole.NORMAL
            if (role == ButtonRole.ADS) return true
            if (role != ButtonRole.NORMAL) return false
            val matchId = ADS_KEYWORDS.any { btn.id.contains(it, ignoreCase = true) }
            val matchLabel = ADS_KEYWORDS.any { btn.label.contains(it, ignoreCase = true) }
            val matchGamepad = btn.gamepadButton.equals("BUTTON_L2", ignoreCase = true) ||
                               btn.gamepadButton.equals("TRIGGER_L2", ignoreCase = true) ||
                               btn.gamepadButton.equals("AXIS_BRAKE", ignoreCase = true) ||
                               btn.gamepadButton.equals("AXIS_LTRIGGER", ignoreCase = true)
            return matchId || matchLabel || matchGamepad
        }

        /**
         * Normalise une clé de bouton : " button_r1 + button_x " -> "BUTTON_R1+BUTTON_X".
         * Une clé malformée perd ses parties vides ("BUTTON_R1+" -> "BUTTON_R1") et redevient donc
         * un appui simple, au lieu de créer un combo mort jamais déclenchable.
         */
        internal fun canonicalGamepadKey(raw: String): String =
            raw.split('+')
                .map { it.trim().uppercase() }
                .filter { it.isNotEmpty() }
                .joinToString("+")

        /**
         * Décompose une clé combo ("BUTTON_R1+BUTTON_X").
         *
         * @return (modificateur, déclencheur), ou null si la clé n'est pas un combo bien formé :
         *         il faut exactement deux parties distinctes et non vides. Une clé à trois parties
         *         ou un auto-combo ("BUTTON_X+BUTTON_X") est ignorée.
         */
        internal fun parseCombo(key: String): Pair<String, String>? {
            val parts = key.split('+')
            if (parts.size != 2) return null
            val modifier = parts[0].trim().uppercase()
            val trigger = parts[1].trim().uppercase()
            if (modifier.isEmpty() || trigger.isEmpty() || modifier == trigger) return null
            return modifier to trigger
        }
    }

    private class PendingTapSlot {
        @Volatile var active: Boolean = false
        var pointerId: Int = 0
        var btnId: String = ""
        var startX: Float = 0f
        var startY: Float = 0f
        var endX: Float = 0f
        var endY: Float = 0f
        var moveTimeNanos: Long = 0L
        var releaseTimeNanos: Long = 0L
        var moved: Boolean = false
    }

    @Volatile private var buttons: List<ButtonConfig> = emptyList()
    @Volatile private var buttonsByGamepadKey: Map<String, List<ButtonConfig>> = emptyMap()

    // Index des combos "MODIFICATEUR+DÉCLENCHEUR" par déclencheur, précalculé dans updateButtons()
    // pour que findCombo() ne fasse aucune allocation sur le thread d'input.
    private class ComboIndex(val modifiers: Array<String>, val comboKeys: Array<String>)
    private class ComboSpec(val trigger: String, val modifier: String, val comboKey: String)
    @Volatile private var combosByTrigger: Map<String, ComboIndex> = emptyMap()
    @Volatile private var settings: GameSettings = GameSettings()
    private val activePointers = ConcurrentHashMap<String, Int>()
    private val freePointers = (POINTER_BUTTON_START until MAX_POINTERS).toMutableSet()
    private val pendingTapSlots = Array(16) { PendingTapSlot() }
    private val activeTapCount = AtomicInteger(0)
    private val lock = Any()

    // Pre-calculated sets for O(1) role lookup
    @Volatile private var fireButtonIds: Set<String> = emptySet()
    @Volatile private var adsButtonIds: Set<String> = emptySet()
    @Volatile private var reloadButtonIds: Set<String> = emptySet()
    @Volatile private var aimButtonIds: Set<String> = emptySet()

    // Held MOBA buttons in press order: the last one follows the right stick.
    // Mutated under lock only; aimActive is read lock-free by the engine loop.
    private class AimEntry(val btnId: String, val pointerId: Int, val cx: Float, val cy: Float) {
        var x = cx
        var y = cy
    }
    private val aimStack = ArrayList<AimEntry>()
    @Volatile private var aimActive = false

    private class DragFireEntry(
        val btnId: String,
        val pointerId: Int,
        val originX: Float,
        val originY: Float,
        val explicitDragAim: Boolean
    ) {
        var currentX: Float = originX
        var currentY: Float = originY
        var isTouchDown: Boolean = true
        var recenterGapFrames: Int = 0
    }
    private val dragFireStack = ArrayList<DragFireEntry>()
    @Volatile private var heldFirePointerActive = false
    @Volatile private var explicitDragAimActive = false

    private fun isExplicitDragAim(btn: ButtonConfig): Boolean {
        val mode = (btn.mode as ButtonMode?) ?: ButtonMode.HOLD
        if (mode != ButtonMode.HOLD) return false
        if (btn.role == ButtonRole.AIM_JOYSTICK) return false
        if (btn.swipeEndX != null && btn.swipeEndY != null) return false
        return btn.dragToAim
    }

    private fun isLegacyFireDrag(btn: ButtonConfig): Boolean {
        val mode = (btn.mode as ButtonMode?) ?: ButtonMode.HOLD
        if (mode != ButtonMode.HOLD) return false
        if (btn.role == ButtonRole.AIM_JOYSTICK) return false
        if (btn.swipeEndX != null && btn.swipeEndY != null) return false
        val key = canonicalGamepadKey(btn.gamepadButton)
        return isFireButtonStatic(btn) || key == "BUTTON_R2" || key == "TRIGGER_R2"
    }

    private fun isDragFireCandidate(btn: ButtonConfig): Boolean =
        isExplicitDragAim(btn) || isLegacyFireDrag(btn)

    // Lock-free atomic counters for ultra-fast 240Hz engine queries
    private val activeFireCount = AtomicInteger(0)
    private val activeAdsCount = AtomicInteger(0)

    fun updateButtons(list: List<ButtonConfig>) {
        synchronized(lock) {
            // Copie défensive : on fige un snapshot immuable pour que les threads du lecteur
            // /dev/input (lecture sans lock) et l'éditeur HUD (mutation en place de la liste
            // passée par le profil) ne puissent pas s'interférer. Les champs sont @Volatile
            // pour garantir la publication sûre de la nouvelle référence.
            val oldButtonsById = buttons.associateBy { it.id }
            val snapshot = list.map { it.copy() }
            val newIds = snapshot.map { it.id }.toSet()

            // Held aim fingers whose button was removed, or is no longer an aim button, are
            // cancelled first at their last aimed position (not at the button center). A cancel,
            // not a release, so dropping the button never fires a shot.
            val newAimIds = snapshot.filter { it.role == ButtonRole.AIM_JOYSTICK }.map { it.id }.toSet()
            for (entry in aimStack.filter { it.btnId !in newAimIds }) {
                aimStack.remove(entry)
                if (activePointers.remove(entry.btnId) != null) freePointers.add(entry.pointerId)
                injector.cancelTouch(entry.pointerId, entry.x, entry.y)
            }
            aimActive = aimStack.isNotEmpty()

            // Réconciliation : libération et touchUp des pointeurs orphelins après un hot-switch
            val orphaned = activePointers.keys.filter { it !in newIds }
            for (id in orphaned) {
                val dragRemoved = dragFireStack.firstOrNull { it.btnId == id }
                if (dragRemoved != null) {
                    dragFireStack.remove(dragRemoved)
                }
                val pid = activePointers.remove(id)
                if (pid != null) {
                    freePointers.add(pid)
                    if (dragRemoved == null || dragRemoved.isTouchDown) {
                        val oldBtn = oldButtonsById[id]
                        val (tx, ty) = if (dragRemoved != null) {
                            dragRemoved.currentX to dragRemoved.currentY
                        } else if (oldBtn != null) {
                            SafeAreaCoordResolver.resolve(oldBtn.x, oldBtn.y, oldBtn.anchor, injector)
                        } else {
                            (0.5f * injector.screenWidth) to (0.5f * injector.screenHeight)
                        }
                        injector.touchUp(pid, tx, ty)
                    }
                }
            }
            heldFirePointerActive = dragFireStack.isNotEmpty()
            explicitDragAimActive = dragFireStack.any { it.explicitDragAim }

            // Nettoie également les taps asynchrones et rapid fire en cours pour les boutons supprimés
            for (slot in pendingTapSlots) {
                if (slot.active && slot.btnId !in newIds) {
                    slot.active = false
                    activeTapCount.decrementAndGet()
                }
            }
            val removedRapidJobs = activeRapidFireJobs.keys.filter { it !in newIds }
            for (id in removedRapidJobs) {
                activeRapidFireJobs.remove(id)?.cancel()
            }

            // Published before the button map so a press never sees the new map with the old flag
            // (that would run the camera for a frame on a profile switch).
            aimButtonIds = newAimIds
            buttons = snapshot
            buttonsByGamepadKey = snapshot.groupBy { canonicalGamepadKey(it.gamepadButton) }
            // Combos : seules les clés bien formées ("MODIFICATEUR+DÉCLENCHEUR") sont indexées, dans
            // l'ordre des boutons du profil (celui de la liste `buttons`). Voir findCombo().
            combosByTrigger = buttonsByGamepadKey.keys
                .mapNotNull { key ->
                    parseCombo(key)?.let { (modifier, trigger) -> ComboSpec(trigger, modifier, key) }
                }
                .groupBy { it.trigger }
                .mapValues { (_, specs) ->
                    ComboIndex(specs.map { it.modifier }.toTypedArray(), specs.map { it.comboKey }.toTypedArray())
                }
            fireButtonIds = snapshot.filter { isFireButtonStatic(it) }.map { it.id }.toSet()
            adsButtonIds = snapshot.filter { isAdsButtonStatic(it) }.map { it.id }.toSet()
            reloadButtonIds = snapshot.filter { isReloadButtonStatic(it) }.map { it.id }.toSet()

            // Recompute active counts in case buttons changed
            var fireCount = 0
            var adsCount = 0
            for (btnId in activePointers.keys) {
                if (fireButtonIds.contains(btnId)) fireCount++
                if (adsButtonIds.contains(btnId)) adsCount++
            }
            activeFireCount.set(fireCount)
            activeAdsCount.set(adsCount)
        }
    }

    // Tactical shortcuts callbacks
    var onToggleRecoil: (() -> Unit)? = null
    var onToggleStrafe: (() -> Unit)? = null
    var onSwitchProfile: (() -> Unit)? = null
    var onRequestLayerSwitch: ((layerId: String, delayMs: Long, triggerKey: String) -> Unit)? = null

    private val swipeProcessor = FixedSwipeProcessor(injector) { btnId, pid ->
        synchronized(lock) {
            if (activePointers[btnId] == pid) {
                activePointers.remove(btnId)
                freePointers.add(pid)
                if (fireButtonIds.contains(btnId)) activeFireCount.updateAndGet { c -> maxOf(0, c - 1) }
                if (adsButtonIds.contains(btnId)) activeAdsCount.updateAndGet { c -> maxOf(0, c - 1) }
            }
        }
    }

    private val activeRapidFireJobs = ConcurrentHashMap<String, kotlinx.coroutines.Job>()

    /**
     * Returns the combo key (e.g. "BUTTON_R1+BUTTON_X") bound to [trigger] whose modifier is in
     * [heldButtons], or null. Allocation-free.
     *
     * Règle de precedence : si plusieurs modificateurs configurés visent le même déclencheur et
     * sont maintenus en même temps, c'est le premier dans l'ordre des boutons du profil qui
     * tranche — de façon déterministe. L'éditeur HUD refuse d'assigner deux combos au même
     * déclencheur, donc ce cas ne devrait apparaître que sur un profil importé.
     */
    fun findCombo(trigger: String, heldButtons: Set<String>): String? {
        val index = combosByTrigger[trigger] ?: return null
        for (i in index.modifiers.indices) {
            if (index.modifiers[i] in heldButtons) return index.comboKeys[i]
        }
        return null
    }

    fun updateSettings(newSettings: GameSettings) {
        synchronized(lock) {
            settings = newSettings.copy()
        }
    }

    fun onButtonDown(buttonName: String) {
        val matchedButtons = buttonsByGamepadKey[buttonName.trim().uppercase()] ?: return
        if (matchedButtons.isEmpty()) return

        for (btn in matchedButtons) {
            // Handle Tactical Shortcut Roles (No touch injection)
            when (btn.role) {
                ButtonRole.TOGGLE_RECOIL -> {
                    onToggleRecoil?.invoke()
                    if (settings.hapticFeedback) {
                        hapticManager?.playProfileSwitchHaptic()
                    }
                    continue
                }
                ButtonRole.TOGGLE_STRAFE -> {
                    onToggleStrafe?.invoke()
                    if (settings.hapticFeedback) {
                        hapticManager?.playProfileSwitchHaptic()
                    }
                    continue
                }
                ButtonRole.SWITCH_PROFILE -> {
                    onSwitchProfile?.invoke()
                    if (settings.hapticFeedback) {
                        hapticManager?.playProfileSwitchHaptic()
                    }
                    continue
                }
                else -> {}
            }

            if (btn.role == ButtonRole.AIM_JOYSTICK) {
                aimDown(btn)
                continue
            }

            // Trigger haptic feedback for Fire and Reload actions
            if (settings.hapticFeedback) {
                val isFire = fireButtonIds.contains(btn.id)
                val isReload = reloadButtonIds.contains(btn.id)

                if (isFire && settings.hapticFire) {
                    hapticManager?.playFireHaptic(intensity = settings.hapticIntensity)
                } else if (isReload && settings.hapticReload) {
                    hapticManager?.playReloadHaptic(intensity = settings.hapticIntensity)
                }
            }

            val mode = (btn.mode as ButtonMode?) ?: ButtonMode.HOLD

            // Mode 1: RAPID FIRE (Turbo semi-auto loop)
            if (mode == ButtonMode.RAPID_FIRE) {
                activeRapidFireJobs.remove(btn.id)?.cancel()

                var pid: Int? = null
                synchronized(lock) {
                    if (!activePointers.containsKey(btn.id)) {
                        val allocated = freePointers.minOrNull()
                        if (allocated != null) {
                            freePointers.remove(allocated)
                            activePointers[btn.id] = allocated
                            pid = allocated
                            if (fireButtonIds.contains(btn.id)) activeFireCount.incrementAndGet()
                            if (adsButtonIds.contains(btn.id)) activeAdsCount.incrementAndGet()
                        }
                    } else {
                        pid = activePointers[btn.id]
                    }
                }

                val assignedPid = pid ?: continue

                val job = scope.launch(kotlinx.coroutines.Dispatchers.Default) {
                    val rateHz = btn.rapidFireRateHz.coerceIn(4, 30)
                    val cycleNanos = 1_000_000_000L / rateHz
                    val downNanos = (cycleNanos * 0.45f).toLong()
                    val screenW = injector.screenWidth
                    val screenH = injector.screenHeight

                    try {
                        while (isActive) {
                            val (driftX, driftY) = if (btn.rapidFireJitter > 0f) {
                                ButtonConfig.jitterOffset(
                                    btn.radius * screenH, btn.rapidFireJitter,
                                    Random.nextFloat(), Random.nextFloat()
                                )
                            } else {
                                Pair((Random.nextFloat() * 2f - 1f) * 2.5f, (Random.nextFloat() * 2f - 1f) * 2.5f)
                            }
                            val (baseTx, baseTy) = SafeAreaCoordResolver.resolve(btn.x, btn.y, btn.anchor, injector)
                            val tx = baseTx + driftX
                            val ty = baseTy + driftY

                            injector.touchDown(assignedPid, tx, ty)
                            if (settings.hapticFeedback && settings.hapticFire && fireButtonIds.contains(btn.id)) {
                                hapticManager?.playFireHaptic(intensity = settings.hapticIntensity)
                            }

                            val actualDownMs = ((downNanos / 1_000_000L) + Random.nextLong(-4, 5)).coerceAtLeast(15L)
                            kotlinx.coroutines.delay(actualDownMs)

                            injector.touchUp(assignedPid, tx, ty)

                            val upNanos = cycleNanos - downNanos
                            val actualUpMs = ((upNanos / 1_000_000L) + Random.nextLong(-4, 5)).coerceAtLeast(15L)
                            kotlinx.coroutines.delay(actualUpMs)
                        }
                    } finally {
                        withContext(NonCancellable) {
                            var shouldTouchUp = false
                            val (tx, ty) = SafeAreaCoordResolver.resolve(btn.x, btn.y, btn.anchor, injector)
                            val currentJob = coroutineContext[Job]
                            synchronized(lock) {
                                if (activeRapidFireJobs[btn.id] === currentJob) {
                                    activeRapidFireJobs.remove(btn.id)
                                    if (activePointers[btn.id] == assignedPid) {
                                        activePointers.remove(btn.id)
                                        freePointers.add(assignedPid)
                                        if (fireButtonIds.contains(btn.id)) activeFireCount.updateAndGet { c -> maxOf(0, c - 1) }
                                        if (adsButtonIds.contains(btn.id)) activeAdsCount.updateAndGet { c -> maxOf(0, c - 1) }
                                        shouldTouchUp = true
                                    }
                                }
                            }
                            if (shouldTouchUp) {
                                injector.touchUp(assignedPid, tx, ty)
                            }
                        }
                    }
                }
                activeRapidFireJobs[btn.id] = job
                continue
            }

            var isAlreadyActive = false
            var pointerId: Int? = null

            synchronized(lock) {
                if (activePointers.containsKey(btn.id)) {
                    isAlreadyActive = true
                } else {
                    val allocated = freePointers.minOrNull()
                    if (allocated == null) {
                        // Pool saturé (> 7 boutons simultanés) : on rejette proprement cet appui
                        // pour éviter la collision sur un ID déjà utilisé (bug critique pointer ID 3).
                        isAlreadyActive = true
                    } else {
                        freePointers.remove(allocated)
                        activePointers[btn.id] = allocated
                        pointerId = allocated

                        if (fireButtonIds.contains(btn.id)) activeFireCount.incrementAndGet()
                        if (adsButtonIds.contains(btn.id)) activeAdsCount.incrementAndGet()
                    }
                }
            }

            if (isAlreadyActive) {
                continue
            }

            pointerId?.let { pid ->
                val (tx, ty) = SafeAreaCoordResolver.resolve(btn.x, btn.y, btn.anchor, injector)
                btn.switchToLayerId?.let { targetLayer ->
                    onRequestLayerSwitch?.invoke(targetLayer, btn.switchLayerDelayMs, buttonName.trim().uppercase())
                }
                if (btn.swipeEndX != null && btn.swipeEndY != null) {
                    val (ex, ey) = SafeAreaCoordResolver.resolve(btn.swipeEndX!!, btn.swipeEndY!!, btn.anchor, injector)
                    if (!swipeProcessor.startSwipe(btn.id, pid, tx, ty, ex, ey, btn.swipeDurationMs, btn.swipeHoldEndMs)) {
                        synchronized(lock) {
                            activePointers.remove(btn.id)
                            freePointers.add(pid)
                        }
                    }
                    return@let
                }

                when (mode) {
                    ButtonMode.HOLD -> {
                        injector.touchDown(pid, tx, ty)
                        if (isDragFireCandidate(btn)) {
                            val explicit = isExplicitDragAim(btn)
                            synchronized(lock) {
                                dragFireStack.removeAll { it.btnId == btn.id }
                                dragFireStack.add(DragFireEntry(btn.id, pid, tx, ty, explicit))
                                heldFirePointerActive = true
                                if (explicit) explicitDragAimActive = true
                            }
                        }
                    }
                    ButtonMode.TAP -> {
                        val tapDuration = 42L + (Random.nextFloat() * 36f).toLong() // 42ms to 78ms
                        val driftX = (Random.nextFloat() * 2f - 1f) * 2.5f // +/- 2.5px micro-drift
                        val driftY = (Random.nextFloat() * 2f - 1f) * 2.5f
                        val nowNanos = System.nanoTime()
                        val moveNanos = nowNanos + (tapDuration / 2) * 1_000_000L
                        val releaseNanos = nowNanos + tapDuration * 1_000_000L

                        // Immediate touch down
                        injector.touchDown(pid, tx, ty)

                        // Remove existing pending tap slot for this button if any
                        for (slot in pendingTapSlots) {
                            if (slot.active && slot.btnId == btn.id) {
                                slot.active = false
                                activeTapCount.decrementAndGet()
                            }
                        }
                        val freeSlot = pendingTapSlots.firstOrNull { !it.active }
                        if (freeSlot != null) {
                            freeSlot.pointerId = pid
                            freeSlot.btnId = btn.id
                            freeSlot.startX = tx
                            freeSlot.startY = ty
                            freeSlot.endX = tx + driftX
                            freeSlot.endY = ty + driftY
                            freeSlot.moveTimeNanos = moveNanos
                            freeSlot.releaseTimeNanos = releaseNanos
                            freeSlot.moved = false
                            freeSlot.active = true
                            activeTapCount.incrementAndGet()
                        }
                    }
                    ButtonMode.RAPID_FIRE -> {}
                }
            }
        }
    }

    fun onButtonUp(buttonName: String) {
        val matchedButtons = buttonsByGamepadKey[buttonName.trim().uppercase()] ?: return
        if (matchedButtons.isEmpty()) return

        for (btn in matchedButtons) {
            if (btn.role == ButtonRole.AIM_JOYSTICK) {
                aimUp(btn)
                continue
            }
            val mode = (btn.mode as ButtonMode?) ?: ButtonMode.HOLD
            if (mode == ButtonMode.RAPID_FIRE) {
                activeRapidFireJobs.remove(btn.id)?.cancel()
                val (tx, ty) = SafeAreaCoordResolver.resolve(btn.x, btn.y, btn.anchor, injector)
                var pointerId: Int?
                synchronized(lock) {
                    pointerId = activePointers.remove(btn.id)
                    pointerId?.let {
                        freePointers.add(it)
                        if (fireButtonIds.contains(btn.id)) activeFireCount.updateAndGet { c -> maxOf(0, c - 1) }
                        if (adsButtonIds.contains(btn.id)) activeAdsCount.updateAndGet { c -> maxOf(0, c - 1) }
                    }
                }
                pointerId?.let { pid ->
                    injector.touchUp(pid, tx, ty)
                }
                continue
            }

            if (mode == ButtonMode.HOLD) {
                val (tx, ty) = SafeAreaCoordResolver.resolve(btn.x, btn.y, btn.anchor, injector)

                var pointerId: Int?
                var removedDrag: DragFireEntry? = null
                synchronized(lock) {
                    val dragIdx = dragFireStack.indexOfFirst { it.btnId == btn.id }
                    if (dragIdx >= 0) {
                        removedDrag = dragFireStack.removeAt(dragIdx)
                        heldFirePointerActive = dragFireStack.isNotEmpty()
                        explicitDragAimActive = dragFireStack.any { it.explicitDragAim }
                    }
                    pointerId = activePointers.remove(btn.id)
                    pointerId?.let {
                        freePointers.add(it)
                        // updateAndGet avec max(0, ...) pour éviter les valeurs négatives
                        // en cas d'événement UP orphelin (déconnexion manette mid-game).
                        if (fireButtonIds.contains(btn.id)) activeFireCount.updateAndGet { c -> maxOf(0, c - 1) }
                        if (adsButtonIds.contains(btn.id)) activeAdsCount.updateAndGet { c -> maxOf(0, c - 1) }
                    }
                }

                pointerId?.let { pid ->
                    val drag = removedDrag
                    if (drag == null || drag.isTouchDown) {
                        injector.touchUp(pid, drag?.currentX ?: tx, drag?.currentY ?: ty)
                    }
                }
            }
        }
    }

    /**
     * Called in the high-frequency engine loop to process TAP events without coroutines or GC pressure.
     */
    fun processPendingTaps(nowNanos: Long) {
        swipeProcessor.process(nowNanos)
        if (activeTapCount.get() <= 0) return

        for (i in pendingTapSlots.indices) {
            val tap = pendingTapSlots[i]
            if (!tap.active) continue

            if (!tap.moved && nowNanos >= tap.moveTimeNanos) {
                tap.moved = true
                injector.touchMove(tap.pointerId, tap.endX, tap.endY)
            }
            if (nowNanos >= tap.releaseTimeNanos) {
                injector.touchUp(tap.pointerId, tap.endX, tap.endY)
                val btnId = tap.btnId
                val pid = tap.pointerId
                tap.active = false
                activeTapCount.decrementAndGet()
                synchronized(lock) {
                    if (activePointers[btnId] == pid) {
                        activePointers.remove(btnId)
                        freePointers.add(pid)
                        if (fireButtonIds.contains(btnId)) activeFireCount.updateAndGet { c -> maxOf(0, c - 1) }
                        if (adsButtonIds.contains(btnId)) activeAdsCount.updateAndGet { c -> maxOf(0, c - 1) }
                    }
                }
            }
        }
    }

    fun releaseAll() {
        synchronized(lock) {
            swipeProcessor.clearAll()
            for (slot in pendingTapSlots) {
                slot.active = false
            }
            activeTapCount.set(0)
            for ((_, job) in activeRapidFireJobs) {
                job.cancel()
            }
            activeRapidFireJobs.clear()

            // Held aim fingers are cancelled at their last aimed position (never lifted): a forced
            // cleanup must not fire a shot. Remove them first so the loop below does not touch them.
            for (entry in aimStack) {
                activePointers.remove(entry.btnId)
                injector.cancelTouch(entry.pointerId, entry.x, entry.y)
            }
            aimStack.clear()
            aimActive = false

            for ((btnId, pid) in activePointers) {
                val dragEntry = dragFireStack.firstOrNull { it.btnId == btnId }
                if (dragEntry != null && !dragEntry.isTouchDown) continue
                val btn = buttons.find { it.id == btnId }
                val (tx, ty) = if (dragEntry != null) {
                    dragEntry.currentX to dragEntry.currentY
                } else if (btn != null) {
                    SafeAreaCoordResolver.resolve(btn.x, btn.y, btn.anchor, injector)
                } else {
                    (0.5f * injector.screenWidth) to (0.5f * injector.screenHeight)
                }
                injector.touchUp(pid, tx, ty)
            }
            dragFireStack.clear()
            heldFirePointerActive = false
            explicitDragAimActive = false
            activePointers.clear()
            freePointers.clear()
            freePointers.addAll(POINTER_BUTTON_START until MAX_POINTERS)
            activeFireCount.set(0)
            activeAdsCount.set(0)
        }
    }

    // The touch is injected while holding the lock: state change and injection are one step, so a
    // move, a pointer reuse or releaseAll can never observe a down that is not injected yet.
    private fun aimDown(btn: ButtonConfig) {
        val (cx, cy) = SafeAreaCoordResolver.resolve(btn.x, btn.y, btn.anchor, injector)
        synchronized(lock) {
            if (activePointers.containsKey(btn.id)) return
            val pointerId = freePointers.minOrNull() ?: return
            freePointers.remove(pointerId)
            activePointers[btn.id] = pointerId
            aimStack.add(AimEntry(btn.id, pointerId, cx, cy))
            aimActive = true
            injector.touchDown(pointerId, cx, cy)
        }
    }

    /** Releasing the button lifts the finger at the last aimed position: that is what fires the shot. */
    private fun aimUp(btn: ButtonConfig) {
        synchronized(lock) {
            val i = aimStack.indexOfFirst { it.btnId == btn.id }
            if (i < 0) return
            val entry = aimStack.removeAt(i)
            aimActive = aimStack.isNotEmpty()
            activePointers.remove(btn.id)
            freePointers.add(entry.pointerId)
            injector.touchUp(entry.pointerId, entry.x, entry.y)
        }
    }

    fun isButtonActive(predicate: (ButtonConfig) -> Boolean): Boolean {
        synchronized(lock) {
            return buttons.any { btn -> activePointers.containsKey(btn.id) && predicate(btn) }
        }
    }

    fun isFireButton(btn: ButtonConfig): Boolean = isFireButtonStatic(btn)
    fun isReloadButton(btn: ButtonConfig): Boolean = isReloadButtonStatic(btn)
    fun isAdsButton(btn: ButtonConfig): Boolean = isAdsButtonStatic(btn)

    // Ultra fast O(1) Zero-Allocation and Lock-Free queries on the 120-240Hz hot path
    fun isFireActive(): Boolean = activeFireCount.get() > 0
    fun isAdsActive(): Boolean = activeAdsCount.get() > 0
    fun isAimActive(): Boolean = aimActive

    /** True if a HOLD fire/R2 button is currently pressed and eligible for drag-to-aim. */
    fun hasHeldFirePointer(): Boolean = heldFirePointerActive

    /** True if any currently held HOLD button has explicit per-button `dragToAim = true`. */
    fun hasExplicitDragAimPointer(): Boolean = explicitDragAimActive

    /**
     * Engine thread: drags the currently held fire/R2 button's own touch pointer by ([dx], [dy]) px.
     * When [explicitOnly] is true, only buttons with `dragToAim = true` are dragged (so e.g. R2 Gas
     * stays stationary while R1 Car Shoot aims).
     * When the finger hits the screen edge, lifts for 1 frame and re-presses at the button origin
     * so continuous 360° aiming works even near the right edge of the screen.
     */
    fun dragHeldFirePointer(dx: Float, dy: Float, explicitOnly: Boolean = false) {
        synchronized(lock) {
            val entry = if (explicitOnly) {
                dragFireStack.lastOrNull { it.explicitDragAim }
            } else {
                dragFireStack.lastOrNull { it.explicitDragAim } ?: dragFireStack.lastOrNull()
            } ?: return
            if (entry.recenterGapFrames > 0) {
                entry.recenterGapFrames--
                if (entry.recenterGapFrames == 0) {
                    entry.currentX = entry.originX
                    entry.currentY = entry.originY
                    entry.isTouchDown = true
                    injector.touchDown(entry.pointerId, entry.originX, entry.originY)
                }
                return
            }
            if (!entry.isTouchDown) {
                entry.currentX = entry.originX
                entry.currentY = entry.originY
                entry.isTouchDown = true
                injector.touchDown(entry.pointerId, entry.originX, entry.originY)
            }
            if (dx == 0f && dy == 0f) return

            entry.currentX += dx
            entry.currentY += dy

            val screenW = injector.screenWidth.toFloat()
            val screenH = injector.screenHeight.toFloat()
            val minX = screenW * 0.04f
            val maxX = screenW * 0.98f
            val minY = screenH * 0.04f
            val maxY = screenH * 0.96f

            if (entry.currentX <= minX || entry.currentX >= maxX ||
                entry.currentY <= minY || entry.currentY >= maxY
            ) {
                entry.currentX = entry.currentX.coerceIn(minX, maxX)
                entry.currentY = entry.currentY.coerceIn(minY, maxY)
                injector.touchUp(entry.pointerId, entry.currentX, entry.currentY)
                entry.isTouchDown = false
                entry.recenterGapFrames = 1
            } else {
                injector.touchMove(entry.pointerId, entry.currentX, entry.currentY)
            }
        }
    }

    /** True if the profile has at least one MOBA button: the right-stick camera is then disabled. */
    fun hasAimButtons(): Boolean = aimButtonIds.isNotEmpty()

    /**
     * Engine thread: moves the finger of the most recently pressed MOBA button with the right stick.
     * Stick inside the deadzone = back to the center. Allocation-free.
     */
    fun processAimJoystick(rx: Float, ry: Float) {
        if (!aimActive) return
        val cfg = settings
        val deadzone = AimSettings.coerceDeadzone(cfg.aimDeadzone)
        val radius = AimSettings.coerceRadius(cfg.aimRadius)
        synchronized(lock) {
            val entry = aimStack.lastOrNull() ?: return
            var tx = entry.cx
            var ty = entry.cy
            val mag = kotlin.math.hypot(rx, ry)
            if (mag >= deadzone) {
                val norm = ((mag - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
                val dist = norm * radius * injector.screenHeight
                tx += rx / mag * dist
                ty += ry / mag * dist
            }
            if (tx != entry.x || ty != entry.y) {
                entry.x = tx
                entry.y = ty
                injector.touchMove(entry.pointerId, tx, ty)
            }
        }
    }
}
