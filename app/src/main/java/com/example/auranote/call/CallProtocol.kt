package com.example.auranote.call

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException

const val CALL_PORT = 8989
const val CALL_SAMPLE_RATE = 16_000
const val CALL_FRAME_SAMPLES = 320
const val CALL_FRAME_BYTES = CALL_FRAME_SAMPLES * 2

val CallJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
    classDiscriminator = "type"
}

@Serializable
data class CallParticipant(
    val deviceId: String,
    val displayName: String,
    val isHost: Boolean = false,
    val inCall: Boolean = false,
    val muted: Boolean = false
)

@Serializable
sealed interface CallControl {
    @Serializable
    @SerialName("hello")
    data class Hello(
        val deviceId: String,
        val displayName: String
    ) : CallControl

    @Serializable
    @SerialName("start")
    data object StartCall : CallControl

    @Serializable
    @SerialName("set_joined")
    data class SetJoined(
        val joined: Boolean
    ) : CallControl

    @Serializable
    @SerialName("set_muted")
    data class SetMuted(
        val muted: Boolean
    ) : CallControl

    @Serializable
    @SerialName("leave")
    data object LeaveCall : CallControl

    @Serializable
    @SerialName("state")
    data class State(
        val callActive: Boolean,
        val participants: List<CallParticipant>
    ) : CallControl
}

internal const val PACKET_CONTROL = 1
internal const val PACKET_MIC = 2
internal const val PACKET_MIX = 3
private const val MAX_PACKET_BYTES = 32 * 1024

internal data class CallPacket(
    val type: Int,
    val payload: ByteArray
)

internal fun encodeCallControl(control: CallControl): ByteArray =
    CallJson.encodeToString(CallControl.serializer(), control).toByteArray(Charsets.UTF_8)

internal fun decodeCallControl(payload: ByteArray): CallControl? =
    runCatching {
        CallJson.decodeFromString(
            CallControl.serializer(),
            payload.toString(Charsets.UTF_8)
        )
    }.getOrNull()

internal fun writeCallPacket(
    output: DataOutputStream,
    type: Int,
    payload: ByteArray
) {
    output.writeInt(payload.size)
    output.writeByte(type)
    output.write(payload)
    output.flush()
}

@Throws(IOException::class)
internal fun readCallPacket(input: DataInputStream): CallPacket? {
    val length = try {
        input.readInt()
    } catch (_: EOFException) {
        return null
    }
    if (length < 0 || length > MAX_PACKET_BYTES) {
        throw IOException("Invalid call packet length: $length")
    }
    val type = try {
        input.readUnsignedByte()
    } catch (_: EOFException) {
        return null
    }
    val payload = ByteArray(length)
    input.readFully(payload)
    return CallPacket(type, payload)
}

/**
 * Small fixed-size jitter buffer: keeps the newest frames when full and returns silence
 * (null) when no frame has arrived for the current 20 ms tick.
 */
internal class PcmJitterBuffer(private val capacity: Int = 4) {
    private val frames = ArrayDeque<ByteArray>()

    @Synchronized
    fun offer(frame: ByteArray) {
        if (frame.size != CALL_FRAME_BYTES) return
        if (frames.size >= capacity) {
            frames.removeFirst()
        }
        frames.addLast(frame.copyOf())
    }

    @Synchronized
    fun poll(): ByteArray? =
        if (frames.isEmpty()) null else frames.removeFirst()

    @Synchronized
    fun clear() {
        frames.clear()
    }
}

/**
 * Mixes mono 16 kHz PCM16 frames by summing samples and clamping to the signed 16-bit range.
 * An empty input list produces a silent frame of the standard call frame size.
 */
internal fun mixPcm16(frames: List<ByteArray>): ByteArray {
    if (frames.isEmpty()) return ByteArray(CALL_FRAME_BYTES)
    val mix = IntArray(CALL_FRAME_SAMPLES)
    for (frame in frames) {
        if (frame.size < CALL_FRAME_BYTES) continue
        for (i in 0 until CALL_FRAME_SAMPLES) {
            val low = frame[i * 2].toInt() and 0xFF
            val high = frame[i * 2 + 1].toInt()
            mix[i] += (high shl 8) or low
        }
    }
    val output = ByteArray(CALL_FRAME_BYTES)
    for (i in 0 until CALL_FRAME_SAMPLES) {
        val clamped = mix[i].coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        output[i * 2] = (clamped and 0xFF).toByte()
        output[i * 2 + 1] = ((clamped shr 8) and 0xFF).toByte()
    }
    return output
}
