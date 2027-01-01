package com.example.auranote.call

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.example.auranote.p2p.NoteSyncCoordinator
import com.example.auranote.p2p.P2pConnectionState
import com.example.auranote.p2p.WifiDirectManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VoiceCallState(
    val isGroupOwner: Boolean = false,
    val connectedToGroup: Boolean = false,
    val transportReady: Boolean = false,
    val callActive: Boolean = false,
    val localInCall: Boolean = false,
    val localMuted: Boolean = false,
    val speakerOn: Boolean = false,
    val participants: List<CallParticipant> = emptyList(),
    val errorMessage: String? = null,
    val statusMessage: String? = null
) {
    val joinedParticipants: List<CallParticipant>
        get() = participants.filter { it.inCall }

    val joinedCount: Int
        get() = joinedParticipants.size
}

/**
 * Coordinates local Wi-Fi Direct group voice calls.
 *
 * The Wi-Fi Direct Group Owner hosts a small conference bridge on [CALL_PORT]: every client
 * keeps a control/media connection to it, and the host mixes PCM16 microphone frames in
 * 20 ms ticks. No internet, cell signal, STUN or TURN server is involved.
 */
class VoiceCallManager private constructor(context: Context) {

    private data class LinkKey(
        val connected: Boolean,
        val isGroupOwner: Boolean,
        val hostAddress: String
    )

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transport = WifiDirectManager.getInstance(appContext)
    private val localDeviceId = NoteSyncCoordinator.getInstance(appContext).localDeviceId

    private val _callState = MutableStateFlow(VoiceCallState())
    val callState: StateFlow<VoiceCallState> = _callState.asStateFlow()

    @Volatile
    private var hostServer: HostCallServer? = null

    @Volatile
    private var clientConnection: ClientCallConnection? = null

    @Volatile
    private var localAudio: LocalCallAudio? = null

    private var currentLink: LinkKey? = null

    init {
        scope.launch {
            transport.sessionState
                .map { session ->
                    val connection = session.connectionState
                    if (connection is P2pConnectionState.Connected) {
                        LinkKey(
                            connected = true,
                            isGroupOwner = connection.isGroupOwner,
                            hostAddress = connection.hostAddress
                        )
                    } else {
                        LinkKey(connected = false, isGroupOwner = false, hostAddress = "")
                    }
                }
                .distinctUntilChanged()
                .collect { link ->
                    handleLinkChanged(link)
                }
        }
    }

    fun startOrJoinCall() {
        val state = _callState.value
        if (!state.connectedToGroup) {
            _callState.update {
                it.copy(errorMessage = "Connect to a Wi-Fi Direct group before starting a call.")
            }
            return
        }
        if (!hasMicPermission()) {
            reportMicrophonePermissionDenied()
            return
        }
        if (!state.transportReady) {
            _callState.update {
                it.copy(errorMessage = "Voice channel is still starting. Try again in a moment.")
            }
            return
        }
        if (state.localInCall) return

        _callState.update { it.copy(errorMessage = null, statusMessage = null) }
        if (state.isGroupOwner) {
            hostServer?.startOrJoinFromHost()
        } else {
            _callState.update { it.copy(localMuted = false) }
            clientConnection?.requestStartAndJoin()
        }
    }

    fun leaveCall() {
        val state = _callState.value
        if (state.isGroupOwner) {
            if (state.localInCall) {
                hostServer?.leaveHost()
            }
        } else {
            clientConnection?.leave()
            _callState.update { current ->
                if (current.isGroupOwner) current
                else current.copy(localInCall = false, localMuted = false)
            }
            reconcileLocalAudio(false)
        }
    }

    fun endCall() {
        val state = _callState.value
        if (state.isGroupOwner) {
            hostServer?.endCallForAll()
        } else {
            leaveCall()
        }
    }

    fun toggleMute() {
        val state = _callState.value
        if (!state.localInCall) return
        val next = !state.localMuted
        _callState.update { it.copy(localMuted = next) }
        localAudio?.setMuted(next)
        if (state.isGroupOwner) {
            hostServer?.setHostMuted(next)
        } else {
            clientConnection?.setMuted(next)
        }
    }

    fun toggleSpeaker() {
        val next = !_callState.value.speakerOn
        _callState.update { it.copy(speakerOn = next) }
        localAudio?.setSpeakerOn(next)
    }

