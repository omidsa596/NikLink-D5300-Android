package com.niklink.d5300

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.niklink.d5300.editor.PhotoEditorScreen
import com.niklink.d5300.ptp.CameraPhoto
import com.niklink.d5300.ui.FormatFilter
import com.niklink.d5300.ui.GalleryViewModel
import java.util.Locale

private val CanvasDark = Color(0xFF0B0C0E)
private val SurfaceDark = Color(0xFF131519)
private val BorderDark = Color(0xFF252932)
private val NikonAmber = Color(0xFFF5B800)
private val InkLight = Color(0xFFF4F5F7)
private val InkMuted = Color(0xFFA1A9B8)

class MainActivity : ComponentActivity() {
    private val viewModel: GalleryViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(
                    colorScheme = darkColorScheme(
                        primary = NikonAmber,
                        onPrimary = Color(0xFF111317),
                        background = CanvasDark,
                        surface = SurfaceDark,
                        onSurface = InkLight,
                    )
                ) {
                    NikLinkApp(viewModel)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NikLinkApp(viewModel: GalleryViewModel) {
    val state by viewModel.uiState.collectAsState()
    var editingUri by remember { mutableStateOf<Uri?>(null) }
    var showAboutDialog by remember { mutableStateOf(false) }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            editingUri = uri
        }
    }

