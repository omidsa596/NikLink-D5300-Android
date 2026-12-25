package com.niklink.d5300.editor

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val EditorCanvas = Color(0xFF08090C)
private val EditorSurface = Color(0xFF131519)
private val EditorBorder = Color(0xFF252932)
private val EditorAmber = Color(0xFFF5B800)
private val EditorInk = Color(0xFFF4F5F7)
private val EditorMuted = Color(0xFFA1A9B8)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoEditorScreen(
    imageUri: Uri,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var originalPreview by remember(imageUri) { mutableStateOf<Bitmap?>(null) }
    var editedPreview by remember(imageUri) { mutableStateOf<Bitmap?>(null) }
    var aiAnalysis by remember(imageUri) { mutableStateOf<AiAnalysisResult?>(null) }
    var isLoading by remember(imageUri) { mutableStateOf(true) }
    var isSaving by remember(imageUri) { mutableStateOf(false) }
    var statusMessage by remember(imageUri) { mutableStateOf<String?>(null) }
    var errorMessage by remember(imageUri) { mutableStateOf<String?>(null) }

    var selectedPreset by remember(imageUri) { mutableStateOf(EditPreset.AI_AUTO) }
    var intensity by remember(imageUri) { mutableStateOf(1f) }
    var brightness by remember(imageUri) { mutableStateOf(0f) }
    var contrast by remember(imageUri) { mutableStateOf(0f) }
    var saturation by remember(imageUri) { mutableStateOf(0f) }
    var warmth by remember(imageUri) { mutableStateOf(0f) }
    var clarity by remember(imageUri) { mutableStateOf(0f) }
    var showOriginal by remember(imageUri) { mutableStateOf(false) }

    // Load preview bitmap and run AI analysis once
    LaunchedEffect(imageUri) {
        isLoading = true
        errorMessage = null
        val loaded = PhotoEditorEngine.loadPreviewBitmap(context, imageUri, maxDim = 1200)
        if (loaded == null) {
            errorMessage = "امکان باز کردن این تصویر وجود ندارد."
            isLoading = false
            return@LaunchedEffect
        }
        val analysis = withContext(Dispatchers.Default) {
            PhotoEditorEngine.analyzeAndComputeAiRecipe(loaded)
        }
        originalPreview = loaded
        aiAnalysis = analysis
        isLoading = false
    }

    val effectiveAdjustments = remember(
        selectedPreset, aiAnalysis, intensity, brightness, contrast, saturation, warmth, clarity
    ) {
        val aiRecipe = aiAnalysis?.recipe ?: EditAdjustments()
        val base = PhotoEditorEngine.getPresetBaseRecipe(selectedPreset, aiRecipe)
        PhotoEditorEngine.combineAdjustments(
            base = base,
            manualBrightness = brightness,
            manualContrast = contrast,
            manualSaturation = saturation,
            manualWarmth = warmth,
            manualClarity = clarity,
            intensity = intensity,
        )
    }

    // Re-render live preview off the main thread
    LaunchedEffect(originalPreview, effectiveAdjustments) {
        val src = originalPreview ?: return@LaunchedEffect
        val rendered = withContext(Dispatchers.Default) {
            PhotoEditorEngine.applyAdjustments(src, effectiveAdjustments)
        }
        editedPreview = rendered
    }

    Scaffold(
        containerColor = EditorCanvas,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "استودیو ادیت هوش مصنوعی",
                        color = EditorInk,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = EditorSurface),
                navigationIcon = {
                    TextButton(onClick = onBack) {
                        Text("بازگشت", color = EditorMuted, fontSize = 13.sp)
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            selectedPreset = EditPreset.ORIGINAL
                            intensity = 1f
                            brightness = 0f
                            contrast = 0f
                            saturation = 0f
                            warmth = 0f
                            clarity = 0f
                            showOriginal = false
                        }
                    ) {
                        Text("بازنشانی", color = EditorAmber, fontSize = 12.sp)
                    }
                }
            )
        },
        bottomBar = {
            Surface(color = EditorSurface, tonalElevation = 4.dp) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    statusMessage?.let { msg ->
                        Text(
                            text = msg,
                            color = EditorAmber,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    errorMessage?.let { msg ->
                        Text(
                            text = msg,
                            color = Color(0xFFF2A2A6),
                            fontSize = 12.sp,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    Button(
                        enabled = !isLoading && !isSaving && originalPreview != null,
                        onClick = {
                            scope.launch {
                                isSaving = true
                                statusMessage = null
                                errorMessage = null
                                try {
                                    val saved = PhotoEditorEngine.saveEditedFullResolution(
                                        context = context,
                                        sourceUri = imageUri,
                                        preset = selectedPreset,
                                        finalAdjustments = effectiveAdjustments,
                                    )
                                    statusMessage = "ذخیره شد: Pictures/NikonD5300/Edited (${saved.width}×${saved.height})"
                                } catch (e: Exception) {
                                    errorMessage = "خطا در ذخیره خروجی: ${e.message}"
                                } finally {
                                    isSaving = false
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EditorAmber,
                            contentColor = Color(0xFF111317),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Text(
                            text = if (isSaving) "در حال ذخیره با کیفیت اصلی..." else "ذخیره خروجی با کیفیت اصلی",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "توسعه‌دهنده: omidsa596 · پردازش آفلاین بدون افت کیفیت",
                        color = EditorMuted,
                        fontSize = 11.sp,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Image Preview Frame
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(310.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(EditorSurface)
                    .border(1.dp, EditorBorder, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (isLoading) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = EditorAmber)
                        Spacer(Modifier.height(10.dp))
                        Text("در حال تحلیل هوشمند تصویر...", color = EditorMuted, fontSize = 12.sp)
                    }
                } else {
                    val bmpToShow = if (showOriginal) originalPreview else (editedPreview ?: originalPreview)
                    if (bmpToShow != null) {
                        Image(
                            bitmap = bmpToShow.asImageBitmap(),
                            contentDescription = "پیش‌نمایش ویرایش عکس",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }

            // Before / After Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = { showOriginal = !showOriginal },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = if (showOriginal) "نمایش نسخه ادیت‌شده" else "مقایسه با عکس اصلی",
                        color = if (showOriginal) EditorAmber else EditorInk,
                        fontSize = 12.sp,
                    )
                }
                aiAnalysis?.let { info ->
                    Text(
                        text = "نور: ${info.avgLuma} · ${info.whiteBalanceNote}",
                        color = EditorMuted,
                        fontSize = 11.sp,
                    )
                }
            }

            // Prominent 1-Tap AI Auto-Enhance Button
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF1B180F))
                    .border(1.dp, EditorAmber.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                    .padding(14.dp),
            ) {
                Button(
                    onClick = {
                        selectedPreset = EditPreset.AI_AUTO
                        intensity = 1f
                        brightness = 0f
                        contrast = 0f
                        saturation = 0f
                        warmth = 0f
                        clarity = 0f
                        showOriginal = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EditorAmber,
                        contentColor = Color(0xFF111317),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("✨ ادیت هوش مصنوعی (یک‌کلیکه)", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
                aiAnalysis?.let { info ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "تشخیص هوشمند: ${info.summary}",
                        color = EditorInk,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }
            }

            // Creative Presets Row
            Text("فیلترهای حرفه‌ای", color = EditorInk, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EditPreset.entries.filter { !it.isAi }.forEach { preset ->
                    val isActive = selectedPreset == preset
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isActive) EditorAmber.copy(alpha = 0.16f) else EditorSurface)
                            .border(
                                width = if (isActive) 1.5.dp else 1.dp,
                                color = if (isActive) EditorAmber else EditorBorder,
                                shape = RoundedCornerShape(10.dp),
                            )
                            .clickable {
                                selectedPreset = preset
                                showOriginal = false
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = preset.label,
                            color = if (isActive) EditorAmber else EditorInk,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                        )
                        Text(
                            text = preset.shortDesc,
                            color = EditorMuted,
                            fontSize = 10.sp,
                        )
                    }
                }
            }

            // Fine-Tune Sliders
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(EditorSurface)
                    .border(1.dp, EditorBorder, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("تنظیمات دقیق دستی", color = EditorInk, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                EditorSliderRow("شدت فیلتر", intensity, 0f..1f, "${(intensity * 100).roundToInt()}%") {
                    intensity = it
                }
                EditorSliderRow("روشنایی", brightness, -0.35f..0.35f, "${(brightness * 100).roundToInt()}") {
                    brightness = it
                }
                EditorSliderRow("کنتراست", contrast, -0.30f..0.45f, "${(contrast * 100).roundToInt()}") {
                    contrast = it
                }
                EditorSliderRow("اشباع رنگ", saturation, -0.80f..0.60f, "${(saturation * 100).roundToInt()}") {
                    saturation = it
                }
                EditorSliderRow("گرمای رنگ", warmth, -0.35f..0.35f, "${(warmth * 100).roundToInt()}") {
                    warmth = it
                }
                EditorSliderRow("شفافیت (Sharpness)", clarity, 0f..0.80f, "${(clarity * 100).roundToInt()}%") {
                    clarity = it
                }
            }
        }
    }
}

@Composable
private fun EditorSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: String,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, color = EditorMuted, fontSize = 12.sp)
            Text(display, color = EditorInk, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = EditorAmber,
                activeTrackColor = EditorAmber,
                inactiveTrackColor = EditorBorder,
            ),
        )
    }
}
