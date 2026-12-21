package com.kinou.gameassist.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.kinou.gameassist.automap.AiSettingsStore
import com.kinou.gameassist.automap.AutoMapPendingResult
import com.kinou.gameassist.automap.AutoMapSessionHolder
import com.kinou.gameassist.automap.InstantHudScanner
import com.kinou.gameassist.automap.RecordedSession
import com.kinou.gameassist.automap.RecordingLayer
import com.kinou.gameassist.automap.VisionAutoLabeler
import com.kinou.gameassist.data.model.ButtonConfig
import com.kinou.gameassist.data.model.ButtonMode
import com.kinou.gameassist.data.model.GameProfile
import com.kinou.gameassist.data.model.deepCopy
import com.kinou.gameassist.data.repository.ScreenshotManager
import com.kinou.gameassist.injector.ShizukuManager
import com.kinou.gameassist.injector.ShizukuStatus
import com.kinou.gameassist.service.OverlayService
import com.kinou.gameassist.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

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
    var isEditingApiKey by remember { mutableStateOf(AiSettingsStore.getApiKey(context).isBlank()) }
    var isTestingApiKey by remember { mutableStateOf(false) }
    var apiKeyTestStatus by remember { mutableStateOf<String?>(null) }

    var profileName by remember { mutableStateOf("Payback 3 (Auto-Map)") }
    var packageName by remember { mutableStateOf("net.apex_designs.pb3") }

    // Gallery screenshot state (Clear 3-step Gemini AI upload)
    var onFootGalleryFile by remember { mutableStateOf<File?>(null) }
    var drivingGalleryFile by remember { mutableStateOf<File?>(null) }
    var onFootPreview by remember { mutableStateOf<Bitmap?>(null) }
    var drivingPreview by remember { mutableStateOf<Bitmap?>(null) }
    var isGeneratingFromGallery by remember { mutableStateOf(false) }
    var galleryStatusText by remember { mutableStateOf<String?>(null) }

    val onFootPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val saved = copyUriToCacheFile(context, uri, "gallery_on_foot.jpg")
                val bmp = saved?.let { decodeSampledPreview(it) }
                withContext(Dispatchers.Main) {
                    onFootGalleryFile = saved
                    onFootPreview = bmp
                    galleryStatusText = null
                }
            }
        }
    }

    val drivingPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val saved = copyUriToCacheFile(context, uri, "gallery_driving.jpg")
                val bmp = saved?.let { decodeSampledPreview(it) }
                withContext(Dispatchers.Main) {
                    drivingGalleryFile = saved
                    drivingPreview = bmp
                    galleryStatusText = null
                }
            }
        }
    }

    // Editable draft copy when a recording or AI scan is available
    var draftProfile by remember(pendingResult) {
        mutableStateOf(pendingResult?.profile?.deepCopy())
    }
    var selectedLayerIndex by remember(pendingResult) { mutableIntStateOf(0) }
    var isAiLabeling by remember { mutableStateOf(false) }
    var aiStatusMessage by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Auto-Map & Gemini AI", color = NeonCyan, fontWeight = FontWeight.Bold, fontSize = 18.sp) },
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
                // =========================================================
                // LANGKAH 1: GEMINI API KEY (RINGKAS)
                // =========================================================
                Card(
                    colors = CardDefaults.cardColors(containerColor = DarkCard),
                    border = BorderStroke(1.dp, if (apiKeyInput.isNotBlank() && !isEditingApiKey) NeonGreen.copy(alpha = 0.6f) else DarkCardBorder),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (apiKeyInput.isNotBlank() && !isEditingApiKey) "✓ Langkah 1: Gemini API Key Siap" else "Langkah 1: Masukkan Gemini API Key",
                                color = if (apiKeyInput.isNotBlank() && !isEditingApiKey) NeonGreen else NeonCyan,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                            if (apiKeyInput.isNotBlank()) {
                                TextButton(onClick = { isEditingApiKey = !isEditingApiKey }) {
                                    Text(if (isEditingApiKey) "Tutup" else "Ubah", color = NeonCyan, fontSize = 12.sp)
                                }
                            }
                        }

                        if (isEditingApiKey) {
                            OutlinedTextField(
                                value = apiKeyInput,
                                onValueChange = { apiKeyInput = it },
                                label = { Text("Gemini API Key") },
                                singleLine = true,
                                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showApiKey = !showApiKey }) {
                                        Icon(if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = null)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = modelInput,
                                onValueChange = { modelInput = it },
                                label = { Text("Model (default: gemini-2.5-flash)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = {
                                        isTestingApiKey = true
                                        apiKeyTestStatus = null
                                        scope.launch {
                                            val res = InstantHudScanner.testApiKey(apiKeyInput, modelInput)
                                            isTestingApiKey = false
                                            apiKeyTestStatus = res.fold(
                                                onSuccess = { "✓ $it" },
                                                onFailure = { "Gagal: ${it.message}" }
                                            )
                                        }
                                    },
                                    enabled = !isTestingApiKey && apiKeyInput.isNotBlank(),
                                    border = BorderStroke(1.dp, NeonCyan),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (isTestingApiKey) "Testing..." else "Test API Key", color = NeonCyan, fontSize = 12.sp)
                                }
                                Button(
                                    onClick = {
                                        AiSettingsStore.saveApiKey(context, apiKeyInput)
                                        AiSettingsStore.saveModel(context, modelInput)
                                        isEditingApiKey = false
                                        Toast.makeText(context, "Gemini API Key tersimpan!", Toast.LENGTH_SHORT).show()
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = NeonCyan),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Simpan", color = Color.Black, fontWeight = FontWeight.Bold)
                                }
                            }
                            if (apiKeyTestStatus != null) {
                                Text(
                                    apiKeyTestStatus!!,
                                    color = if (apiKeyTestStatus!!.startsWith("✓")) NeonGreen else NeonPink,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }

                // =========================================================
                // LANGKAH 2 & 3: UPLOAD SCREENSHOT GALERI -> AUTO-MAP AI
                // =========================================================
                Card(
                    colors = CardDefaults.cardColors(containerColor = DarkCard),
                    border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.55f)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Langkah 2: Masukkan Screenshot Game", color = NeonCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(
                            "Ambil screenshot saat main Payback 3 (jalan kaki & saat menyetir), lalu pilih gambarnya di sini agar Gemini langsung memetakan semua tombolnya.",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )

                        // Screenshot 1: On-Foot
                        ScreenshotPickerBox(
                            title = "Screenshot 1: Mode Jalan Kaki (On-Foot)",
                            preview = onFootPreview,
                            onPick = { onFootPicker.launch("image/*") },
                            onClear = if (onFootGalleryFile != null) {
                                { onFootGalleryFile = null; onFootPreview = null }
                            } else null
                        )

                        // Screenshot 2: Driving (Opsional)
                        ScreenshotPickerBox(
                            title = "Screenshot 2: Mode Mobil / Driving (Opsional)",
                            preview = drivingPreview,
                            onPick = { drivingPicker.launch("image/*") },
                            onClear = if (drivingGalleryFile != null) {
                                { drivingGalleryFile = null; drivingPreview = null }
                            } else null
                        )

                        HorizontalDivider(color = DarkCardBorder)
                        Text("Langkah 3: Buat Mapping Otomatis", color = NeonGreen, fontWeight = FontWeight.Bold, fontSize = 14.sp)

                        val hasShot = onFootGalleryFile != null || drivingGalleryFile != null
                        Button(
                            onClick = {
                                val key = apiKeyInput.trim()
                                if (key.isEmpty()) {
                                    isEditingApiKey = true
                                    galleryStatusText = "Masukkan & simpan Gemini API Key di Langkah 1 dulu."
                                    return@Button
                                }
                                AiSettingsStore.saveApiKey(context, key)
                                AiSettingsStore.saveModel(context, modelInput)

                                isGeneratingFromGallery = true
                                galleryStatusText = "⏳ Gemini AI sedang membaca posisi tombol di screenshot..."

                                scope.launch {
                                    try {
                                        val footFile = onFootGalleryFile
                                        val driveFile = drivingGalleryFile
                                        val refForDims = footFile ?: driveFile
                                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                        if (refForDims != null) BitmapFactory.decodeFile(refForDims.absolutePath, opts)
                                        val dm = context.resources.displayMetrics
                                        val sw = if (opts.outWidth > 0) opts.outWidth else maxOf(dm.widthPixels, dm.heightPixels)
                                        val sh = if (opts.outHeight > 0) opts.outHeight else minOf(dm.widthPixels, dm.heightPixels)

                                        var merged: GameProfile? = null
                                        var lastOutcome: com.kinou.gameassist.automap.ScanOutcome? = null

                                        if (footFile != null) {
                                            galleryStatusText = "⏳ Memetakan HUD Jalan Kaki (On-Foot)..."
                                            val outcome = InstantHudScanner.scanScreenshot(
                                                context, footFile, RecordingLayer.ON_FOOT,
                                                sw, sh, 0, 0, sw, sh, packageName.trim()
                                            )
                                            lastOutcome = outcome
                                            if (outcome.aiError != null) {
                                                error("Gemini gagal: ${outcome.aiError}")
                                            }
                                            merged = InstantHudScanner.mergeDetectedLayerIntoProfile(
                                                merged, outcome.layout, packageName.trim(), profileName.trim()
                                            )
                                        }
                                        if (driveFile != null) {
                                            galleryStatusText = "⏳ Memetakan HUD Mobil (Driving + PWM)..."
                                            val outcome = InstantHudScanner.scanScreenshot(
                                                context, driveFile, RecordingLayer.DRIVING,
                                                sw, sh, 0, 0, sw, sh, packageName.trim()
                                            )
                                            lastOutcome = outcome
                                            if (outcome.aiError != null) {
                                                error("Gemini gagal: ${outcome.aiError}")
                                            }
                                            merged = InstantHudScanner.mergeDetectedLayerIntoProfile(
                                                merged, outcome.layout, packageName.trim(), profileName.trim()
                                            )
                                        }

                                        val finalProfile = merged ?: error("Tidak ada screenshot yang dipilih")
                                        // Save On-Foot screenshot into profile so HUD Editor displays it
                                        val refFile = footFile ?: driveFile
                                        if (refFile != null) {
                                            val savedPath = withContext(Dispatchers.IO) {
                                                val dir = ScreenshotManager.getScreenshotsDir(context)
                                                val dst = File(dir, "${finalProfile.id}_hud.jpg")
                                                refFile.copyTo(dst, overwrite = true)
                                                dst.absolutePath
                                            }
                                            finalProfile.customScreenshotPath = savedPath
                                        }

                                        val session = RecordedSession(
                                            screenWidth = sw,
                                            screenHeight = sh,
                                            safeLeft = 0,
                                            safeTop = 0,
                                            safeRight = sw,
                                            safeBottom = sh,
                                            strokes = emptyList(),
                                            layerSwitchEventsMs = emptyList(),
                                            onFootScreenshotPath = footFile?.absolutePath,
                                            drivingScreenshotPath = driveFile?.absolutePath
                                        )
                                        isGeneratingFromGallery = false
                                        galleryStatusText = null
                                        AutoMapSessionHolder.publish(AutoMapPendingResult(finalProfile, session))
                                    } catch (e: Exception) {
                                        isGeneratingFromGallery = false
                                        galleryStatusText = "Gagal: ${e.message}"
                                    }
                                }
                            },
                            enabled = hasShot && !isGeneratingFromGallery,
                            colors = ButtonDefaults.buttonColors(containerColor = NeonGreen),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth().height(52.dp)
                        ) {
                            if (isGeneratingFromGallery) {
                                CircularProgressIndicator(color = Color.Black, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Memproses dengan Gemini AI...", color = Color.Black, fontWeight = FontWeight.Bold)
                            } else {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.Black)
                                Spacer(Modifier.width(8.dp))
                                Text("Auto-Map Otomatis dengan Gemini AI", color = Color.Black, fontWeight = FontWeight.Bold)
                            }
                        }

                        if (galleryStatusText != null) {
                            Text(
                                galleryStatusText!!,
                                color = if (galleryStatusText!!.startsWith("Gagal")) NeonPink else NeonCyan,
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                // =========================================================
                // CARA CEPAT DI DALAM GAME: FLOATING + / - & PRESET PAYBACK 3
                // =========================================================
                Card(
                    colors = CardDefaults.cardColors(containerColor = DarkCard),
                    border = BorderStroke(1.dp, DarkCardBorder),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Atau Rekam Langsung di Dalam Game (+ / -)", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(
                            "Munculkan bar melayang dengan tombol [ + ] dan [ - ]: tekan [ + ] lalu sentuh 1 tombol di layar game, tekan [ - ] untuk hapus jika salah, lalu [ ✓ Selesai ].",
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
                            label = { Text("Package Name Game") },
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
                                    putExtra(OverlayService.EXTRA_AUTOMAP_START_RECORDING, true)
                                }
                                ContextCompat.startForegroundService(context, intent)
                                val launchIntent = runCatching {
                                    context.packageManager.getLaunchIntentForPackage(packageName.trim())
                                }.getOrNull()
                                if (launchIntent != null) {
                                    context.startActivity(launchIntent)
                                } else {
                                    Toast.makeText(context, "Floating Auto-Map (+ / -) aktif! Buka game sekarang.", Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = canRecord,
                            colors = ButtonDefaults.buttonColors(containerColor = NeonCyan),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth().height(50.dp)
                        ) {
                            Icon(Icons.Default.AddCircleOutline, contentDescription = null, tint = Color.Black)
                            Spacer(Modifier.width(8.dp))
                            Text("Buka Floating Auto-Map (+ / -)", color = Color.Black, fontWeight = FontWeight.Bold)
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
                                Toast.makeText(context, "Preset Payback 3 (Smooth Aim + 2-Layer + PWM) aktif!", Toast.LENGTH_SHORT).show()
                            },
                            border = BorderStroke(1.dp, NeonGreen),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.DirectionsCar, contentDescription = null, tint = NeonGreen, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Pasang Preset Payback 3 (Smooth Aim + PWM)", color = NeonGreen, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        }
                    }
                }
            } else {
                // =========================================================
                // REVIEW STATE
                // =========================================================
                val session = activePending.session
                Card(
                    colors = CardDefaults.cardColors(containerColor = DarkCard),
                    border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Hasil Auto-Map Siap Disimpan", color = NeonCyan, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        val layerCount = if (activeDraft.layers.isNotEmpty()) activeDraft.layers.size else 1
                        val shotCount = listOfNotNull(session.onFootScreenshotPath, session.drivingScreenshotPath).size
                        Text(
                            "Layer: $layerCount · Kamera: ${activeDraft.camera.mode.name} · Screenshot: $shotCount/2",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )

                        if (session.onFootScreenshotPath != null) {
                            Button(
                                onClick = {
                                    val key = apiKeyInput.trim()
                                    if (key.isEmpty()) {
                                        aiStatusMessage = "Isi Gemini API Key terlebih dahulu."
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
                                            aiStatusMessage = "AI selesai menamai ${info.updatedCount} tombol!"
                                        }.onFailure { err ->
                                            aiStatusMessage = "AI Error: ${err.message}"
                                        }
                                    }
                                },
                                enabled = !isAiLabeling,
                                colors = ButtonDefaults.buttonColors(containerColor = NeonGreen),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (isAiLabeling) {
                                    CircularProgressIndicator(color = Color.Black, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Menamai Tombol dengan AI...", color = Color.Black, fontWeight = FontWeight.Bold)
                                } else {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.Black)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Rapikan Nama & Ikon dengan Gemini AI", color = Color.Black, fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        if (aiStatusMessage != null) {
                            Text(aiStatusMessage!!, color = if (aiStatusMessage!!.startsWith("AI Error")) NeonPink else NeonGreen, fontSize = 12.sp)
                        }
                    }
                }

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
                        val camDesc = if (currentCamera.enabled) "${currentCamera.mode.name} (${String.format("%.2f..%.2f", currentCamera.rectX1, currentCamera.rectX2)})" else "Off"
                        Text("Joystick: $joyDesc", color = NeonGreen, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text("Kamera Kanan: $camDesc", color = NeonOrange, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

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
        }
    }
}

