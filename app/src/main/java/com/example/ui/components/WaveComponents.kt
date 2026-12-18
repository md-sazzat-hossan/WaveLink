package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellWifi
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.network.LocalNetworkInfo
import com.example.network.NetworkMode
import com.example.ui.theme.OnlineGreen
import com.example.ui.theme.WalkieAmber
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun PeerAvatar(
    name: String,
    avatarHue: Int,
    isOnline: Boolean,
    isZoneGroup: Boolean = false,
    size: Dp = 48.dp,
    modifier: Modifier = Modifier
) {
    val baseColor = Color.hsl(
        hue = (avatarHue % 360).toFloat().coerceIn(0f, 359f),
        saturation = 0.65f,
        lightness = 0.42f
    )
    val accentColor = Color.hsl(
        hue = ((avatarHue + 35) % 360).toFloat().coerceIn(0f, 359f),
        saturation = 0.72f,
        lightness = 0.52f
    )
    val initials = name.trim()
        .split(" ")
        .filter { it.isNotBlank() }
        .take(2)
        .joinToString("") { it.first().uppercaseChar().toString() }
        .ifBlank { "WL" }

    Box(modifier = modifier.size(size)) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(baseColor, accentColor))),
            contentAlignment = Alignment.Center
        ) {
            if (isZoneGroup) {
                Icon(
                    imageVector = Icons.Filled.Groups,
                    contentDescription = "Zone group",
                    tint = Color.White,
                    modifier = Modifier.size(size * 0.52f)
                )
            } else {
                Text(
                    text = initials,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = (size.value * 0.36f).sp
                )
            }
        }
        if (isOnline) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(size * 0.28f)
                    .clip(CircleShape)
                    .background(OnlineGreen)
                    .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
            )
        }
    }
}

@Composable
fun NetworkStatusChip(
    networkInfo: LocalNetworkInfo,
    modifier: Modifier = Modifier
) {
    val (bgColor, fgColor, icon, text) = when (networkInfo.mode) {
        NetworkMode.HOTSPOT -> Quad(
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
            Icons.Filled.CellWifi,
            "Hotspot Zone"
        )
        NetworkMode.WIFI -> Quad(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            Icons.Filled.Wifi,
            "Wi-Fi Zone"
        )
        NetworkMode.NONE -> Quad(
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
            Icons.Filled.WifiOff,
            "No Wi-Fi / Hotspot"
        )
    }

    Surface(
        color = bgColor,
        contentColor = fgColor,
        shape = RoundedCornerShape(50),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = text,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
fun RadarSweepCanvas(
    isActive: Boolean,
    peerCount: Int,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "radar")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "radar_pulse"
    )
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val outline = MaterialTheme.colorScheme.outline

    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val maxRadius = size.minDimension / 2f * 0.92f

        // Static concentric rings
        listOf(0.33f, 0.66f, 1.0f).forEach { factor ->
            drawCircle(
                color = outline.copy(alpha = 0.35f),
                radius = maxRadius * factor,
                center = center,
                style = Stroke(width = 1.5.dp.toPx())
            )
        }

        if (isActive) {
            val wave1 = pulse
            val wave2 = (pulse + 0.5f) % 1f
            listOf(wave1, wave2).forEach { w ->
                drawCircle(
                    color = primary.copy(alpha = (1f - w) * 0.5f),
                    radius = maxRadius * w,
                    center = center,
                    style = Stroke(width = 2.5.dp.toPx())
                )
            }
        }

        // Center beacon dot
        drawCircle(
            color = if (isActive) primary else outline,
            radius = 7.dp.toPx(),
            center = center
        )

        // Subtle peer blips around rings
        val visibleBlips = peerCount.coerceAtMost(8)
        for (i in 0 until visibleBlips) {
            val angle = (i * (2.0 * PI / visibleBlips.coerceAtLeast(1))) - PI / 4.0
            val dist = maxRadius * (0.45f + (i % 3) * 0.2f)
            val bx = center.x + (kotlin.math.cos(angle) * dist).toFloat()
            val by = center.y + (kotlin.math.sin(angle) * dist).toFloat()
            drawCircle(
                color = secondary,
                radius = 5.dp.toPx(),
                center = Offset(bx, by)
            )
        }
    }
}

@Composable
fun LiveWaveformMeter(
    amplitude: Float,
    isTransmitting: Boolean,
    isReceiving: Boolean,
    modifier: Modifier = Modifier
) {
    val smoothAmp by animateFloatAsState(
        targetValue = amplitude.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 80),
        label = "amp"
    )
    val transition = rememberInfiniteTransition(label = "wave_idle")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "phase"
    )

    val barColor = when {
        isTransmitting -> WalkieAmber
        isReceiving -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp)
    ) {
        val barCount = 26
        val spacing = size.width / (barCount * 1.6f)
        val barWidth = (size.width - spacing * (barCount - 1)) / barCount
        val midY = size.height / 2f

        for (i in 0 until barCount) {
            val centerFactor = 1f - (kotlin.math.abs(i - barCount / 2f) / (barCount / 2f))
            val waveOffset = (sin(phase + i * 0.45f) * 0.5f + 0.5f)
            val activeLevel = if (isTransmitting || isReceiving) {
                (0.16f + smoothAmp * 0.84f * (0.4f + 0.6f * waveOffset)) * (0.45f + 0.55f * centerFactor)
            } else {
                0.10f + 0.06f * waveOffset * centerFactor
            }
            val barHeight = (size.height * activeLevel).coerceIn(6.dp.toPx(), size.height)
            val left = i * (barWidth + spacing)
            drawRoundRect(
                color = barColor.copy(alpha = if (isTransmitting || isReceiving) 0.95f else 0.45f),
                topLeft = Offset(left, midY - barHeight / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}
