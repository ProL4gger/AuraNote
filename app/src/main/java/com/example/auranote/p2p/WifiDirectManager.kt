package com.example.auranote.p2p

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import androidx.core.content.ContextCompat
import com.example.auranote.data.model.SyncJson
import com.example.auranote.data.model.SyncMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class WifiDirectManager private constructor(context: Context) : P2pTransport {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val socketEngine = SocketSyncEngine()

    private val systemManager =
        appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val channel: WifiP2pManager.Channel? = systemManager?.initialize(
        appContext,
        Looper.getMainLooper()
    ) {
        socketEngine.stop()
        _sessionState.update {
            it.copy(
                isDiscovering = false,
                connectionState = P2pConnectionState.Idle,
                statusMessage = "Wi-Fi Direct channel reset. Please scan again."
            )
        }
    }

    private val _sessionState = MutableStateFlow(
        P2pSessionState(isSupported = systemManager != null && channel != null)
    )
    override val sessionState: StateFlow<P2pSessionState> = _sessionState.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<SyncMessage>(extraBufferCapacity = 128)
    override val incomingMessages: Flow<SyncMessage> = _incomingMessages.asSharedFlow()

    override val peerJoinedEvents: Flow<String?> = socketEngine.peerJoined

    private var receiverRegistered = false
    private var listenerCount = 0

    private val intentFilter = IntentFilter().apply {
        addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
    }

    private val receiver = WifiDirectReceiver(
        onP2pStateChanged = { enabled ->
            if (!enabled) {
                socketEngine.stop()
            }
            _sessionState.update { current ->
                current.copy(
                    isWifiP2pEnabled = enabled,
                    isDiscovering = if (enabled) current.isDiscovering else false,
                    peers = if (enabled) current.peers else emptyList(),
                    connectionState = if (enabled) current.connectionState else P2pConnectionState.Idle,
                    statusMessage = if (enabled) null else "Turn on Wi-Fi to discover nearby devices."
                )
            }
        },
        onPeersChanged = { refreshPeers() },
        onConnectionChanged = {
            refreshConnectionInfo()
            refreshPeers()
        },
        onThisDeviceChanged = { device ->
            val name = device?.deviceName.orEmpty()
            if (name.isNotEmpty()) {
                _sessionState.update { it.copy(localDeviceName = name) }
            }
        }
    )

    init {
        scope.launch {
            socketEngine.linkState.collect { linkState ->
                _sessionState.update { it.copy(socketState = linkState) }
            }
        }
        scope.launch {
            socketEngine.incomingLines.collect { rawLine ->
                runCatching {
                    SyncJson.decodeFromString(SyncMessage.serializer(), rawLine)
                }.onSuccess { message ->
                    _incomingMessages.tryEmit(message)
                }
            }
        }
    }

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.NEARBY_WIFI_DEVICES
        ) == PackageManager.PERMISSION_GRANTED

    @Synchronized
    override fun startListening() {
        listenerCount++
        if (!receiverRegistered && systemManager != null && channel != null) {
            appContext.registerReceiver(receiver, intentFilter, Context.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
        if (hasPermission()) {
            refreshLocalDeviceInfo()
            refreshPeers()
            refreshConnectionInfo()
        }
    }

    @Synchronized
    override fun stopListening() {
        if (listenerCount > 0) {
            listenerCount--
        }
        if (listenerCount == 0 && receiverRegistered) {
            runCatching { appContext.unregisterReceiver(receiver) }
            receiverRegistered = false
        }
    }

    fun refreshAfterPermissionGranted() {
        if (!hasPermission()) return
        refreshLocalDeviceInfo()
        refreshPeers()
        refreshConnectionInfo()
    }

    @SuppressLint("MissingPermission")
    override fun startDiscovery() {
        val manager = systemManager ?: return
        val activeChannel = channel ?: return
        if (!requirePermission()) return

        _sessionState.update { it.copy(isDiscovering = true, statusMessage = null) }
        manager.discoverPeers(activeChannel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _sessionState.update {
                    it.copy(
                        isDiscovering = true,
                        statusMessage = "Scanning for nearby AuraNote phones..."
                    )
                }
            }

            override fun onFailure(reason: Int) {
                _sessionState.update {
                    it.copy(
                        isDiscovering = false,
                        statusMessage = "Scan failed: ${describeFailure(reason)}"
                    )
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    override fun stopDiscovery() {
        val manager = systemManager ?: return
        val activeChannel = channel ?: return
        if (!hasPermission()) return

        manager.stopPeerDiscovery(activeChannel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _sessionState.update { it.copy(isDiscovering = false) }
            }

            override fun onFailure(reason: Int) {
                _sessionState.update { it.copy(isDiscovering = false) }
            }
        })
    }

    @SuppressLint("MissingPermission")
    override fun createGroup() {
        val manager = systemManager ?: return
        val activeChannel = channel ?: return
        if (!requirePermission()) return

        _sessionState.update {
            it.copy(
                connectionState = P2pConnectionState.Connecting("Creating host group..."),
                statusMessage = null
            )
        }
        manager.createGroup(activeChannel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _sessionState.update {
                    it.copy(statusMessage = "Host group created. Waiting for peer...")
                }
                refreshConnectionInfo()
            }

            override fun onFailure(reason: Int) {
                _sessionState.update {
                    it.copy(
                        connectionState = P2pConnectionState.Idle,
                        statusMessage = "Could not host group: ${describeFailure(reason)}"
                    )
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    override fun connectToPeer(deviceAddress: String) {
        val manager = systemManager ?: return
        val activeChannel = channel ?: return
        if (!requirePermission()) return

        val targetName = _sessionState.value.peers
            .firstOrNull { it.address == deviceAddress }
            ?.name
            ?: deviceAddress

        if (_sessionState.value.isDiscovering) {
            stopDiscovery()
        }

        val config = WifiP2pConfig().apply {
            this.deviceAddress = deviceAddress
            wps.setup = WpsInfo.PBC
        }

        _sessionState.update {
            it.copy(
                connectionState = P2pConnectionState.Connecting(targetName),
                statusMessage = "Sending pairing invitation to $targetName..."
            )
        }

        manager.connect(activeChannel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _sessionState.update {
                    it.copy(statusMessage = "Invitation sent. Accept the prompt on $targetName.")
                }
            }

            override fun onFailure(reason: Int) {
                _sessionState.update {
                    it.copy(
                        connectionState = P2pConnectionState.Idle,
                        statusMessage = "Connection failed: ${describeFailure(reason)}"
                    )
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    override fun disconnect() {
        socketEngine.stop()
        val manager = systemManager ?: return
        val activeChannel = channel ?: return
        if (!hasPermission()) return

        val current = _sessionState.value.connectionState
        if (current is P2pConnectionState.Connecting) {
            manager.cancelConnect(activeChannel, null)
        }

        manager.removeGroup(activeChannel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _sessionState.update {
                    it.copy(
                        connectionState = P2pConnectionState.Idle,
                        statusMessage = "Disconnected from Wi-Fi Direct group."
                    )
                }
                refreshPeers()
            }

            override fun onFailure(reason: Int) {
                _sessionState.update {
                    it.copy(
                        connectionState = P2pConnectionState.Idle,
                        statusMessage = if (reason == WifiP2pManager.BUSY) {
                            "Disconnect requested; waiting for Wi-Fi radio."
                        } else {
                            "No active group to close."
                        }
                    )
                }
                refreshConnectionInfo()
            }
        })
    }

    override fun clearStatusMessage() {
        _sessionState.update { it.copy(statusMessage = null) }
    }

    override suspend fun sendMessage(message: SyncMessage): Boolean {
        val encoded = SyncJson.encodeToString(SyncMessage.serializer(), message)
        return socketEngine.sendToAll(encoded)
    }

    override suspend fun sendMessageToPeer(clientId: String, message: SyncMessage): Boolean {
        val encoded = SyncJson.encodeToString(SyncMessage.serializer(), message)
        return socketEngine.sendToClient(clientId, encoded)
    }

    @SuppressLint("MissingPermission")
    private fun refreshLocalDeviceInfo() {
        val manager = systemManager ?: return
        val activeChannel = channel ?: return
        if (!hasPermission()) return

        manager.requestDeviceInfo(activeChannel) { device ->
            val name = device?.deviceName.orEmpty()
            if (name.isNotEmpty()) {
                _sessionState.update { it.copy(localDeviceName = name) }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshPeers() {
        val manager = systemManager ?: return
        val activeChannel = channel ?: return
        if (!hasPermission()) return

        manager.requestPeers(activeChannel) { peerList ->
            val mapped = peerList.deviceList.map { device ->
                PeerDevice(
                    address = device.deviceAddress,
                    name = device.deviceName.ifBlank { device.deviceAddress },
                    statusLabel = describeDeviceStatus(device.status),
                    isConnected = device.status == WifiP2pDevice.CONNECTED
                )
            }
            _sessionState.update { it.copy(peers = mapped) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshConnectionInfo() {
        val manager = systemManager ?: return
        val activeChannel = channel ?: return
        if (!hasPermission()) return

        manager.requestConnectionInfo(activeChannel) { info ->
            if (info == null) return@requestConnectionInfo
            if (info.groupFormed) {
                val hostIp = info.groupOwnerAddress?.hostAddress.orEmpty()
                val roleLabel = if (info.isGroupOwner) "Host (Group Owner)" else "Client"
                _sessionState.update { current ->
                    current.copy(
                        isDiscovering = false,
                        connectionState = P2pConnectionState.Connected(
                            isGroupOwner = info.isGroupOwner,
                            hostAddress = hostIp
                        ),
                        statusMessage = "Connected as $roleLabel"
                    )
                }

                socketEngine.start(isGroupOwner = info.isGroupOwner, hostAddress = hostIp)

                manager.requestGroupInfo(activeChannel) { group ->
                    val name = group?.networkName
                    if (!name.isNullOrBlank()) {
                        _sessionState.update { current ->
                            val state = current.connectionState
                            if (state is P2pConnectionState.Connected) {
                                current.copy(connectionState = state.copy(groupName = name))
                            } else {
                                current
                            }
                        }
                    }
                }
            } else {
                socketEngine.stop()
                _sessionState.update { current ->
                    if (current.connectionState is P2pConnectionState.Connected) {
                        current.copy(
                            connectionState = P2pConnectionState.Idle,
                            statusMessage = "Peer group disconnected."
                        )
                    } else {
                        current
                    }
                }
            }
        }
    }

    private fun requirePermission(): Boolean {
        if (hasPermission()) return true
        _sessionState.update {
            it.copy(
                isDiscovering = false,
                statusMessage = "Nearby Wi-Fi devices permission is required."
            )
        }
        return false
    }

    private fun describeDeviceStatus(status: Int): String = when (status) {
        WifiP2pDevice.CONNECTED -> "Connected"
        WifiP2pDevice.INVITED -> "Invited"
        WifiP2pDevice.FAILED -> "Failed"
        WifiP2pDevice.AVAILABLE -> "Available"
        WifiP2pDevice.UNAVAILABLE -> "Unavailable"
        else -> "Unknown"
    }

    private fun describeFailure(reason: Int): String = when (reason) {
        WifiP2pManager.P2P_UNSUPPORTED -> "Wi-Fi Direct is not supported on this phone."
        WifiP2pManager.BUSY -> "Wi-Fi framework is busy. Wait a moment and retry."
        WifiP2pManager.ERROR -> "Internal Wi-Fi error. Toggle Wi-Fi off and on."
        else -> "Error code $reason"
    }

    companion object {
        @Volatile
        private var INSTANCE: WifiDirectManager? = null

        fun getInstance(context: Context): WifiDirectManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: WifiDirectManager(context).also { INSTANCE = it }
            }
        }
    }
}