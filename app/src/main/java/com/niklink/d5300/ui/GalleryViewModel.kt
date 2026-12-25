package com.niklink.d5300.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.niklink.d5300.ptp.CameraPhoto
import com.niklink.d5300.ptp.PtpIpClient
import com.niklink.d5300.wifi.NikonWifiBinder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class FormatFilter { ALL, JPEG, NEF }

data class TransferState(
    val active: Boolean = false,
    val currentFile: String = "",
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val fileProgress: Float = 0f,
    val speedMBps: Double = 0.0,
)

data class NikLinkUiState(
    val isConnecting: Boolean = false,
    val isConnected: Boolean = false,
    val errorMessage: String? = null,
    val photos: List<CameraPhoto> = emptyList(),
    val thumbnails: Map<Int, Bitmap> = emptyMap(),
    val selectedHandles: Set<Int> = emptySet(),
    val formatFilter: FormatFilter = FormatFilter.ALL,
    val transfer: TransferState = TransferState(),
    val cameraIp: String = "192.168.1.1",
    val lastSavedJpegUri: Uri? = null,
    val lastSavedFilename: String? = null,
)

class GalleryViewModel(app: Application) : AndroidViewModel(app) {

    private val _uiState = MutableStateFlow(NikLinkUiState())
    val uiState: StateFlow<NikLinkUiState> = _uiState.asStateFlow()

    private var client: PtpIpClient? = null

    fun updateIp(ip: String) {
        _uiState.update { it.copy(cameraIp = ip.trim()) }
    }

    fun connectAndLoadPhotos() {
        viewModelScope.launch {
            _uiState.update { it.copy(isConnecting = true, errorMessage = null) }
            try {
                val wifiNet = NikonWifiBinder.findActiveWifiNetwork(getApplication())
                val ptp = PtpIpClient(
                    host = _uiState.value.cameraIp,
                    wifiNetwork = wifiNet,
                )
                ptp.connect()
                client = ptp

                val list = ptp.listPhotos()
                _uiState.update {
                    it.copy(
                        isConnecting = false,
                        isConnected = true,
                        photos = list,
                        selectedHandles = emptySet(),
                    )
                }

                // بارگذاری تدریجی پیش‌نمایش‌ها (Thumbnails)
                for (photo in list) {
                    runCatching {
                        val bytes = ptp.getThumbnail(photo.handle)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }.onSuccess { bmp ->
                        if (bmp != null) {
                            _uiState.update { s ->
                                s.copy(thumbnails = s.thumbnails + (photo.handle to bmp))
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isConnecting = false,
                        isConnected = false,
                        errorMessage = "اتصال برقرار نشد: ${e.message}",
                    )
                }
            }
        }
    }

    fun setFilter(filter: FormatFilter) {
        _uiState.update { it.copy(formatFilter = filter) }
    }

    fun toggleSelection(handle: Int) {
        _uiState.update { state ->
            val next = state.selectedHandles.toMutableSet()
            if (!next.add(handle)) next.remove(handle)
            state.copy(selectedHandles = next)
        }
    }

    fun selectAllByFormat(format: FormatFilter) {
        _uiState.update { state ->
            val matches = state.photos.filter {
                when (format) {
                    FormatFilter.ALL -> true
                    FormatFilter.JPEG -> !it.isRaw
                    FormatFilter.NEF -> it.isRaw
                }
            }
            state.copy(selectedHandles = matches.map { it.handle }.toSet())
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedHandles = emptySet()) }
    }

    fun downloadSelectedBatch() {
        val activeClient = client ?: return
        val targets = _uiState.value.photos.filter { it.handle in _uiState.value.selectedHandles }
        if (targets.isEmpty()) return

        viewModelScope.launch {
            var completed = 0
            var latestJpegUri: Uri? = _uiState.value.lastSavedJpegUri
            var latestJpegName: String? = _uiState.value.lastSavedFilename
            _uiState.update {
                it.copy(
                    transfer = TransferState(
                        active = true,
                        totalCount = targets.size,
                        completedCount = 0,
                        currentFile = targets.first().filename,
                    )
                )
            }

            for (photo in targets) {
                val startTime = System.currentTimeMillis()
                try {
                    val savedUri = activeClient.downloadToGallery(
                        context = getApplication(),
                        photo = photo,
                    ) { read, total ->
                        val elapsedSec = ((System.currentTimeMillis() - startTime) / 1000.0).coerceAtLeast(0.1)
                        val speed = (read / (1024.0 * 1024.0)) / elapsedSec
                        val progress = if (total > 0) (read.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                        _uiState.update { s ->
                            s.copy(
                                transfer = s.transfer.copy(
                                    currentFile = photo.filename,
                                    fileProgress = progress,
                                    speedMBps = speed,
                                )
                            )
                        }
                    }
                    if (savedUri != null) {
                        completed++
                        if (!photo.isRaw) {
                            latestJpegUri = savedUri
                            latestJpegName = photo.filename
                        }
                    }
                    _uiState.update { s ->
                        s.copy(
                            transfer = s.transfer.copy(
                                completedCount = completed,
                                fileProgress = 1f,
                            ),
                            lastSavedJpegUri = latestJpegUri,
                            lastSavedFilename = latestJpegName,
                        )
                    }
                } catch (e: Exception) {
                    _uiState.update {
                        it.copy(errorMessage = "خطا در دانلود ${photo.filename}: ${e.message}")
                    }
                }
            }

            _uiState.update {
                it.copy(
                    transfer = it.transfer.copy(active = false),
                    selectedHandles = emptySet(),
                )
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        client?.disconnect()
    }
}
