package io.voxbunny.chatterbox.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.ConsoleBorder
import com.example.ui.theme.ConsoleSurface
import com.example.ui.theme.ConsoleSurfaceHigh
import com.example.ui.theme.MarmaladeAmber
import com.example.ui.theme.MarmaladeAmberContainer
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonCyanContainer
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TelemetryEmerald
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import io.voxbunny.chatterbox.audio.PlaybackState

@Composable
fun WaveformOutputPane(
    waveformPeaks: List<Float>,
    hasAudio: Boolean,
    playbackState: PlaybackState,
    durationSec: Float,
    masteringApplied: Boolean,
    lastExportMessage: String?,
    onTogglePlayPause: () -> Unit,
    onSeek: (Float) -> Unit,
    onExportWav: () -> Unit,
    onShareWav: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = ConsoleSurface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, ConsoleBorder),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.GraphicEq,
                        contentDescription = null,
                        tint = MarmaladeAmber,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.output_waveform_header),
                        style = MaterialTheme.typography.labelMedium,
                        color = TextPrimary,
                    )
                }
                if (hasAudio) {
                    Text(
                        text = if (masteringApplied) "MASTERED • %.2fs".format(durationSec) else "RAW • %.2fs".format(durationSec),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (masteringApplied) MarmaladeAmber else TextSecondary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (!hasAudio) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .background(ObsidianBg, RoundedCornerShape(8.dp))
                        .border(1.dp, ConsoleBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.empty_waveform_tip),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalIconButton(
                        onClick = onTogglePlayPause,
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MarmaladeAmberContainer,
                            contentColor = MarmaladeAmber,
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("play_pause_button"),
                    ) {
                        Icon(
                            imageVector = if (playbackState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = stringResource(
                                if (playbackState.isPlaying) R.string.pause_content_desc else R.string.play_content_desc
                            ),
                        )
                    }

                    HighDpiWaveformCanvas(
                        peaks = waveformPeaks,
                        progress = playbackState.progress,
                        onSeek = onSeek,
                        modifier = Modifier
                            .weight(1f)
                            .height(56.dp)
                            .background(ObsidianBg, RoundedCornerShape(8.dp))
                            .border(1.dp, ConsoleBorder, RoundedCornerShape(8.dp))
                            .padding(horizontal = 6.dp, vertical = 6.dp)
                            .testTag("waveform_canvas"),
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onExportWav,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MarmaladeAmber.copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MarmaladeAmber),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("export_wav_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.export_wav_btn),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    OutlinedButton(
                        onClick = onShareWav,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.5f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = NeonCyan),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("share_wav_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Share,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.share_wav_btn),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                if (!lastExportMessage.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = lastExportMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = TelemetryEmerald,
                    )
                }
            }
        }
    }
}

@Composable
private fun HighDpiWaveformCanvas(
    peaks: List<Float>,
    progress: Float,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier.pointerInput(peaks) {
            detectTapGestures { offset ->
                if (size.width > 0) {
                    onSeek((offset.x / size.width.toFloat()).coerceIn(0f, 1f))
                }
            }
        },
    ) {
        if (peaks.isEmpty()) return@Canvas
        val w = size.width
        val h = size.height
        val count = peaks.size
        val slotW = w / count.toFloat()
        val barW = (slotW * 0.62f).coerceAtLeast(1.5f)
        val midY = h / 2f
        val playX = w * progress.coerceIn(0f, 1f)

        // Subtle center zero-crossing line
        drawLine(
            color = ConsoleBorder,
            start = Offset(0f, midY),
            end = Offset(w, midY),
            strokeWidth = 1f,
        )

        peaks.forEachIndexed { idx, amp ->
            val x = idx * slotW + (slotW - barW) / 2f
            val barH = (h * 0.90f * amp).coerceAtLeast(3f)
            val color = if (x <= playX) NeonCyan else ConsoleSurfaceHigh.copy(alpha = 0.95f)
            drawRoundRect(
                color = color,
                topLeft = Offset(x, midY - barH / 2f),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(2f, 2f),
            )
        }

        // Playhead needle
        drawLine(
            color = MarmaladeAmber,
            start = Offset(playX, 0f),
            end = Offset(playX, h),
            strokeWidth = 2.dp.toPx(),
        )
    }
}

@Composable
fun SiliconConsoleOutputPane(
    outputText: String,
    isStreaming: Boolean,
    tokensPerSec: Float,
    ttftMs: Long,
    onCopy: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "cursor_blink")
    val cursorAlpha by infiniteTransition.animateFloat(
        initialValue = 0.2f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(450), RepeatMode.Reverse),
        label = "cursor_alpha",
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = ConsoleSurface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, ConsoleBorder),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Terminal,
                        contentDescription = null,
                        tint = NeonCyan,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.output_console_header),
                        style = MaterialTheme.typography.labelMedium,
                        color = TextPrimary,
                    )
                }
                if (tokensPerSec > 0f || ttftMs > 0L) {
                    Text(
                        text = "%.1f tok/s • TTFT %dms".format(tokensPerSec, ttftMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = NeonCyan,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 110.dp, max = 260.dp)
                    .background(ObsidianBg, RoundedCornerShape(8.dp))
                    .border(1.dp, ConsoleBorder, RoundedCornerShape(8.dp))
                    .padding(10.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag("silicon_console_output"),
            ) {
                if (outputText.isEmpty() && !isStreaming) {
                    Text(
                        text = stringResource(R.string.empty_console_tip),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                    )
                } else {
                    val display = if (isStreaming && cursorAlpha > 0.5f) "${outputText}█" else outputText
                    Text(
                        text = display,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary,
                    )
                }
            }

            if (outputText.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onCopy,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.5f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = NeonCyan),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("copy_output_button"),
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.copy_output_btn), style = MaterialTheme.typography.labelLarge)
                    }

                    OutlinedButton(
                        onClick = onClear,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, ConsoleBorder),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("clear_output_button"),
                    ) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.clear_output_btn), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}
