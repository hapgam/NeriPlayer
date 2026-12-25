package moe.ouom.neriplayer.ui.screen.tab.explore

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreRecognitionState
import moe.ouom.neriplayer.ui.viewmodel.tab.RecognitionPhase

/**
 * 搜索框下方的识曲状态条：识别进行中、成功、失败都原地可见。
 * 识别完成不会自动弹结果层；点这里才打开结果 / 重试弹层。
 */
@Composable
internal fun ExploreRecognitionStatus(
    state: ExploreRecognitionState,
    onOpenResults: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state.phase == RecognitionPhase.Idle) return
    val success = state.phase == RecognitionPhase.Done && state.songs.isNotEmpty()
    val failure = state.phase == RecognitionPhase.Done && !success
    val colors = MaterialTheme.colorScheme
    val containerColor = when {
        state.inProgress -> colors.surfaceContainerHigh
        success -> colors.secondaryContainer
        else -> colors.errorContainer
    }
    val contentColor = when {
        state.inProgress -> colors.onSurface
        success -> colors.onSecondaryContainer
        else -> colors.onErrorContainer
    }
    val statusText = when {
        state.inProgress -> stringResource(CoreCommonR.string.explore_recognition_listening)
        success -> {
            val first = state.songs.first()
            if (state.songs.size > 1) {
                stringResource(
                    CoreCommonR.string.explore_recognition_status_success_more,
                    first.name,
                    first.artist,
                    state.songs.size
                )
            } else {
                stringResource(
                    CoreCommonR.string.explore_recognition_status_success,
                    first.name,
                    first.artist
                )
            }
        }
        else -> state.error?.takeIf { it.isNotBlank() }
            ?: stringResource(CoreCommonR.string.explore_recognition_no_result)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(containerColor)
            .clickable(enabled = state.phase == RecognitionPhase.Done) { onOpenResults() }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.inProgress) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = contentColor
            )
        } else {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (success) colors.primary else colors.error)
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = statusText,
            style = MaterialTheme.typography.bodySmall,
            color = contentColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!state.inProgress) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(CoreCommonR.string.explore_recognition_status_open),
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
            )
        }
    }
}
