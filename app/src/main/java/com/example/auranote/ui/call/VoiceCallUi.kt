package com.example.auranote.ui.call

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.auranote.call.CallParticipant
import com.example.auranote.call.VoiceCallState
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun VoiceCallCard(
    state: VoiceCallState,
    hasMicPermission: Boolean,
    onStartOrJoinCall: () -> Unit,
    onLeaveCall: () -> Unit,
    onEndCall: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    modifier: Modifier = Modifier
) {
    val containerColor = if (state.localInCall) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val duration = rememberCallDurationText(
        state.callStartedAtElapsedMs.takeIf { state.callActive || state.localInCall }
    )
    Card(
        colors = CardDefaults.cardColors(containerColor = containerColor),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Call,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Wi-Fi Direct voice call",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    val subtitle = when {
                        !state.connectedToGroup -> "Connect to a Wi-Fi Direct group first"
                        state.localInCall -> buildString {
                            append("In call")
                            if (duration != null) append(" • $duration")
                            append(" • ${state.joinedCount} joined")
                        }

                        state.callActive -> buildString {
                            append("Call active")
                            if (duration != null) append(" • $duration")
                            append(" • ${state.joinedCount} joined • waiting for you")
                        }

                        !state.transportReady -> state.statusMessage ?: "Preparing voice channel..."
                        else -> "No internet or cellular signal needed"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.connectedToGroup && !state.transportReady) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                }
            }

            if (!state.callActive) {
                Text(
                    text = "Start a group call over the Wi-Fi Direct link. Everyone connected to the group can join.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onStartOrJoinCall,
                    enabled = state.transportReady,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Call,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (hasMicPermission) "Start voice call" else "Allow microphone & start call")
                }
            } else {
                if (state.participants.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        state.participants.forEach { participant ->
                            CallParticipantRow(participant)
                        }
                    }
                }

                if (!state.localInCall) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onStartOrJoinCall,
                            enabled = state.transportReady,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Call,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (hasMicPermission) "Join call" else "Allow mic & join")
                        }
                        if (state.isGroupOwner) {
                            OutlinedButton(onClick = onEndCall) {
                                Text("End call")
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onToggleMute,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (state.localMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (state.localMuted) "Unmute" else "Mute")
                        }
                        OutlinedButton(
                            onClick = onToggleSpeaker,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (state.speakerOn) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Speaker")
                        }
                    }

                    if (state.isGroupOwner) {
                        Button(
                            onClick = onEndCall,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CallEnd,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("End call for everyone")
                        }
                    } else {
                        OutlinedButton(
                            onClick = onLeaveCall,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CallEnd,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Leave call")
                        }
                    }
                }
            }

            state.errorMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun CallParticipantRow(participant: CallParticipant) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.Person,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = if (participant.inCall) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = buildString {
                append(participant.displayName)
                if (participant.isHost) append(" (Host)")
            },
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (participant.inCall) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (participant.inCall && participant.muted) {
            Icon(
                imageVector = Icons.Rounded.MicOff,
                contentDescription = "Muted",
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.error
            )
            Spacer(modifier = Modifier.width(4.dp))
        }
        Text(
            text = when {
                !participant.inCall -> "Available"
                participant.muted -> "Muted"
                else -> "In call"
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (participant.inCall) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

@Composable
fun VoiceCallBar(
    state: VoiceCallState,
    hasMicPermission: Boolean,
    onStartOrJoinCall: () -> Unit,
    onLeaveCall: () -> Unit,
    onEndCall: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    modifier: Modifier = Modifier
) {
    val duration = rememberCallDurationText(
        state.callStartedAtElapsedMs.takeIf { state.callActive || state.localInCall }
    )
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Call,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (state.localInCall) "Voice call active" else "Voice call",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = buildString {
                        if (duration != null) append("$duration • ")
                        append("${state.joinedCount} in call")
                        if (state.localInCall) {
                            if (state.localMuted) append(" • Muted")
                            if (state.speakerOn) append(" • Speaker")
                        } else if (state.callActive) {
                            append(" • Tap Join")
                        }
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (state.localInCall) {
                    IconButton(onClick = onToggleMute) {
                        Icon(
                            imageVector = if (state.localMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                            contentDescription = if (state.localMuted) "Unmute" else "Mute"
                        )
                    }
                    IconButton(onClick = onToggleSpeaker) {
                        Icon(
                            imageVector = if (state.speakerOn) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                            contentDescription = if (state.speakerOn) "Speaker off" else "Speaker on"
                        )
                    }
                    if (state.isGroupOwner) {
                        TextButton(
                            onClick = onEndCall,
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text("End")
                        }
                    } else {
                        TextButton(
                            onClick = onLeaveCall,
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text("Leave")
                        }
                    }
                } else {
                    Button(
                        onClick = onStartOrJoinCall,
                        enabled = state.transportReady,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(if (hasMicPermission) "Join" else "Allow mic")
                    }
                    if (state.isGroupOwner) {
                        IconButton(onClick = onEndCall) {
                            Icon(
                                imageVector = Icons.Rounded.CallEnd,
                                contentDescription = "End call",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
            state.errorMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 32.dp)
                )
            }
        }
    }
}

@Composable
private fun rememberCallDurationText(startedAtElapsedMs: Long?): String? {
    if (startedAtElapsedMs == null) return null
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(startedAtElapsedMs) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(500L)
        }
    }
    val totalSeconds = ((now - startedAtElapsedMs).coerceAtLeast(0L)) / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}
