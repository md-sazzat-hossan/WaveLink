package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.LiveWaveformMeter
import com.example.ui.theme.MonoMetricStyle
import com.example.ui.theme.WalkieAmber
import com.example.ui.viewmodel.WaveLinkUiState

@Composable
fun WalkieScreen(
    uiState: WaveLinkUiState,
    hasMicPermission: Boolean,
    onRequestMicPermission: () -> Unit,
    onSelectTarget: (String?) -> Unit,
    onStartPtt: () -> Unit,
    onStopPtt: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    var isLatched by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            if (isLatched) {
                isLatched = false
                onStopPtt()
            }
        }
    }

    val isTx = uiState.isPttTransmitting
    val isRx = uiState.incomingPttSpeaker != null && !isTx
    val activeAmplitude = if (isTx) uiState.txAmplitude else uiState.rxAmplitude

    val targetLabel = remember(uiState.selectedWalkieTargetId, uiState.onlinePeers) {
        val id = uiState.selectedWalkieTargetId
        if (id == null) {
            "CH 01 • All Zone (${uiState.onlinePeers.size} peers)"
        } else {
            val peer = uiState.onlinePeers.firstOrNull { it.id == id }
            "DIRECT • ${peer?.name ?: "Peer"}"
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "ptt_ring")
    val ringScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.18f,
        animationSpec = infiniteRepeatable(
            animation = tween(750),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ring_scale"
    )

    val buttonOuterColor by animateColorAsState(
        targetValue = when {
            isTx -> WalkieAmber
            isRx -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.surfaceVariant
        },
        label = "ptt_color"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Top header & channel chips
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Walkie-Talkie",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = targetLabel,
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = when {
                        isTx -> WalkieAmber.copy(alpha = 0.2f)
                        isRx -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = when {
                                isTx -> Icons.Filled.GraphicEq
                                isRx -> Icons.Filled.VolumeUp
                                else -> Icons.Filled.Radio
                            },
                            contentDescription = null,
                            tint = when {
                                isTx -> WalkieAmber
                                isRx -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = when {
                                isTx -> stringResource(R.string.ptt_transmitting)
                                isRx -> stringResource(R.string.ptt_receiving)
                                else -> stringResource(R.string.ptt_listening)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Target channel selector
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                item {
                    FilterChip(
                        selected = uiState.selectedWalkieTargetId == null,
                        onClick = { onSelectTarget(null) },
                        label = { Text("CH 01 • All Zone") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier.testTag("walkie_channel_all")
                    )
                }
                items(uiState.onlinePeers, key = { it.id }) { peer ->
                    FilterChip(
                        selected = uiState.selectedWalkieTargetId == peer.id,
                        onClick = { onSelectTarget(peer.id) },
                        label = { Text(peer.name) },
                        modifier = Modifier.testTag("walkie_channel_${peer.id}")
                    )
                }
            }
        }

        // Waveform & Incoming Speaker Card
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = when {
                        isTx -> "Broadcasting live voice..."
                        isRx -> "${uiState.incomingPttSpeakerName ?: "Peer"} is speaking"
                        uiState.onlinePeers.isEmpty() -> "Waiting for nearby phones on Wi-Fi/Hotspot"
                        else -> "Press & hold button below to talk"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    color = when {
                        isTx -> WalkieAmber
                        isRx -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                )
                LiveWaveformMeter(
                    amplitude = activeAmplitude,
                    isTransmitting = isTx,
                    isReceiving = isRx
                )
            }
        }

        // Giant Hardware-Inspired PTT Button + Latch Switch
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(216.dp)
            ) {
                if (isTx || isRx) {
                    Box(
                        modifier = Modifier
                            .size(196.dp)
                            .scale(ringScale)
                            .clip(CircleShape)
                            .border(
                                width = 3.dp,
                                color = buttonOuterColor.copy(alpha = 0.45f),
                                shape = CircleShape
                            )
                    )
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(176.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                colors = if (isTx) {
                                    listOf(WalkieAmber, Color(0xFFD64415))
                                } else {
                                    listOf(
                                        MaterialTheme.colorScheme.surfaceVariant,
                                        MaterialTheme.colorScheme.surface
                                    )
                                }
                            )
                        )
                        .border(
                            width = 4.dp,
                            color = buttonOuterColor,
                            shape = CircleShape
                        )
                        .semantics {
                            role = Role.Button
                            contentDescription = if (isTx) "Transmitting audio" else "Hold to talk"
                        }
                        .testTag("ptt_button")
                        .pointerInput(hasMicPermission, isLatched) {
                            detectTapGestures(
                                onPress = {
                                    if (!hasMicPermission) {
                                        onRequestMicPermission()
                                        return@detectTapGestures
                                    }
                                    if (isLatched) {
                                        isLatched = false
                                        onStopPtt()
                                        return@detectTapGestures
                                    }
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onStartPtt()
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        if (!isLatched) {
                                            onStopPtt()
                                        }
                                    }
                                }
                            )
                        }
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Filled.Mic,
                            contentDescription = null,
                            tint = if (isTx) Color.White else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(52.dp)
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (isTx) "ON AIR" else stringResource(R.string.ptt_hold_to_talk),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = if (isTx) Color.White else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // Hands-free mic lock chip
            FilterChip(
                selected = isLatched,
                onClick = {
                    if (!hasMicPermission) {
                        onRequestMicPermission()
                        return@FilterChip
                    }
                    val next = !isLatched
                    isLatched = next
                    if (next) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onStartPtt()
                    } else {
                        onStopPtt()
                    }
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (isLatched) Icons.Filled.Lock else Icons.Filled.LockOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                },
                label = {
                    Text(if (isLatched) "Hands-Free Mic Locked ON" else "Tap for Hands-Free Mic Lock")
                },
                modifier = Modifier.testTag("ptt_latch_chip")
            )
        }
    }
}
