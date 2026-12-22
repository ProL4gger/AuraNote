package com.example.auranote.p2p

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import androidx.core.content.ContextCompat
import com.example.auranote.data.model.SyncJson
import com.example.auranote.data.model.SyncMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class WifiDirectManager private constructor(context: Context) : P2pTransport {

    private sealed interface P2pOpResult {
        object Success : P2pOpResult
        data class Failure(val reason: Int) : P2pOpResult
        object Timeout : P2pOpResult
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val socketEngine = SocketSyncEngine()
    private val p2pOpMutex = Mutex()

    @Volatile
    private var activeOpJob: Job? = null

    @Volatile
    private var isTransitioning = false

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
                activeOpJob?.cancel()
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
            if (!isTransitioning) {
                refreshConnectionInfo()
            }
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
        scope.launch {
            p2pOpMutex.withLock {
                when (val result = manager.discoverPeersAwait(activeChannel)) {
                    P2pOpResult.Success -> {
                        _sessionState.update {
                            it.copy(
                                isDiscovering = true,
                                statusMessage = "Scanning for nearby AuraNote phones..."
                            )
                        }
                    }

                    is P2pOpResult.Failure -> {
                        _sessionState.update {
                            it.copy(
                                isDiscovering = false,
                                statusMessage = "Scan failed: ${describeFailure(result.reason)}"
                            )
                        }
                    }

                    P2pOpResult.Timeout -> {
                        _sessionState.update {
                            it.copy(
                                isDiscovering = false,
                                statusMessage = "Scan timed out. Please try again."
                            )
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun stopDiscovery() {
        val manager = systemManager ?: return
        val activeChannel = channel ?: return
        if (!hasPermission()) return

        scope.launch {
            p2pOpMutex.withLock {
                manager.stopPeerDiscoveryAwait(activeChannel)
                _sessionState.update { it.copy(isDiscovering = false) }
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun createGroup() {
        val manager = systemManager ?: return
        val activeChannel = channel ?: return
        if (!requirePermission()) return

        val prevState = _sessionState.value.connectionState
        replaceActiveOp {
            _sessionState.update {
                it.copy(
                    connectionState = P2pConnectionState.Connecting("Creating host group..."),
                    statusMessage = "Preparing Wi-Fi Direct host..."
                )
            }

            var succeeded = false
            p2pOpMutex.withLock {
                isTransitioning = true
                try {
                    socketEngine.stop()
                    prepareCleanP2pState(manager, activeChannel, prevState, stopDiscovery = true)

                    var result = manager.createGroupAwait(activeChannel)
                    if (result.shouldRetry()) {
                        _sessionState.update {
                            it.copy(statusMessage = "Resetting Wi-Fi Direct state and retrying...")
                        }
                        forceResetP2pState(manager, activeChannel, stopDiscovery = true)
                        result = manager.createGroupAwait(activeChannel)
                    }

                    when (result) {
                        P2pOpResult.Success -> {
                            succeeded = true
                            _sessionState.update {
                                it.copy(statusMessage = "Host group created. Waiting for peer...")
                            }
                        }

                        is P2pOpResult.Failure -> {
                            _sessionState.update {
                                it.copy(
                                    connectionState = P2pConnectionState.Idle,
                                    statusMessage = "Could not host group: ${describeFailure(result.reason)}"
                                )
                            }
                        }

                        P2pOpResult.Timeout -> {
                            _sessionState.update {
                                it.copy(
                                    connectionState = P2pConnectionState.Idle,
                                    statusMessage = "Timed out creating host group. Please retry."
                                )
                            }
                        }
                    }
                } finally {
                    isTransitioning = false
                }
            }
            if (succeeded) {
                refreshConnectionInfo()
            }
        }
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
        val prevState = _sessionState.value.connectionState

        val config = WifiP2pConfig().apply {
            this.deviceAddress = deviceAddress
            wps.setup = WpsInfo.PBC
        }

        replaceActiveOp {
            _sessionState.update {
                it.copy(
                    connectionState = P2pConnectionState.Connecting(targetName),
                    statusMessage = "Preparing pairing with $targetName..."
                )
            }

            var succeeded = false
            p2pOpMutex.withLock {
                isTransitioning = true
                try {
                    socketEngine.stop()
                    prepareCleanP2pState(manager, activeChannel, prevState, stopDiscovery = false)

                    if (!ensurePeerVisible(manager, activeChannel, deviceAddress)) {
                        _sessionState.update {
                            it.copy(
                                isDiscovering = false,
                                connectionState = P2pConnectionState.Idle,
                                statusMessage = "$targetName is no longer visible. Keep both screens open and scan again."
                            )
                        }
                        return@withLock
                    }

                    var result = manager.connectAwait(activeChannel, config)
                    if (result.shouldRetry()) {
                        _sessionState.update {
                            it.copy(statusMessage = "Resetting Wi-Fi Direct state and retrying...")
                        }
                        forceResetP2pState(manager, activeChannel, stopDiscovery = false)
                        if (!ensurePeerVisible(manager, activeChannel, deviceAddress)) {
                            _sessionState.update {
                                it.copy(
                                    isDiscovering = false,
                                    connectionState = P2pConnectionState.Idle,
                                    statusMessage = "$targetName disappeared during reconnect. Scan again and retry."
                                )
                            }
                            return@withLock
                        }
                        result = manager.connectAwait(activeChannel, config)
                    }

                    when (result) {
                        P2pOpResult.Success -> {
                            succeeded = true
                            _sessionState.update {
                                it.copy(
                                    isDiscovering = false,
                                    statusMessage = "Invitation sent. Accept the prompt on $targetName."
                                )
                            }
                        }

                        is P2pOpResult.Failure -> {
                            _sessionState.update {
                                it.copy(
                                    connectionState = P2pConnectionState.Idle,
                                    statusMessage = "Connection failed: ${describeFailure(result.reason)}"
                                )
                            }
                        }

                        P2pOpResult.Timeout -> {
                            _sessionState.update {
                                it.copy(
                                    connectionState = P2pConnectionState.Idle,
                                    statusMessage = "Connection request timed out. Please retry."
                                )
                            }
                        }
                    }
                } finally {
                    isTransitioning = false
                }
            }
            if (succeeded) {
                refreshConnectionInfo()
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun disconnect() {
        socketEngine.stop()
        val manager = systemManager ?: return
        val activeChannel = channel ?: return
        if (!hasPermission()) return

        val prevState = _sessionState.value.connectionState
        replaceActiveOp {
            _sessionState.update { it.copy(statusMessage = "Disconnecting...") }
            p2pOpMutex.withLock {
                isTransitioning = true
                try {
                    if (_sessionState.value.isDiscovering) {
                        manager.stopPeerDiscoveryAwait(activeChannel)
                        _sessionState.update { it.copy(isDiscovering = false) }
                    }

                    val hasInvited = manager.hasInvitedPeer(activeChannel)
                    if (prevState is P2pConnectionState.Connecting || hasInvited) {
                        manager.cancelConnectAwait(activeChannel)
                        delay(CANCEL_SETTLE_MS)
                    }

                    val existingGroup = manager.requestGroupInfoAwait(activeChannel)
                    val removeResult = manager.removeGroupAwait(activeChannel)
                    if (existingGroup != null) {
                        delay(GROUP_SETTLE_MS)
                    }

                    _sessionState.update {
                        it.copy(
                            connectionState = P2pConnectionState.Idle,
                            statusMessage = when {
                                removeResult is P2pOpResult.Success -> "Disconnected from Wi-Fi Direct group."
                                removeResult is P2pOpResult.Failure && removeResult.reason == WifiP2pManager.BUSY ->
                                    "Disconnect requested; waiting for Wi-Fi radio."
                                existingGroup == null -> "No active group to close."
                                else -> "Disconnected from Wi-Fi Direct group."
                            }
                        )
                    }
                } finally {
                    isTransitioning = false
                }
            }
            refreshPeers()
        }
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

    @Synchronized
    private fun replaceActiveOp(block: suspend () -> Unit) {
        activeOpJob?.cancel()
        activeOpJob = scope.launch { block() }
    }

    @SuppressLint("MissingPermission")
    private suspend fun prepareCleanP2pState(
        manager: WifiP2pManager,
        activeChannel: WifiP2pManager.Channel,
        previousState: P2pConnectionState,
        stopDiscovery: Boolean
    ) {
        if (stopDiscovery) {
            val wasDiscovering = _sessionState.value.isDiscovering
            manager.stopPeerDiscoveryAwait(activeChannel)
            _sessionState.update { it.copy(isDiscovering = false) }
            if (wasDiscovering) {
                delay(DISCOVERY_SETTLE_MS)
            }
        }

        val hasInvited = manager.hasInvitedPeer(activeChannel)
        if (previousState is P2pConnectionState.Connecting || hasInvited) {
            manager.cancelConnectAwait(activeChannel)
            delay(CANCEL_SETTLE_MS)
        }

        val existingGroup = manager.requestGroupInfoAwait(activeChannel)
        if (existingGroup != null) {
            manager.removeGroupAwait(activeChannel)
            delay(GROUP_SETTLE_MS)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun forceResetP2pState(
        manager: WifiP2pManager,
        activeChannel: WifiP2pManager.Channel,
        stopDiscovery: Boolean
    ) {
        if (stopDiscovery) {
            manager.stopPeerDiscoveryAwait(activeChannel)
            _sessionState.update { it.copy(isDiscovering = false) }
        }
        manager.cancelConnectAwait(activeChannel)
        manager.removeGroupAwait(activeChannel)
        delay(RETRY_SETTLE_MS)
    }

    private fun P2pOpResult.shouldRetry(): Boolean =
        this is P2pOpResult.Failure &&
                (reason == WifiP2pManager.ERROR || reason == WifiP2pManager.BUSY)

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
            if (info == null || isTransitioning) return@requestConnectionInfo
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

    @SuppressLint("MissingPermission")
    private suspend fun WifiP2pManager.hasInvitedPeer(activeChannel: WifiP2pManager.Channel): Boolean =
        requestPeersAwait(activeChannel).any { it.status == WifiP2pDevice.INVITED }

    @SuppressLint("MissingPermission")
    private suspend fun WifiP2pManager.requestPeersAwait(
        activeChannel: WifiP2pManager.Channel
    ): List<WifiP2pDevice> = withTimeoutOrNull(OP_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            requestPeers(activeChannel) { peerList ->
                if (cont.isActive) {
                    cont.resume(peerList.deviceList.toList())
                }
            }
        }
    } ?: emptyList()

    @SuppressLint("MissingPermission")
    private suspend fun ensurePeerVisible(
        manager: WifiP2pManager,
        activeChannel: WifiP2pManager.Channel,
        deviceAddress: String
    ): Boolean {
        if (manager.requestPeersAwait(activeChannel).any {
                it.deviceAddress.equals(deviceAddress, ignoreCase = true)
            }
        ) {
            return true
        }

        _sessionState.update {
            it.copy(isDiscovering = true, statusMessage = "Re-acquiring peer before connecting...")
        }
        val scanResult = manager.discoverPeersAwait(activeChannel)
        if (scanResult is P2pOpResult.Failure) {
            _sessionState.update { it.copy(isDiscovering = false) }
            return false
        }

        val found = withTimeoutOrNull(PEER_REACQUIRE_TIMEOUT_MS) {
            var matched = false
            while (!matched) {
                delay(PEER_POLL_INTERVAL_MS)
                matched = manager.requestPeersAwait(activeChannel).any {
                    it.deviceAddress.equals(deviceAddress, ignoreCase = true)
                }
            }
            true
        }
        return found == true
    }

    @SuppressLint("MissingPermission")
    private suspend fun WifiP2pManager.requestGroupInfoAwait(
        activeChannel: WifiP2pManager.Channel
    ): WifiP2pGroup? = withTimeoutOrNull(OP_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            requestGroupInfo(activeChannel) { group ->
                if (cont.isActive) cont.resume(group)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun WifiP2pManager.discoverPeersAwait(
        activeChannel: WifiP2pManager.Channel
    ): P2pOpResult = awaitAction { listener -> discoverPeers(activeChannel, listener) }

    @SuppressLint("MissingPermission")
    private suspend fun WifiP2pManager.stopPeerDiscoveryAwait(
        activeChannel: WifiP2pManager.Channel
    ): P2pOpResult = awaitAction { listener -> stopPeerDiscovery(activeChannel, listener) }

    @SuppressLint("MissingPermission")
    private suspend fun WifiP2pManager.cancelConnectAwait(
        activeChannel: WifiP2pManager.Channel
    ): P2pOpResult = awaitAction { listener -> cancelConnect(activeChannel, listener) }

    @SuppressLint("MissingPermission")
    private suspend fun WifiP2pManager.removeGroupAwait(
        activeChannel: WifiP2pManager.Channel
    ): P2pOpResult = awaitAction { listener -> removeGroup(activeChannel, listener) }

    @SuppressLint("MissingPermission")
    private suspend fun WifiP2pManager.createGroupAwait(
        activeChannel: WifiP2pManager.Channel
    ): P2pOpResult = awaitAction { listener -> createGroup(activeChannel, listener) }

    @SuppressLint("MissingPermission")
    private suspend fun WifiP2pManager.connectAwait(
        activeChannel: WifiP2pManager.Channel,
        config: WifiP2pConfig
    ): P2pOpResult = awaitAction { listener -> connect(activeChannel, config, listener) }

    private suspend fun awaitAction(
        invoke: (WifiP2pManager.ActionListener) -> Unit
    ): P2pOpResult = withTimeoutOrNull(OP_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            invoke(object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (cont.isActive) cont.resume(P2pOpResult.Success)
                }

                override fun onFailure(reason: Int) {
                    if (cont.isActive) cont.resume(P2pOpResult.Failure(reason))
                }
            })
        }
    } ?: P2pOpResult.Timeout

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
        private const val OP_TIMEOUT_MS = 2_500L
        private const val DISCOVERY_SETTLE_MS = 200L
        private const val CANCEL_SETTLE_MS = 250L
        private const val GROUP_SETTLE_MS = 450L
        private const val RETRY_SETTLE_MS = 750L
        private const val PEER_REACQUIRE_TIMEOUT_MS = 4_500L
        private const val PEER_POLL_INTERVAL_MS = 250L

        @Volatile
        private var INSTANCE: WifiDirectManager? = null

        fun getInstance(context: Context): WifiDirectManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: WifiDirectManager(context).also { INSTANCE = it }
            }
        }
    }
}