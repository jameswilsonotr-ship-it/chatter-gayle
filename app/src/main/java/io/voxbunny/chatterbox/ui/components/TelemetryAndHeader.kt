package io.voxbunny.chatterbox.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import com.example.ui.theme.TelemetryCritical
import com.example.ui.theme.TelemetryEmerald
import com.example.ui.theme.TelemetryWarn
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import io.voxbunny.chatterbox.data.HardwareAccelerator
import io.voxbunny.chatterbox.engine.HardwareTelemetrySnapshot
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun VoxStudioTopHeader(
    socModel: String,
    hasHfToken: Boolean,
    showHfTokenBar: Boolean,
    onToggleHfTokenBar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            GeometricPrismEmblem(modifier = Modifier.size(34.dp))
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = stringResource(R.string.studio_wordmark),
                    style = MaterialTheme.typography.titleLarge,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${stringResource(R.string.studio_subtitle)} • ${socModel.uppercase()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        IconButton(
            onClick = onToggleHfTokenBar,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("hf_token_toggle_button"),
        ) {
            Icon(
                imageVector = if (hasHfToken || showHfTokenBar) Icons.Filled.Key else Icons.Outlined.Key,
                contentDescription = stringResource(R.string.hf_token_content_desc),
                tint = when {
                    hasHfToken -> MarmaladeAmber
                    showHfTokenBar -> NeonCyan
                    else -> TextSecondary
                },
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun GeometricPrismEmblem(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h / 2f
        val r = minOf(w, h) * 0.45f

        val hex = Path().apply {
            for (i in 0 until 6) {
                val angle = (PI / 3.0 * i - PI / 2.0)
                val x = cx + (r * cos(angle)).toFloat()
                val y = cy + (r * sin(angle)).toFloat()
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }

        drawPath(
            path = hex,
            color = ConsoleSurfaceHigh,
        )
        drawPath(
            path = hex,
            brush = Brush.linearGradient(
                colors = listOf(NeonCyan, MarmaladeAmber),
                start = Offset(0f, 0f),
                end = Offset(w, h),
            ),
            style = Stroke(width = 2.dp.toPx()),
        )

        val bars = listOf(0.28f, 0.56f, 0.80f, 0.52f, 0.70f, 0.36f)
        val barSpacing = (r * 1.15f) / bars.size
        val startX = cx - ((bars.size - 1) * barSpacing) / 2f
        bars.forEachIndexed { idx, amp ->
            val x = startX + idx * barSpacing
            val halfH = r * 0.48f * amp
            val color = if (idx < 3) NeonCyan else MarmaladeAmber
            drawLine(
                color = color,
                start = Offset(x, cy - halfH),
                end = Offset(x, cy + halfH),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
fun HardwareStatusPill(
    accelerator: HardwareAccelerator,
    modifier: Modifier = Modifier,
) {
    val bgColor by animateColorAsState(
        targetValue = when (accelerator) {
            HardwareAccelerator.TENSOR_G6_NPU -> NeonCyanContainer
            HardwareAccelerator.CPU_XNNPACK -> MarmaladeAmberContainer
            HardwareAccelerator.ONNX_CPU_SIMD -> MarmaladeAmberContainer
            HardwareAccelerator.IDLE -> ConsoleSurfaceHigh
        },
        label = "pill_bg",
    )
    val contentColor by animateColorAsState(
        targetValue = when (accelerator) {
            HardwareAccelerator.TENSOR_G6_NPU -> NeonCyan
            HardwareAccelerator.CPU_XNNPACK -> MarmaladeAmber
            HardwareAccelerator.ONNX_CPU_SIMD -> MarmaladeAmber
            HardwareAccelerator.IDLE -> TextSecondary
        },
        label = "pill_fg",
    )

    Surface(
        modifier = modifier.testTag("hardware_status_pill"),
        color = bgColor,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, contentColor.copy(alpha = 0.45f)),
    ) {
        Text(
            text = accelerator.badge,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = contentColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
        )
    }
}

@Composable
fun BbsAnsiTelemetryStrip(
    progressFraction: Float,
    accelerator: HardwareAccelerator,
    rateLabel: String,
    telemetry: HardwareTelemetrySnapshot?,
    statusLog: String,
    isError: Boolean,
    modifier: Modifier = Modifier,
) {
    val slots = 10
    val filled = (progressFraction.coerceIn(0f, 1f) * slots).roundToInt().coerceIn(0, slots)
    val ansiBar = "[" + "■".repeat(filled) + "□".repeat(slots - filled) + "]"
    val pct = (progressFraction.coerceIn(0f, 1f) * 100f).roundToInt()

    val thermalLabel = telemetry?.thermalStatusLabel ?: "NONE"
    val thermalColor = when (telemetry?.thermalSeverity ?: 0) {
        0 -> TelemetryEmerald
        1 -> NeonCyan
        2 -> TelemetryWarn
        else -> TelemetryCritical
    }
    val ramMb = telemetry?.totalRamMb ?: 0

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(ObsidianBg, RoundedCornerShape(8.dp))
            .border(
                width = 1.dp,
                color = if (isError) TelemetryCritical.copy(alpha = 0.65f) else ConsoleBorder,
                shape = RoundedCornerShape(8.dp),
            )
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("bbs_telemetry_strip"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "$ansiBar %3d%%".format(pct),
                style = MaterialTheme.typography.labelMedium,
                color = if (accelerator == HardwareAccelerator.TENSOR_G6_NPU) NeonCyan else MarmaladeAmber,
                fontWeight = FontWeight.Bold,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = rateLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = NeonCyan,
                )
                Text(
                    text = "RAM:${ramMb}M",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                )
                Text(
                    text = "THRM:$thermalLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = thermalColor,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "> $statusLog",
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) TelemetryCritical else TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