    fun reportMicrophonePermissionDenied() {
        _callState.update {
            it.copy(errorMessage = "Microphone permission is required for voice calls.")
        }
    }

    private fun handleLinkChanged(link: LinkKey) {
        if (currentLink == link) return
        currentLink = link
        stopNetwork()

        if (!link.connected) {
            _callState.update { current ->
                VoiceCallState(
                    speakerOn = current.speakerOn,
                    statusMessage = if (current.callActive || current.localInCall) {
                        "Call ended because Wi-Fi Direct disconnected."
                    } else {
                        null
                    }
                )
            }
            return
        }

        _callState.update { current ->
            current.copy(
                isGroupOwner = link.isGroupOwner,
                connectedToGroup = true,
                transportReady = false,
                callActive = false,
                localInCall = false,
                localMuted = false,
                participants = emptyList(),
                errorMessage = null,
                statusMessage = "Preparing Wi-Fi Direct voice channel..."
            )
        }

        if (link.isGroupOwner) {
            val server = HostCallServer(
                scope = scope,
                port = CALL_PORT,
                localDeviceId = localDeviceId,
                localName = { currentLocalName() },
                onSnapshot = { snapshot -> handleHostSnapshot(snapshot) },
                onHostMix = { mixed -> localAudio?.enqueuePlayback(mixed) },
                onReady = { handleHostServerReady() },
                onError = { message -> handleHostServerError(message) }
            )
            hostServer = server
            server.start()
        } else {
            val connection = ClientCallConnection(
                scope = scope,
                hostAddress = link.hostAddress,
                port = CALL_PORT,
                localDeviceId = localDeviceId,
                localName = { currentLocalName() },
                onState = { state -> handleClientState(state) },
                onAudio = { frame -> localAudio?.enqueuePlayback(frame) },
                onReady = { handleClientReady() },
                onDisconnected = { handleClientDisconnected() },
                onError = { message -> handleClientError(message) }
            )
            clientConnection = connection
            connection.start()
        }
    }

    private fun stopNetwork() {
        val server = hostServer
        hostServer = null
        server?.stop()

        val client = clientConnection
        clientConnection = null
        client?.stop()

        reconcileLocalAudio(false)
    }

    private fun handleHostServerReady() {
        _callState.update { current ->
            if (!current.isGroupOwner) current
            else current.copy(
                transportReady = true,
                connectedToGroup = true,
                errorMessage = null,
                statusMessage = null
            )
        }
    }

    private fun handleHostServerError(message: String) {
        _callState.update { current ->
            if (!current.isGroupOwner) current
            else current.copy(
                transportReady = false,
                errorMessage = message
            )
        }
    }

    private fun handleHostSnapshot(snapshot: HostCallServer.Snapshot) {
        val current = _callState.value
        if (!current.isGroupOwner) return

        val participants = buildList {
            add(
                CallParticipant(
                    deviceId = localDeviceId,
                    displayName = currentLocalName(),
                    isHost = true,
                    inCall = snapshot.callActive && snapshot.hostJoined,
                    muted = snapshot.hostMuted
                )
            )
            snapshot.clients.forEach { client ->
                add(
                    CallParticipant(
                        deviceId = client.deviceId,
                        displayName = client.displayName,
                        isHost = false,
                        inCall = snapshot.callActive && client.joined,
                        muted = client.muted
                    )
                )
            }
        }
        val localInCall = snapshot.callActive && snapshot.hostJoined
        _callState.update { state ->
            if (!state.isGroupOwner) state
            else state.copy(
                transportReady = true,
                connectedToGroup = true,
                callActive = snapshot.callActive,
                localInCall = localInCall,
                localMuted = snapshot.hostMuted,
                participants = participants,
                statusMessage = null
            )
        }
        reconcileLocalAudio(localInCall)
    }

    private fun handleClientReady() {
        _callState.update { current ->
            if (current.isGroupOwner) current
            else current.copy(
                transportReady = true,
                connectedToGroup = true,
                errorMessage = null,
                statusMessage = null
            )
        }
    }

    private fun handleClientError(message: String) {
        _callState.update { current ->
            if (current.isGroupOwner) current else current.copy(errorMessage = message)
        }
    }

