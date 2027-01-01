package com.example.auranote.ui.peers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.auranote.call.VoiceCallState
import com.example.auranote.data.model.Note
import com.example.auranote.p2p.P2pConnectionState
import com.example.auranote.p2p.P2pSessionState
import com.example.auranote.p2p.PeerDevice
import com.example.auranote.p2p.SocketLinkState
import com.example.auranote.p2p.SocketSyncEngine
import com.example.auranote.ui.call.VoiceCallCard

data class PeersSheetState(
    val hasPermission: Boolean,
    val permissionPermanentlyDenied: Boolean,
    val session: P2pSessionState,
    val onRequestPermission: () -> Unit,
    val onOpenAppSettings: () -> Unit,
    val onStartDiscovery: () -> Unit,
    val onStopDiscovery: () -> Unit,
    val onCreateGroup: () -> Unit,
    val onConnectPeer: (String) -> Unit,
    val onDisconnect: () -> Unit,
    val callState: VoiceCallState = VoiceCallState(),
    val hasMicPermission: Boolean = false,
    val onStartOrJoinCall: () -> Unit = {},
    val onLeaveCall: () -> Unit = {},
    val onEndCall: () -> Unit = {},
    val onToggleMute: () -> Unit = {},
    val onToggleSpeaker: () -> Unit = {}
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeersSheet(
    targetNote: Note?,
    sheetState: PeersSheetState,
    onToggleNoteShared: ((Boolean) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val modalState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val session = sheetState.session

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = modalState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.WifiTethering,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Wi-Fi Direct Sharing",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (session.localDeviceName.isNotBlank()) {
                        Text(
                            text = "This device: ${session.localDeviceName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (targetNote != null && onToggleNoteShared != null) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = targetNote.title.ifBlank { "Untitled" },
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (targetNote.isShared) {
                                    "Marked for P2P sharing"
                                } else {
                                    "Local only (not shared)"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (targetNote.isShared) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Switch(
                            checked = targetNote.isShared,
                            onCheckedChange = onToggleNoteShared
                        )
                    }
                }
            }

            when {
                !session.isSupported -> {
                    StatusBanner(
                        icon = Icons.Rounded.Warning,
                        text = "This device does not report Wi-Fi Direct support.",
                        isError = true
                    )
                }

                !sheetState.hasPermission -> {
                    PermissionCard(
                        permanentlyDenied = sheetState.permissionPermanentlyDenied,
                        onRequestPermission = sheetState.onRequestPermission,
                        onOpenSettings = sheetState.onOpenAppSettings
                    )
                }

                !session.isWifiP2pEnabled -> {
                    StatusBanner(
                        icon = Icons.Rounded.WifiOff,
                        text = "Wi-Fi is turned off. Enable Wi-Fi on both phones to pair (no internet needed).",
                        isError = true
                    )
                }

                else -> {
                    session.statusMessage?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    when (val connection = session.connectionState) {
                        is P2pConnectionState.Connected -> {
                            ConnectedCard(
                                state = connection,
                                socketState = session.socketState,
                                onDisconnect = sheetState.onDisconnect
                            )
                            VoiceCallCard(
                                state = sheetState.callState,
                                hasMicPermission = sheetState.hasMicPermission,
                                onStartOrJoinCall = sheetState.onStartOrJoinCall,
                                onLeaveCall = sheetState.onLeaveCall,
                                onEndCall = sheetState.onEndCall,
                                onToggleMute = sheetState.onToggleMute,
                                onToggleSpeaker = sheetState.onToggleSpeaker
                            )
                        }

                        is P2pConnectionState.Connecting -> {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(
                                        text = "Connecting to ${connection.peerName}...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = sheetState.onDisconnect) {
                                        Text("Cancel")
                                    }
                                }
                            }
                        }

                        P2pConnectionState.Idle -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        if (session.isDiscovering) {
                                            sheetState.onStopDiscovery()
                                        } else {
                                            sheetState.onStartDiscovery()
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    if (session.isDiscovering) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Stop scan")
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.Search,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Scan nearby")
                                    }
                                }

                                OutlinedButton(onClick = sheetState.onCreateGroup) {
                                    Text("Host group")
                                }
                            }

                            HorizontalDivider()

                            Text(
                                text = "Nearby phones (${session.peers.size})",
                                style = MaterialTheme.typography.labelLarge
                            )

                            if (session.peers.isEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 20.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (session.isDiscovering) {
                                            "Keep AuraNote open and Wi-Fi on for both phones..."
                                        } else {
                                            "Tap \"Scan nearby\" to find the other phone."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 260.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    items(items = session.peers, key = { it.address }) { peer ->
                                        PeerRow(
                                            peer = peer,
                                            onConnect = { sheetState.onConnectPeer(peer.address) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionCard(
    permanentlyDenied: Boolean,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Nearby Wi-Fi Devices Permission",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = if (permanentlyDenied) {
                    "Permission was denied. Open App Settings and allow Nearby devices to use Wi-Fi Direct."
                } else {
                    "Android 13+ requires Nearby Wi-Fi devices permission to discover and pair directly without using location or internet."
                },
                style = MaterialTheme.typography.bodySmall
            )
            Button(
                onClick = if (permanentlyDenied) onOpenSettings else onRequestPermission,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text(if (permanentlyDenied) "Open settings" else "Allow permission")
            }
        }
    }
}

@Composable
private fun ConnectedCard(
    state: P2pConnectionState.Connected,
    socketState: SocketLinkState,
    onDisconnect: () -> Unit
) {
    val socketSummary = when (socketState) {
        SocketLinkState.Idle -> "Starting local sync socket..."
        SocketLinkState.WaitingForPeers -> "Host socket listening on port ${SocketSyncEngine.SYNC_PORT}. Waiting for client app..."
        is SocketLinkState.ConnectingToHost -> "Connecting to host socket (attempt ${socketState.attempt})..."
        is SocketLinkState.Live -> if (socketState.isHost) {
            "Live sync active (${socketState.connectedPeers} peer${if (socketState.connectedPeers == 1) "" else "s"} connected)"
        } else {
            "Live sync active with host"
        }
        is SocketLinkState.Error -> "Socket error: ${socketState.message}"
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (state.isGroupOwner) "Paired as Host (Group Owner)" else "Paired as Client",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            if (state.hostAddress.isNotBlank()) {
                Text(
                    text = "Group Owner IP: ${state.hostAddress}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            if (!state.groupName.isNullOrBlank()) {
                Text(
                    text = "Group: ${state.groupName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            Text(
                text = socketSummary,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedButton(
                onClick = onDisconnect,
                modifier = Modifier.align(Alignment.End)
            ) {
                Icon(
                    imageVector = Icons.Rounded.LinkOff,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Disconnect")
            }
        }
    }
}

@Composable
private fun PeerRow(
    peer: PeerDevice,
    onConnect: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Smartphone,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = peer.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = peer.statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Button(
                onClick = onConnect,
                enabled = !peer.isConnected
            ) {
                Icon(
                    imageVector = if (peer.isConnected) Icons.Rounded.CheckCircle else Icons.Rounded.Link,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (peer.isConnected) "Paired" else "Connect")
            }
        }
    }
}

@Composable
private fun StatusBanner(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    isError: Boolean
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isError) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isError) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}