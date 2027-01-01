package com.example.auranote.call

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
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
            audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
            applyRoute()
            enableVoiceProcessing(newRecord.audioSessionId)
            newRecord.startRecording()
            newTrack.play()
        } catch (error: Throwable) {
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
        runCatching { audioManager?.clearCommunicationDevice() }
        runCatching { audioManager?.mode = AudioManager.MODE_NORMAL }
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
    private fun applyRoute() {
        val manager = audioManager ?: return
        val devices = manager.availableCommunicationDevices
        val wantedType = if (speakerOn) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        } else {
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
        }
        val device = devices.firstOrNull { it.type == wantedType }
            ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            ?: devices.firstOrNull()
        if (device != null) {
            runCatching { manager.setCommunicationDevice(device) }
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
                if (filled == frame.size && running && !muted) {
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
                val frame = playbackQueue.poll(60, TimeUnit.MILLISECONDS) ?: silenceFrame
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
}
