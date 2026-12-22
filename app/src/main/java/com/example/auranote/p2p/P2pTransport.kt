package com.example.auranote.p2p

import com.example.auranote.data.model.SyncMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

data class PeerDevice(
    val address: String,
    val name: String,
    val statusLabel: String,
    val isConnected: Boolean
)

sealed interface P2pConnectionState {
    data object Idle : P2pConnectionState
    data class Connecting(val peerName: String) : P2pConnectionState
    data class Connected(
        val isGroupOwner: Boolean,
        val hostAddress: String,
        val groupName: String? = null
    ) : P2pConnectionState
}

sealed interface SocketLinkState {
    data object Idle : SocketLinkState
    data object WaitingForPeers : SocketLinkState
    data class ConnectingToHost(val attempt: Int) : SocketLinkState
    data class Live(val isHost: Boolean, val connectedPeers: Int) : SocketLinkState
    data class Error(val message: String) : SocketLinkState
}

data class P2pSessionState(
    val isSupported: Boolean = true,
    val isWifiP2pEnabled: Boolean = false,
    val isDiscovering: Boolean = false,
    val localDeviceName: String = "",
    val peers: List<PeerDevice> = emptyList(),
    val connectionState: P2pConnectionState = P2pConnectionState.Idle,
    val socketState: SocketLinkState = SocketLinkState.Idle,
    val statusMessage: String? = null
)

interface P2pTransport {
    val sessionState: StateFlow<P2pSessionState>
    val incomingMessages: Flow<SyncMessage>
    /** Emits clientId when a peer joins the host, or null when a client connects to the host. */
    val peerJoinedEvents: Flow<String?>

    fun startListening()
    fun stopListening()
    fun startDiscovery()
    fun stopDiscovery()
    fun createGroup()
    fun connectToPeer(deviceAddress: String)
    fun disconnect()
    fun clearStatusMessage()
    suspend fun sendMessage(message: SyncMessage): Boolean
    suspend fun sendMessageToPeer(clientId: String, message: SyncMessage): Boolean
}