    val openGalleryEditor = {
        photoPickerLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    if (editingUri != null) {
        PhotoEditorScreen(
            imageUri = editingUri!!,
            onBack = { editingUri = null },
        )
        return
    }

    val filteredPhotos = remember(state.photos, state.formatFilter) {
        state.photos.filter { photo ->
            when (state.formatFilter) {
                FormatFilter.ALL -> true
                FormatFilter.JPEG -> !photo.isRaw
                FormatFilter.NEF -> photo.isRaw
            }
        }
    }

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            containerColor = SurfaceDark,
            title = {
                Text("نیک‌لینک D5300", color = InkLight, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "نسخه 1.1.0 · انتقال دسته‌ای بی‌سیم با کیفیت اصلی و ادیتور هوش مصنوعی آفلاین.",
                        color = InkMuted,
                        fontSize = 13.sp,
                    )
                    HorizontalDivider(color = BorderDark)
                    Text(
                        text = "توسعه‌دهنده: omidsa596",
                        color = NikonAmber,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                    Text(
                        text = "امکانات ویرایشگر: ادیت هوش مصنوعی یک‌کلیکه، HDR، رنگ زنده، سینمایی، غروب گرم، وینتیج و سیاه‌وسفید با ذخیره تمام‌رزولوشن.",
                        color = InkMuted,
                        fontSize = 12.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showAboutDialog = false }) {
                    Text("بستن", color = NikonAmber, fontWeight = FontWeight.Bold)
                }
            },
        )
    }

    Scaffold(
        containerColor = CanvasDark,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "نیک‌لینک D5300",
                            fontWeight = FontWeight.Bold,
                            color = InkLight,
                            fontSize = 17.sp,
                        )
                        Text(
                            text = "by omidsa596",
                            color = InkMuted,
                            fontSize = 10.sp,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = CanvasDark),
                actions = {
                    TextButton(onClick = openGalleryEditor) {
                        Text("ادیت عکس", color = NikonAmber, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    }
                    TextButton(onClick = { showAboutDialog = true }) {
                        Text("درباره", color = InkMuted, fontSize = 12.sp)
                    }
                    TextButton(onClick = { viewModel.connectAndLoadPhotos() }) {
                        Text(
                            text = if (state.isConnected) "بروزرسانی" else "اتصال",
                            color = InkLight,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                        )
                    }
                }
            )
        },
        bottomBar = {
            if (state.selectedHandles.isNotEmpty() || state.transfer.active) {
                Surface(color = SurfaceDark, tonalElevation = 4.dp) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        if (state.transfer.active) {
                            Text(
                                text = "در حال انتقال ${state.transfer.currentFile} (${state.transfer.completedCount}/${state.transfer.totalCount}) · ${String.format(Locale.US, "%.1f", state.transfer.speedMBps)} MB/s",
                                color = InkLight,
                                fontSize = 12.sp,
                            )
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { state.transfer.fileProgress },
                                modifier = Modifier.fillMaxWidth(),
                                color = NikonAmber,
                                trackColor = CanvasDark,
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "${state.selectedHandles.size} عکس انتخاب شده",
                                    color = NikonAmber,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { viewModel.clearSelection() }) {
                                        Text("لغو", color = InkMuted)
                                    }
                                    Button(
                                        onClick = { viewModel.downloadSelectedBatch() },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = NikonAmber,
                                            contentColor = Color(0xFF111317),
                                        ),
                                    ) {
                                        Text("دانلود اصلی", fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            // Quick Edit Banner for last transferred JPEG
            state.lastSavedJpegUri?.let { savedUri ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 8.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1B180F))
                        .border(1.dp, NikonAmber.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "آخرین عکس ذخیره شد",
                            color = NikonAmber,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                        )
                        Text(
                            text = state.lastSavedFilename ?: "آماده ادیت هوشمند",
                            color = InkMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                    }
                    Button(
                        onClick = { editingUri = savedUri },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NikonAmber,
                            contentColor = Color(0xFF111317),
                        ),
                    ) {
                        Text("✨ ادیت", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }

            // فیلتر فرمت‌ها
            if (state.isConnected) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = state.formatFilter == FormatFilter.ALL,
                        onClick = { viewModel.setFilter(FormatFilter.ALL) },
                        label = { Text("همه") },
                    )
                    FilterChip(
                        selected = state.formatFilter == FormatFilter.JPEG,
                        onClick = { viewModel.setFilter(FormatFilter.JPEG) },
                        label = { Text("JPEG") },
                    )
                    FilterChip(
                        selected = state.formatFilter == FormatFilter.NEF,
                        onClick = { viewModel.setFilter(FormatFilter.NEF) },
                        label = { Text("RAW (.NEF)") },
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { viewModel.selectAllByFormat(state.formatFilter) }) {
                        Text("انتخاب همه", color = NikonAmber, fontSize = 12.sp)
                    }
                }
            }

            state.errorMessage?.let { msg ->
                Text(
                    text = msg,
                    color = Color(0xFFF2A2A6),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }

            if (!state.isConnected && !state.isConnecting) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(SurfaceDark)
                            .border(1.dp, BorderDark, RoundedCornerShape(16.dp))
                            .padding(24.dp),
                    ) {
                        Text(
                            text = "اتصال مستقیم به وای‌فای Nikon D5300",
                            color = InkLight,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "ابتدا وای‌فای دوربین را روشن کرده و گوشی را به شبکه Nikon_WU متصل کنید.",
                            color = InkMuted,
                            fontSize = 13.sp,
                        )
                        Spacer(Modifier.height(16.dp))
                        OutlinedTextField(
                            value = state.cameraIp,
                            onValueChange = { viewModel.updateIp(it) },
                            label = { Text("آدرس IP دوربین") },
                            singleLine = true,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = { viewModel.connectAndLoadPhotos() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NikonAmber,
                                contentColor = Color(0xFF111317),
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("اتصال و دریافت لیست عکس‌ها", fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = openGalleryEditor,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("✨ ادیت هوش مصنوعی عکس‌های گالری", color = NikonAmber, fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = "توسعه‌دهنده: omidsa596",
                            color = InkMuted,
                            fontSize = 11.sp,
                        )
                    }
                }
            } else if (state.isConnecting) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = NikonAmber)
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 156.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    items(filteredPhotos, key = { it.handle }) { photo ->
                        PhotoTile(
                            photo = photo,
                            bitmap = state.thumbnails[photo.handle],
                            isSelected = photo.handle in state.selectedHandles,
                            onClick = { viewModel.toggleSelection(photo.handle) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotoTile(
    photo: CameraPhoto,
    bitmap: android.graphics.Bitmap?,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(SurfaceDark)
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) NikonAmber else BorderDark,
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .background(CanvasDark),
            contentAlignment = Alignment.Center,
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = photo.filename,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(photo.formatLabel, color = NikonAmber, fontSize = 13.sp)
            }
        }
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                text = photo.filename,
                color = InkLight,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            Text(
                text = "${photo.formatLabel} · ${String.format(Locale.US, "%.1f", photo.sizeMB)} MB",
                color = InkMuted,
                fontSize = 11.sp,
            )
        }
    }
}
