package io.hyeok.openlens.android.service

import io.hyeok.openlens.android.ble.ScannedGlass
import io.hyeok.openlens.android.data.TimelineEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class AppSessionUiState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val deviceMac: String = "",
    val deviceName: String = "",
    val batteryPercent: Int? = null,
    val isCharging: Boolean = false,
    val isActive: Boolean = false,
    val isTranslateMode: Boolean = false,
    val isLiveVisionOn: Boolean = false,
    val isQuietMode: Boolean = false,
    val wakeWordEnabled: Boolean = true,
    val statusLine: String = "안경이 켜지면 자동으로 연결됩니다",
    val authStatusText: String = "미확인",
    val lastUserTranscript: String = "",
    val lastAssistantTranscript: String = "",
    val lastSnapshotInfo: String? = null,
    val glassesMediaCountLabel: String = "연결 후 조회",
    val scannedDevices: List<ScannedGlass> = emptyList(),
    val isScanning: Boolean = false,
    val timelineEntries: List<TimelineEntry> = emptyList(),
    val snapshotFiles: List<File> = emptyList(),
)

/**
 * Process-wide observable state bridge between GlassSessionService (native core)
 * and Jetpack Compose UI. Zero raw PCM/Opus buffers ever cross into UI state.
 */
object SessionStateHolder {
    private val _state = MutableStateFlow(AppSessionUiState())
    val state: StateFlow<AppSessionUiState> = _state.asStateFlow()

    fun update(transform: (AppSessionUiState) -> AppSessionUiState) {
        _state.value = transform(_state.value)
    }
}
