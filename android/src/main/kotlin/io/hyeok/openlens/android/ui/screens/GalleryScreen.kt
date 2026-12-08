package io.hyeok.openlens.android.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.hyeok.openlens.android.ui.components.IosActionRow
import io.hyeok.openlens.android.ui.components.IosGroupedSection
import io.hyeok.openlens.android.ui.theme.LocalOpenLensColors
import java.io.File

@Composable
fun GalleryScreen(
    snapshotFiles: List<File>,
    glassesMediaCountLabel: String,
    onAskAboutSnapshot: (File) -> Unit,
    onRefreshMediaCount: () -> Unit,
) {
    val c = LocalOpenLensColors.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        IosGroupedSection(
            header = "안경 내장 미디어 (Wi-Fi P2P 동기화 예정)",
            footer = "앞 버튼 촬영본(8MP 사진·MP4)과 뒤 버튼 2초 WAV 녹음 파일은 P4 단계에서 Wi-Fi P2P로 일괄 내려받기 및 Gemini 요약으로 연결됩니다."
        ) {
            IosActionRow(
                title = "안경 저장 파일 상태",
                subtitle = glassesMediaCountLabel,
                trailingValue = "새로고침",
                trailingColor = c.tintBlue,
                onClick = onRefreshMediaCount
            )
        }

        IosGroupedSection(header = "BLE 캡처 스냅샷 (${snapshotFiles.size}장)") {
            if (snapshotFiles.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("캡처된 스냅샷이 없습니다", style = MaterialTheme.typography.titleMedium, color = c.labelPrimary)
                    Text(
                        "AI 버튼 2회 또는 라이브 탭의 단발 스냅샷으로 찍힌 사진이 여기 모입니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.labelSecondary
                    )
                }
            } else {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    snapshotFiles.chunked(3).forEach { rowFiles ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowFiles.forEach { file ->
                                SnapshotGridTile(
                                    file = file,
                                    onClick = { onAskAboutSnapshot(file) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            repeat(3 - rowFiles.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(92.dp))
    }
}

@Composable
private fun SnapshotGridTile(
    file: File,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalOpenLensColors.current
    val bmp = remember(file.absolutePath) {
        runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
    }
    Box(
        modifier = modifier
            .aspectRatio(4f / 3f)
            .clip(RoundedCornerShape(10.dp))
            .background(c.pillBackground)
            .border(0.5.dp, c.separator, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = file.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                text = "${file.length() / 1024}KB",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = c.labelSecondary
            )
        }
    }
}