@Composable
private fun ScreenshotPickerBox(
    title: String,
    preview: Bitmap?,
    onPick: () -> Unit,
    onClear: (() -> Unit)?
) {
    Surface(
        color = DarkSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (preview != null) NeonGreen.copy(alpha = 0.6f) else DarkCardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            if (preview != null) {
                Image(
                    bitmap = preview.asImageBitmap(),
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onPick,
                    border = BorderStroke(1.dp, NeonCyan),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Image, contentDescription = null, tint = NeonCyan, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (preview != null) "Ganti Screenshot" else "Pilih dari Galeri", color = NeonCyan, fontSize = 12.sp)
                }
                if (onClear != null) {
                    OutlinedButton(
                        onClick = onClear,
                        border = BorderStroke(1.dp, NeonPink)
                    ) {
                        Text("Hapus", color = NeonPink, fontSize = 12.sp)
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

private fun copyUriToCacheFile(context: android.content.Context, uri: Uri, fileName: String): File? {
    return try {
        val dir = File(context.cacheDir, "automap").apply { mkdirs() }
        val dst = File(dir, fileName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dst).use { output ->
                input.copyTo(output)
            }
        } ?: return null
        if (dst.length() > 0L) dst else null
    } catch (_: Exception) {
        null
    }
}

private fun decodeSampledPreview(file: File, maxW: Int = 640): Bitmap? {
    return try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        var sample = 1
        while (opts.outWidth / sample > maxW) sample *= 2
        BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (_: Exception) {
        null
    }
}
