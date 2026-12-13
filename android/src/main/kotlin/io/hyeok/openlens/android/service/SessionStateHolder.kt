package io.hyeok.openlens.android.service

import io.hyeok.openlens.android.ble.ScannedGlass
import io.hyeok.openlens.android.data.OpenLensMediaItem
import io.hyeok.openlens.android.data.TimelineEntry
import io.hyeok.openlens.android.data.TimelineSessionSummary
import io.hyeok.openlens.android.network.MediaSyncProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class LiveChatTurn(
    val id: String,
    val userText: String,
    val assistantText: String,
    val snapshotPath: String? = null,
    val toolBadges: List<String> = emptyList(),
)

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
    val gateUnlocked: Boolean = false,
    val needsUnlockGuide: Boolean = false,
    val statusLine: String = "",
    val authStatusText: String = "",
    val currentSessionId: String = "",
    val currentSessionTurns: List<LiveChatTurn> = emptyList(),
    val lastUserTranscript: String = "",
    val lastAssistantTranscript: String = "",
    val lastSnapshotInfo: String? = null,
    val glassesMediaCountLabel: String = "",
    /** Whether the glasses are an A2DP output right now; `null` until first checked. */
    val audioLinkConnected: Boolean? = null,
    val scannedDevices: List<ScannedGlass> = emptyList(),
    val isScanning: Boolean = false,
    val timelineEntries: List<TimelineEntry> = emptyList(),
    val timelineSessions: List<TimelineSessionSummary> = emptyList(),
    val snapshotFiles: List<File> = emptyList(),
    val galleryMedia: List<OpenLensMediaItem> = emptyList(),
    val mediaSyncProgress: MediaSyncProgress = MediaSyncProgress(),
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