    private fun handleClientConnectedState(state: CallControl.State) {
        val current = _callState.value
        if (current.isGroupOwner) return
        val local = state.participants.firstOrNull { it.deviceId == localDeviceId }
        val localInCall = state.callActive && local?.inCall == true
        val localMuted = if (localInCall) current.localMuted else false
        _callState.update { existing ->
            if (existing.isGroupOwner) existing
            else existing.copy(
                transportReady = true,
                connectedToGroup = true,
                callActive = state.callActive,
                localInCall = localInCall,
                localMuted = localMuted,
                participants = state.participants,
                statusMessage = null
            )
        }
        reconcileLocalAudio(localInCall)
    }

    private fun handleClientState(state: CallControl.State) {
        handleClientConnectedState(state)
    }

    private fun handleClientDisconnected() {
        _callState.update { current ->
            if (current.isGroupOwner) current
            else current.copy(
                transportReady = false,
                localInCall = false,
                localMuted = false,
                errorMessage = "Voice link lost. Reconnecting...",
                participants = current.participants.map { participant ->
                    if (participant.deviceId == localDeviceId) {
                        participant.copy(inCall = false, muted = false)
                    } else {
                        participant
                    }
                }
            )
        }
        reconcileLocalAudio(false)
    }

    @Synchronized
    private fun reconcileLocalAudio(desiredInCall: Boolean) {
        val existing = localAudio
        if (desiredInCall) {
            if (existing != null) {
                existing.setMuted(_callState.value.localMuted)
                existing.setSpeakerOn(_callState.value.speakerOn)
                return
            }
            if (!hasMicPermission()) {
                reportMicrophonePermissionDenied()
                leaveBecauseAudioUnavailable()
                return
            }
            val state = _callState.value
            val audio = LocalCallAudio(
                context = appContext,
                scope = scope,
                onMicFrame = { frame -> handleLocalMicFrame(frame) },
                onError = { message -> handleAudioError(message) }
            )
            audio.setSpeakerOn(state.speakerOn)
            audio.setMuted(state.localMuted)
            if (audio.start()) {
                localAudio = audio
                startVoiceService()
            } else {
                _callState.update {
                    it.copy(errorMessage = "Unable to start call audio. Check microphone permission.")
                }
                leaveBecauseAudioUnavailable()
            }
        } else if (existing != null) {
            localAudio = null
            existing.stop()
            stopVoiceService()
        }
    }

    private fun leaveBecauseAudioUnavailable() {
        val state = _callState.value
        if (!state.localInCall) return
        scope.launch {
            if (state.isGroupOwner) {
                hostServer?.leaveHost()
            } else {
                clientConnection?.leave()
                _callState.update { current ->
                    if (current.isGroupOwner) current
                    else current.copy(localInCall = false, localMuted = false)
                }
                reconcileLocalAudio(false)
            }
        }
    }

    private fun handleAudioError(message: String) {
        scope.launch {
            val state = _callState.value
            if (!state.localInCall) {
                _callState.update { it.copy(errorMessage = message) }
                return@launch
            }
            if (state.isGroupOwner) {
                hostServer?.leaveHost()
            } else {
                clientConnection?.leave()
                _callState.update { current ->
                    if (current.isGroupOwner) current
                    else current.copy(localInCall = false, localMuted = false)
                }
                reconcileLocalAudio(false)
            }
            _callState.update {
                it.copy(errorMessage = "Call audio stopped: $message")
            }
        }
    }

    private fun handleLocalMicFrame(frame: ByteArray) {
        val state = _callState.value
        if (!state.localInCall || state.localMuted) return
        if (state.isGroupOwner) {
            hostServer?.submitHostMic(frame)
        } else {
            clientConnection?.sendMic(frame)
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    private fun currentLocalName(): String =
        transport.sessionState.value.localDeviceName.ifBlank { "This phone" }

    private fun startVoiceService() {
        runCatching {
            ContextCompat.startForegroundService(
                appContext,
                Intent(appContext, VoiceCallService::class.java)
            )
        }
    }

    private fun stopVoiceService() {
        runCatching {
            appContext.stopService(Intent(appContext, VoiceCallService::class.java))
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: VoiceCallManager? = null

        fun getInstance(context: Context): VoiceCallManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: VoiceCallManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
