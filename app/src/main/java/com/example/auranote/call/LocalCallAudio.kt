package com.example.auranote.call

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Log
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Local microphone capture and earpiece/speaker playback for the Wi-Fi Direct voice call.
 * Audio is 16 kHz mono PCM16 in 20 ms frames, using Android's voice-communication path
 * (platform echo cancellation/noise suppression where available).
 */
class LocalCallAudio(
    context: Context,
    private val scope: CoroutineScope,
    private val onMicFrame: (ByteArray) -> Unit,
    private val onError: (String) -> Unit
) {
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)

    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var effects: List<AudioEffect> = emptyList()
    private var captureJob: Job? = null
    private var playbackJob: Job? = null
    private val playbackQueue = LinkedBlockingQueue<ByteArray>(8)
    private val silenceFrame = ByteArray(CALL_FRAME_BYTES)

    @Volatile
    private var running = false

    @Volatile
    private var muted = false

    @Volatile
    private var speakerOn = false

    @Volatile
    private var pausedForFocus = false

    private var audioFocusRequest: AudioFocusRequest? = null

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                pausedForFocus = true
                if (running) {
                    onError("Audio focus was taken by another app.")
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                pausedForFocus = true
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                pausedForFocus = false
            }
        }
    }

    @Synchronized
    fun start(): Boolean {
        if (running) return true

        val recordFormat = AudioFormat.Builder()
            .setSampleRate(CALL_SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val trackFormat = AudioFormat.Builder()
            .setSampleRate(CALL_SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        val minRecordBuffer = AudioRecord.getMinBufferSize(
            CALL_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val minTrackBuffer = AudioTrack.getMinBufferSize(
            CALL_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minRecordBuffer <= 0 || minTrackBuffer <= 0) {
            onError("Audio device does not support 16 kHz voice capture.")
            return false
        }

        val newRecord = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(recordFormat)
                .setBufferSizeInBytes(maxOf(minRecordBuffer, CALL_FRAME_BYTES * 8))
                .build()
        } catch (error: Throwable) {
            onError("Unable to open microphone: ${error.message ?: "permission denied"}")
            return false
        }

        if (newRecord.state != AudioRecord.STATE_INITIALIZED) {
            newRecord.release()
            onError("Microphone could not be initialized.")
            return false
        }

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val newTrack = try {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(trackFormat)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(minTrackBuffer, CALL_FRAME_BYTES * 6))
                .build()
        } catch (error: Throwable) {
            newRecord.release()
            onError("Unable to open call audio output: ${error.message ?: "unavailable"}")
            return false
        }

        if (newTrack.state != AudioTrack.STATE_INITIALIZED) {
            newRecord.release()
            newTrack.release()
            onError("Call audio output could not be initialized.")
            return false
        }

        try {
            pausedForFocus = false
            audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
            applyRoute()
            if (!requestAudioFocus()) {
                throw IllegalStateException("audio focus unavailable")
            }
            enableVoiceProcessing(newRecord.audioSessionId)
            newRecord.startRecording()
            newTrack.play()
        } catch (error: Throwable) {
            abandonAudioFocus()
            effects.forEach { runCatching { it.release() } }
            effects = emptyList()
            runCatching { newRecord.release() }
            runCatching { newTrack.release() }
            runCatching { audioManager?.clearCommunicationDevice() }
            runCatching { audioManager?.mode = AudioManager.MODE_NORMAL }
            onError("Unable to start call audio: ${error.message ?: "unknown error"}")
            return false
        }

        record = newRecord
        track = newTrack
        running = true
        playbackQueue.clear()
        captureJob = scope.launch(Dispatchers.IO) { captureLoop(newRecord) }
        playbackJob = scope.launch(Dispatchers.IO) { playbackLoop(newTrack) }
        Log.i(TAG, "call audio started (speaker=$speakerOn)")
        return true
    }

    fun setMuted(value: Boolean) {
        muted = value
    }

    fun setSpeakerOn(value: Boolean) {
        speakerOn = value
        if (running) {
            applyRoute()
        }
    }

    fun enqueuePlayback(frame: ByteArray) {
        if (!running || frame.size != CALL_FRAME_BYTES) return
        if (!playbackQueue.offer(frame)) {
            playbackQueue.poll()
            playbackQueue.offer(frame)
        }
    }

    @Synchronized
    fun stop() {
        if (!running && record == null && track == null) return
        running = false
        captureJob?.cancel()
        playbackJob?.cancel()
        captureJob = null
        playbackJob = null
        playbackQueue.clear()

        val oldRecord = record
        val oldTrack = track
        record = null
        track = null

        runCatching { oldRecord?.stop() }
        runCatching { oldTrack?.stop() }
        effects.forEach { effect ->
            runCatching { effect.enabled = false }
            runCatching { effect.release() }
        }
        effects = emptyList()
        runCatching { oldRecord?.release() }
        runCatching { oldTrack?.release() }
        abandonAudioFocus()
        pausedForFocus = false
        runCatching { audioManager?.clearCommunicationDevice() }
        runCatching { audioManager?.mode = AudioManager.MODE_NORMAL }
        Log.i(TAG, "call audio stopped")
    }

    private fun requestAudioFocus(): Boolean {
        val manager = audioManager ?: return true
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attrs)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()
        audioFocusRequest = request
        return manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        val manager = audioManager
        val request = audioFocusRequest
        audioFocusRequest = null
        if (manager != null && request != null) {
            runCatching { manager.abandonAudioFocusRequest(request) }
        }
    }

    private fun enableVoiceProcessing(audioSessionId: Int) {
        val enabled = mutableListOf<AudioEffect>()
        if (AcousticEchoCanceler.isAvailable()) {
            runCatching {
                AcousticEchoCanceler.create(audioSessionId)?.let { effect ->
                    effect.enabled = true
                    enabled.add(effect)
                }
            }
        }
        if (NoiseSuppressor.isAvailable()) {
            runCatching {
                NoiseSuppressor.create(audioSessionId)?.let { effect ->
                    effect.enabled = true
                    enabled.add(effect)
                }
            }
        }
        if (AutomaticGainControl.isAvailable()) {
            runCatching {
                AutomaticGainControl.create(audioSessionId)?.let { effect ->
                    effect.enabled = true
                    enabled.add(effect)
                }
            }
        }
        effects = enabled
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun applyRoute() {
        val manager = audioManager ?: return
        val devices = runCatching { manager.availableCommunicationDevices }.getOrElse { emptyList() }
        val preferredTypes = if (speakerOn) {
            listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        } else {
            listOf(
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            )
        }
        for (type in preferredTypes) {
            val device = devices.firstOrNull { it.type == type } ?: continue
            val selected = runCatching { manager.setCommunicationDevice(device) }
                .getOrDefault(false)
            if (selected) {
                Log.i(TAG, "call audio route type=$type")
                return
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun captureLoop(audioRecord: AudioRecord) {
        val frame = ByteArray(CALL_FRAME_BYTES)
        try {
            while (currentCoroutineContext().isActive && running) {
                var filled = 0
                while (filled < frame.size && running && currentCoroutineContext().isActive) {
                    val read = audioRecord.read(
                        frame,
                        filled,
                        frame.size - filled,
                        AudioRecord.READ_BLOCKING
                    )
                    if (read < 0) {
                        if (running) onError("Microphone read failed ($read).")
                        return
                    }
                    if (read > 0) filled += read
                }
                if (filled == frame.size && running && !muted && !pausedForFocus) {
                    onMicFrame(frame.copyOf())
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            if (running) onError("Microphone error: ${error.message ?: "unknown"}")
        }
    }

    private suspend fun playbackLoop(audioTrack: AudioTrack) {
        try {
            while (currentCoroutineContext().isActive && running) {
                val frame = if (pausedForFocus) {
                    playbackQueue.clear()
                    silenceFrame
                } else {
                    playbackQueue.poll(60, TimeUnit.MILLISECONDS) ?: silenceFrame
                }
                var offset = 0
                while (offset < frame.size && running && currentCoroutineContext().isActive) {
                    val written = audioTrack.write(
                        frame,
                        offset,
                        frame.size - offset,
                        AudioTrack.WRITE_BLOCKING
                    )
                    if (written < 0) {
                        if (running) onError("Audio output failed ($written).")
                        return
                    }
                    if (written == 0) break
                    offset += written
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            if (running) onError("Audio playback error: ${error.message ?: "unknown"}")
        }
    }

    private companion object {
        const val TAG = "AuraNoteCall"
    }
}
