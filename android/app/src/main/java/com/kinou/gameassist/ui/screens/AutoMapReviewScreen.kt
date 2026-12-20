package com.kinou.gameassist.ui.screens

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.kinou.gameassist.automap.AiSettingsStore
import com.kinou.gameassist.automap.AutoMapSessionHolder
import com.kinou.gameassist.automap.VisionAutoLabeler
import com.kinou.gameassist.data.model.ButtonConfig
import com.kinou.gameassist.data.model.ButtonMode
import com.kinou.gameassist.data.model.GameProfile
import com.kinou.gameassist.data.model.deepCopy
import com.kinou.gameassist.injector.ShizukuManager
import com.kinou.gameassist.injector.ShizukuStatus
import com.kinou.gameassist.service.OverlayService
import com.kinou.gameassist.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoMapReviewScreen(
    onSaveAndActivateProfile: (GameProfile) -> Unit,
    onCreatePayback3Preset: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pendingResult by AutoMapSessionHolder.pendingResult.collectAsState()
    val shizukuStatus by ShizukuManager.status.collectAsState()

    var apiKeyInput by remember { mutableStateOf(AiSettingsStore.getApiKey(context)) }
    var modelInput by remember { mutableStateOf(AiSettingsStore.getModel(context)) }
    var showApiKey by remember { mutableStateOf(false) }

    var profileName by remember { mutableStateOf("Payback 3 (Auto-Map)") }
    var packageName by remember { mutableStateOf("net.apex_designs.pb3") }

    // Editable draft copy when a recording is available
    var draftProfile by remember(pendingResult) {
        mutableStateOf(pendingResult?.profile?.deepCopy())
    }
    var selectedLayerIndex by remember(pendingResult) { mutableIntStateOf(0) }
    var isAiLabeling by remember { mutableStateOf(false) }
    var aiStatusMessage by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Auto-Map (Play-to-Learn)", color = NeonCyan, fontWeight = FontWeight.Bold, fontSize = 18.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkSurface)
            )
        },
        containerColor = DarkBackground
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            val activeDraft = draftProfile
            val activePending = pendingResult

            if (activeDraft == null || activePending == null) {
                // READY STATE: Start Play-to-Learn or Load Payback 3 Preset + AI Settings
                Card(
                    colors = CardDefaults.cardColors(containerColor = DarkCard),
                    border = BorderStroke(1.dp, DarkCardBorder),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Mode 1: 1-Tap Instant Auto-Map (3 Detik)", color = NeonCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(
                            "Buka Payback 3 -> tarik handle OpenMapper -> ketuk 'Auto-Map (Rekam)' -> pilih '⚡ Scan On-Foot' atau '⚡ Scan Driving'. Tombol, joystick & layer langsung terbentuk di atas layar!",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )

                        HorizontalDivider(color = DarkCardBorder)

                        Text("Mode 2: Rekam Main (Play-to-Learn)", color = NeonGreen, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text(
                            "Atau rekam sentuhan jari 2-5 menit saat bermain: OpenMapper otomatis memetakan tap, hold, joystick, kamera, fixed swipe, dan 2-layer kendaraan.",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )

                        OutlinedTextField(
                            value = profileName,
                            onValueChange = { profileName = it },
                            label = { Text("Nama Profil") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = packageName,
                            onValueChange = { packageName = it },
                            label = { Text("Package Name Game (opsional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        val canRecord = shizukuStatus == ShizukuStatus.RUNNING_AUTHORIZED && Settings.canDrawOverlays(context)
                        Button(
                            onClick = {
                                val intent = Intent(context, OverlayService::class.java).apply {
                                    action = OverlayService.ACTION_START_AUTOMAP
                                    putExtra(OverlayService.EXTRA_AUTOMAP_NAME, profileName.ifBlank { "Payback 3 (Auto-Map)" })
                                    putExtra(OverlayService.EXTRA_AUTOMAP_PKG, packageName.ifBlank { "net.apex_designs.pb3" })
                                    putExtra(OverlayService.EXTRA_AUTOMAP_START_RECORDING, false)
                                }
                                ContextCompat.startForegroundService(context, intent)
                                val launchIntent = runCatching {
                                    context.packageManager.getLaunchIntentForPackage(packageName.trim())
                                }.getOrNull()
                                if (launchIntent != null) {
                                    context.startActivity(launchIntent)
                                } else {
                                    Toast.makeText(context, "Rekaman dimulai! Buka game sekarang.", Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = canRecord,
                            colors = ButtonDefaults.buttonColors(containerColor = NeonCyan),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth().height(52.dp)
                        ) {
                            Icon(Icons.Default.FiberManualRecord, contentDescription = null, tint = Color.Black)
                            Spacer(Modifier.width(8.dp))
                            Text("Mulai Rekam Main (Auto-Map)", color = Color.Black, fontWeight = FontWeight.Bold)
                        }

                        if (!canRecord) {
                            Text(
                                "Pastikan Shizuku aktif (Authorized) dan izin Overlay sudah menyala.",
                                color = NeonOrange,
                                fontSize = 11.sp
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                onCreatePayback3Preset()
                                Toast.makeText(context, "Preset Payback 3 (2-Layer + PWM + Anchor) dibuat & diaktifkan!", Toast.LENGTH_SHORT).show()
                            },
                            border = BorderStroke(1.dp, NeonGreen),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.DirectionsCar, contentDescription = null, tint = NeonGreen, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Pasang Preset Payback 3 (2-Layer + PWM)", color = NeonGreen, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        }
                    }
                }
            } else {
                // REVIEW STATE: Inspect detected layers, run Phase 3 AI Auto-Label, Save
                val session = activePending.session
                Card(
                    colors = CardDefaults.cardColors(containerColor = DarkCard),
                    border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Hasil Analisis Play-to-Learn", color = NeonCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        val layerCount = if (activeDraft.layers.isNotEmpty()) activeDraft.layers.size else 1
                        val shotCount = listOfNotNull(session.onFootScreenshotPath, session.drivingScreenshotPath).size
                        Text(
                            "Layer: $layerCount · Total Stroke: ${session.strokes.size} · Screenshot: $shotCount/2",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )

                        Button(
                            onClick = {
                                val key = apiKeyInput.trim()
                                if (key.isEmpty()) {
                                    aiStatusMessage = "Isi Gemini API Key di bawah terlebih dahulu untuk Auto-Label AI."
                                    return@Button
                                }
                                AiSettingsStore.saveApiKey(context, key)
                                AiSettingsStore.saveModel(context, modelInput)
                                isAiLabeling = true
                                aiStatusMessage = null
                                scope.launch {
                                    val copy = activeDraft.deepCopy()
                                    val res = VisionAutoLabeler.labelProfileWithGemini(key, modelInput, copy, session)
                                    isAiLabeling = false
                                    res.onSuccess { info ->
                                        draftProfile = copy
                                        aiStatusMessage = "AI selesai memberi label ${info.updatedCount} tombol!"
                                    }.onFailure { err ->
                                        aiStatusMessage = "AI Error: ${err.message}"
                                    }
                                }
                            },
                            enabled = !isAiLabeling && session.onFootScreenshotPath != null,
                            colors = ButtonDefaults.buttonColors(containerColor = NeonGreen),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (isAiLabeling) {
                                CircularProgressIndicator(color = Color.Black, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Menganalisis Screenshot...", color = Color.Black, fontWeight = FontWeight.Bold)
                            } else {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.Black)
                                Spacer(Modifier.width(8.dp))
                                Text("Auto-Label dengan AI (Fase 3)", color = Color.Black, fontWeight = FontWeight.Bold)
                            }
                        }

                        if (aiStatusMessage != null) {
                            Text(aiStatusMessage!!, color = if (aiStatusMessage!!.startsWith("AI Error")) NeonPink else NeonGreen, fontSize = 12.sp)
                        }
                    }
                }

                // Layer tabs if 2 layers exist
                val hasLayers = activeDraft.layers.isNotEmpty()
                if (hasLayers) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        activeDraft.layers.forEachIndexed { idx, layer ->
                            val selected = selectedLayerIndex == idx
                            FilterChip(
                                selected = selected,
                                onClick = { selectedLayerIndex = idx },
                                label = { Text("${layer.name} (${layer.buttons.size})", fontWeight = FontWeight.Bold) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                val currentJoystick = if (hasLayers) activeDraft.layers[selectedLayerIndex].joystick else activeDraft.joystick
                val currentCamera = if (hasLayers) activeDraft.layers[selectedLayerIndex].camera else activeDraft.camera
                val currentButtons = if (hasLayers) activeDraft.layers[selectedLayerIndex].buttons else activeDraft.buttons

                Card(
                    colors = CardDefaults.cardColors(containerColor = DarkSurface),
                    border = BorderStroke(1.dp, DarkCardBorder),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val joyDesc = when {
                            currentJoystick.pwmSteeringEnabled -> "PWM Steering (${currentJoystick.anchor ?: "ABS"})"
                            currentJoystick.enabled -> "Analog Stick (${currentJoystick.anchor ?: "ABS"})"
                            else -> "Off"
                        }
                        val camDesc = if (currentCamera.enabled) "Active (${String.format("%.2f..%.2f", currentCamera.rectX1, currentCamera.rectX2)})" else "Off"
                        Text("Joystick: $joyDesc", color = NeonGreen, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text("Kamera Kanan: $camDesc", color = NeonOrange, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                // Detected Buttons List
                currentButtons.forEachIndexed { idx, btn ->
                    AutoMapButtonCard(
                        index = idx + 1,
                        btn = btn,
                        onUpdate = { updated ->
                            val copy = activeDraft.deepCopy()
                            val targetList = if (copy.layers.isNotEmpty()) copy.layers[selectedLayerIndex].buttons else copy.buttons
                            targetList[idx] = updated
                            if (copy.layers.isNotEmpty() && selectedLayerIndex == 0) {
                                copy.buttons = copy.layers[0].buttons.map { it.copy() }.toMutableList()
                            }
                            draftProfile = copy
                        },
                        onDelete = {
                            val copy = activeDraft.deepCopy()
                            val targetList = if (copy.layers.isNotEmpty()) copy.layers[selectedLayerIndex].buttons else copy.buttons
                            targetList.removeAt(idx)
                            if (copy.layers.isNotEmpty() && selectedLayerIndex == 0) {
                                copy.buttons = copy.layers[0].buttons.map { it.copy() }.toMutableList()
                            }
                            draftProfile = copy
                        }
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            AutoMapSessionHolder.clear()
                            draftProfile = null
                        },
                        border = BorderStroke(1.dp, NeonPink),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Text("Buang", color = NeonPink, fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = {
                            onSaveAndActivateProfile(activeDraft)
                            AutoMapSessionHolder.clear()
                            Toast.makeText(context, "Profil '${activeDraft.name}' disimpan & aktif!", Toast.LENGTH_SHORT).show()
                            onBack()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = NeonCyan),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(2f).height(48.dp)
                    ) {
                        Text("Simpan & Aktifkan Profil", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Fase 3 AI Settings Card (always accessible)
            Card(
                colors = CardDefaults.cardColors(containerColor = DarkCard),
                border = BorderStroke(1.dp, DarkCardBorder),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Pengaturan Vision AI (Fase 3 - Opsional)", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(
                        "Kirim 1-2 screenshot berlingkaran ke Gemini Vision API untuk menamai tombol & menyambung layer otomatis.",
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = { Text("Gemini API Key") },
                        singleLine = true,
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(
                                    if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = null
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = modelInput,
                        onValueChange = { modelInput = it },
                        label = { Text("Model (contoh: gemini-2.5-flash)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = {
                            AiSettingsStore.saveApiKey(context, apiKeyInput)
                            AiSettingsStore.saveModel(context, modelInput)
                            Toast.makeText(context, "Pengaturan Gemini AI disimpan", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Simpan API Key", color = NeonCyan)
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoMapButtonCard(
    index: Int,
    btn: ButtonConfig,
    onUpdate: (ButtonConfig) -> Unit,
    onDelete: () -> Unit
) {
    var keyMenuExpanded by remember { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = DarkCard),
        border = BorderStroke(1.dp, DarkCardBorder),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("#$index · ${btn.anchor ?: "ABS"}", color = NeonCyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (btn.swipeEndX != null) {
                        Text("SWIPE", color = NeonOrange, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    if (btn.switchToLayerId != null) {
                        Text("-> ${btn.switchToLayerId}", color = NeonGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(22.dp)) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = NeonPink, modifier = Modifier.size(16.dp))
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = btn.label,
                    onValueChange = { onUpdate(btn.copy(label = it)) },
                    label = { Text("Label") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )

                Box {
                    OutlinedButton(onClick = { keyMenuExpanded = true }) {
                        Text(btn.gamepadButton.replace("BUTTON_", ""), color = NeonCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    DropdownMenu(
                        expanded = keyMenuExpanded,
                        onDismissRequest = { keyMenuExpanded = false },
                        modifier = Modifier.background(DarkCard)
                    ) {
                        VisionAutoLabeler.ALLOWED_GAMEPAD_BUTTONS.forEach { key ->
                            DropdownMenuItem(
                                text = { Text(key, color = TextPrimary, fontSize = 12.sp) },
                                onClick = {
                                    keyMenuExpanded = false
                                    onUpdate(btn.copy(gamepadButton = key))
                                }
                            )
                        }
                    }
                }

                FilterChip(
                    selected = btn.mode == ButtonMode.HOLD,
                    onClick = {
                        val nextMode = if (btn.mode == ButtonMode.HOLD) ButtonMode.TAP else ButtonMode.HOLD
                        onUpdate(btn.copy(mode = nextMode))
                    },
                    label = { Text(btn.mode.name, fontSize = 11.sp) }
                )
            }
        }
    }
}
