package com.example.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.CallSessionState
import com.example.ui.components.LiveWaveformMeter
import com.example.ui.components.PeerAvatar
import com.example.ui.theme.CallDanger
import com.example.ui.theme.MonoMetricStyle
import com.example.ui.theme.OnlineGreen
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun CallOverlayScreen(
    callState: CallSessionState,
    txAmplitude: Float,
    rxAmplitude: Float,
    onAccept: () -> Unit,
    onReject: () -> Unit,
    onEndCall: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onMinimizeToChat: () -> Unit,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "call_pulse")
    val pulse by transition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.24f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    val (peerName, peerIp, statusText) = when (callState) {
        is CallSessionState.OutgoingRinging -> Triple(callState.peerName, callState.peerIp, "Calling over Wi-Fi...")
        is CallSessionState.IncomingRinging -> Triple(callState.peerName, callState.peerIp, "Incoming Wi-Fi Voice Call")
        is CallSessionState.Connected -> {
            var elapsedSec by remember(callState.callId) { mutableLongStateOf(0L) }
            LaunchedEffect(callState.callId) {
                while (true) {
                    elapsedSec = ((System.currentTimeMillis() - callState.startedAtMs) / 1000L).coerceAtLeast(0L)
                    delay(1000L)
                }
            }
            val mm = elapsedSec / 60
            val ss = elapsedSec % 60
            Triple(callState.peerName, callState.peerIp, String.format(Locale.US, "%02d:%02d • Connected", mm, ss))
        }
        is CallSessionState.Ended -> Triple(callState.peerName, "", callState.reason)
        CallSessionState.Idle -> Triple("", "", "")
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.surface
                    )
                )
            )
            .systemBarsPadding()
            .padding(24.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top zero-data badge + minimize option
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = "Offline Wi-Fi Call • 0 MB Data",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                if (callState is CallSessionState.Connected) {
                    IconButton(
                        onClick = onMinimizeToChat,
                        modifier = Modifier.testTag("minimize_call_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Chat,
                            contentDescription = "Minimize call and open chat"
                        )
                    }
                }
            }

            // Center peer identity & audio waveform
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (callState is CallSessionState.IncomingRinging || callState is CallSessionState.OutgoingRinging) {
                        Box(
                            modifier = Modifier
                                .size(136.dp)
                                .scale(pulse)
                                .clip(CircleShape)
                                .border(
                                    width = 2.dp,
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                                    shape = CircleShape
                                )
                        )
                    }
                    PeerAvatar(
                        name = peerName.ifBlank { "Peer" },
                        avatarHue = 165,
                        isOnline = true,
                        size = 110.dp
                    )
                }

                Text(
                    text = peerName,
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold
                )
                if (peerIp.isNotBlank()) {
                    Text(
                        text = peerIp,
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )

                if (callState is CallSessionState.Connected) {
                    Spacer(Modifier.height(8.dp))
                    LiveWaveformMeter(
                        amplitude = maxOf(txAmplitude, rxAmplitude),
                        isTransmitting = txAmplitude > rxAmplitude && txAmplitude > 0.05f,
                        isReceiving = rxAmplitude >= txAmplitude && rxAmplitude > 0.05f,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            }

            // Bottom call action buttons
            when (callState) {
                is CallSessionState.IncomingRinging -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 16.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        CallRoundAction(
                            icon = Icons.Filled.CallEnd,
                            label = "Decline",
                            containerColor = CallDanger,
                            contentColor = Color.White,
                            testTag = "decline_call_button",
                            onClick = onReject
                        )
                        CallRoundAction(
                            icon = Icons.Filled.Call,
                            label = "Accept",
                            containerColor = OnlineGreen,
                            contentColor = Color.White,
                            testTag = "accept_call_button",
                            onClick = onAccept
                        )
                    }
                }

                is CallSessionState.Connected -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 16.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CallRoundAction(
                            icon = if (callState.isMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                            label = if (callState.isMuted) "Unmute" else "Mute",
                            containerColor = if (callState.isMuted) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            testTag = "call_mute_button",
                            onClick = onToggleMute
                        )
                        CallRoundAction(
                            icon = Icons.Filled.CallEnd,
                            label = "End",
                            containerColor = CallDanger,
                            contentColor = Color.White,
                            testTag = "end_call_button",
                            onClick = onEndCall
                        )
                        CallRoundAction(
                            icon = Icons.Filled.VolumeUp,
                            label = if (callState.isSpeakerOn) "Speaker ON" else "Speaker",
                            containerColor = if (callState.isSpeakerOn) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            testTag = "call_speaker_button",
                            onClick = onToggleSpeaker
                        )
                    }
                }

                is CallSessionState.OutgoingRinging -> {
                    Box(modifier = Modifier.padding(bottom = 16.dp)) {
                        CallRoundAction(
                            icon = Icons.Filled.CallEnd,
                            label = "Cancel",
                            containerColor = CallDanger,
                            contentColor = Color.White,
                            testTag = "cancel_outgoing_call_button",
                            onClick = onEndCall
                        )
                    }
                }

                else -> Spacer(Modifier.height(48.dp))
            }
        }
    }
}

@Composable
fun ActiveCallMiniBanner(
    peerName: String,
    onReturnToCall: () -> Unit,
    onEndCall: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onReturnToCall,
        color = OnlineGreen,
        contentColor = Color.White,
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 4.dp,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("active_call_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Call,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "In call with $peerName • Tap to return",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }
            Button(
                onClick = onEndCall,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CallDanger,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(50)
            ) {
                Text("End")
            }
        }
    }
}

@Composable
private fun CallRoundAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    containerColor: Color,
    contentColor: Color,
    testTag: String,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = containerColor,
            contentColor = contentColor,
            modifier = Modifier
                .size(68.dp)
                .testTag(testTag)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    modifier = Modifier.size(30.dp)
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
    }
}
