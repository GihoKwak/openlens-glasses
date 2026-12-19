package io.hyeok.openlens.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.hyeok.openlens.BuildConfig
import io.hyeok.openlens.R
import io.hyeok.openlens.android.ui.theme.LocalOpenLensColors
import io.hyeok.openlens.android.update.ReleaseInfo
import java.util.Locale

data class UpdateDialogUiState(
    val release: ReleaseInfo,
    val isDownloading: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val needsInstallPermission: Boolean = false,
    val errorMessage: String? = null,
    val isPersonalBuild: Boolean = false,
)

@Composable
fun UpdateAvailableDialog(
    state: UpdateDialogUiState,
    onDownloadAndInstall: () -> Unit,
    onOpenInstallPermission: () -> Unit,
    onOpenReleasePage: () -> Unit,
    onSkipVersion: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalOpenLensColors.current
    val sizeText = formatBytes(state.release.apkSizeBytes)

    AlertDialog(
        onDismissRequest = { if (!state.isDownloading) onDismiss() },
        title = {
            Text(
                text = stringResource(R.string.update_dialog_title, state.release.tagName),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val meta = if (sizeText != null) {
                    "v${BuildConfig.VERSION_NAME} → ${state.release.tagName} · $sizeText"
                } else {
                    "v${BuildConfig.VERSION_NAME} → ${state.release.tagName}"
                }
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = c.tintBlue,
                )

                if (state.isPersonalBuild) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.tintOrangeSoft)
                            .padding(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.update_personal_build_warn),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.tintOrange,
                        )
                    }
                }

                if (state.release.notes.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.groupedBackground)
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                    ) {
                        Text(
                            text = state.release.notes,
                            style = MaterialTheme.typography.bodySmall,
                            color = c.labelPrimary,
                        )
                    }
                }

                if (state.isDownloading) {
                    val fraction = if (state.totalBytes > 0L) {
                        (state.downloadedBytes.toFloat() / state.totalBytes.toFloat()).coerceIn(0f, 1f)
                    } else {
                        null
                    }
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth(),
                            color = c.tintBlue,
                        )
                        val pct = (fraction * 100).toInt()
                        val dl = formatBytes(state.downloadedBytes).orEmpty()
                        val tot = formatBytes(state.totalBytes).orEmpty()
                        Text(
                            text = stringResource(R.string.update_downloading_progress, pct, dl, tot),
                            style = MaterialTheme.typography.labelSmall,
                            color = c.labelSecondary,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = c.tintBlue,
                        )
                        Text(
                            text = stringResource(R.string.update_downloading),
                            style = MaterialTheme.typography.labelSmall,
                            color = c.labelSecondary,
                        )
                    }
                }

                if (state.needsInstallPermission) {
                    Text(
                        text = stringResource(R.string.update_need_install_perm),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.tintOrange,
                    )
                }

                state.errorMessage?.let { err ->
                    Text(
                        text = stringResource(R.string.update_error_fmt, err),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.tintRed,
                    )
                }
            }
        },
        confirmButton = {
            when {
                state.isDownloading -> {
                    TextButton(onClick = {}, enabled = false) {
                        Text(stringResource(R.string.update_downloading))
                    }
                }
                state.needsInstallPermission -> {
                    TextButton(onClick = onOpenInstallPermission) {
                        Text(stringResource(R.string.update_allow_install))
                    }
                }
                else -> {
                    TextButton(onClick = onDownloadAndInstall) {
                        Text(
                            stringResource(
                                if (state.errorMessage != null) R.string.update_retry else R.string.update_download_install
                            )
                        )
                    }
                }
            }
        },
        dismissButton = {
            if (!state.isDownloading) {
                if (state.errorMessage != null) {
                    TextButton(onClick = onOpenReleasePage) {
                        Text(stringResource(R.string.update_open_github))
                    }
                } else {
                    TextButton(onClick = onSkipVersion) {
                        Text(stringResource(R.string.update_skip_version))
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.action_later))
                }
            }
        },
    )
}

private fun formatBytes(bytes: Long): String? {
    if (bytes <= 0L) return null
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) {
        String.format(Locale.US, "%.1f MB", mb)
    } else {
        String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    }
}
