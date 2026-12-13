package io.hyeok.openlens.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.hyeok.openlens.R
import io.hyeok.openlens.android.ui.icons.OpenLensIcons
import io.hyeok.openlens.android.ui.theme.LocalOpenLensColors

const val OPENLENS_GITHUB_URL = "https://github.com/hyeok-yoo/openlens-glasses"

/**
 * Understated, dismissible bottom sheet asking users to star the open-source GitHub repository.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitHubStarSheet(
    onOpenGitHub: () -> Unit,
    onLater: () -> Unit,
    onNeverShowAgain: () -> Unit,
) {
    val c = LocalOpenLensColors.current
    ModalBottomSheet(
        onDismissRequest = onLater,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.cardSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.tintOrangeSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = OpenLensIcons.Star,
                    contentDescription = null,
                    tint = c.tintOrange,
                    modifier = Modifier.size(26.dp),
                )
            }

            Text(
                text = stringResource(R.string.star_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = c.labelPrimary,
                textAlign = TextAlign.Center,
            )

            Text(
                text = stringResource(R.string.star_sheet_body),
                style = MaterialTheme.typography.bodyMedium,
                color = c.labelSecondary,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(4.dp))

            PrimaryButton(
                text = stringResource(R.string.star_sheet_cta),
                leadingIcon = OpenLensIcons.Star,
                onClick = onOpenGitHub,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.star_sheet_later),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = c.labelSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onLater)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
                Text(
                    text = stringResource(R.string.star_sheet_never),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = c.labelTertiary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onNeverShowAgain)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}
