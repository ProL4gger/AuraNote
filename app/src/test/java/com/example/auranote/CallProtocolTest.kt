package com.example.auranote

import com.example.auranote.call.CALL_FRAME_BYTES
import com.example.auranote.call.CALL_FRAME_SAMPLES
import com.example.auranote.call.CallControl
import com.example.auranote.call.CallParticipant
import com.example.auranote.call.PcmJitterBuffer
import com.example.auranote.call.decodeCallControl
import com.example.auranote.call.encodeCallControl
import com.example.auranote.call.mixPcm16
import com.example.auranote.call.readCallPacket
import com.example.auranote.call.writeCallPacket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.random.Random

class CallProtocolTest {

    @Test
    fun controlMessagesRoundTripThroughJson() {
        val state = CallControl.State(
            callActive = true,
            participants = listOf(
                CallParticipant("host", "Host phone", isHost = true, inCall = true),
                CallParticipant("client-1", "Alice", inCall = true, muted = true)
            )
        )
        val decoded = decodeCallControl(encodeCallControl(state))
        assertEquals(state, decoded)

        assertEquals(CallControl.StartCall, decodeCallControl(encodeCallControl(CallControl.StartCall)))
        assertEquals(
            CallControl.SetJoined(joined = true),
            decodeCallControl(encodeCallControl(CallControl.SetJoined(true)))
        )
        assertEquals(
            CallControl.Hello("id", "name"),
            decodeCallControl(encodeCallControl(CallControl.Hello("id", "name")))
        )
    }

    @Test
    fun packetsRoundTripAndRejectOversizedLengths() {
        val bytes = ByteArrayOutputStream()
        val output = DataOutputStream(bytes)
        val audio = ByteArray(CALL_FRAME_BYTES) { index -> (index % 127).toByte() }
        writeCallPacket(output, 2, audio)

        val input = DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
        val packet = readCallPacket(input)
        assertNotNull(packet)
        assertEquals(2, packet!!.type)
        assertArrayEquals(audio, packet.payload)
        assertNull(readCallPacket(input))

        val bad = ByteArrayOutputStream()
        DataOutputStream(bad).apply {
            writeInt(Int.MAX_VALUE)
            writeByte(1)
        }
        val failed = runCatching {
            readCallPacket(DataInputStream(ByteArrayInputStream(bad.toByteArray())))
        }
        assertTrue(failed.isFailure)
    }

    @Test
    fun mixPcm16SumsClampsAndHandlesSilence() {
        val silent = mixPcm16(emptyList())
        assertEquals(CALL_FRAME_BYTES, silent.size)
        assertTrue(silent.all { it == 0.toByte() })

        val a = pcmFrame { 1000 }
        val b = pcmFrame { -300 }
        assertArrayEquals(pcmFrame { 700 }, mixPcm16(listOf(a, b)))

        val loud = pcmFrame { 30_000 }
        assertArrayEquals(pcmFrame { Short.MAX_VALUE.toInt() }, mixPcm16(listOf(loud, loud)))
        val quiet = pcmFrame { -30_000 }
        assertArrayEquals(pcmFrame { Short.MIN_VALUE.toInt() }, mixPcm16(listOf(quiet, quiet)))
    }

    @Test
    fun mixPcm16HandlesRandomSignedSamples() {
        val random = Random(42)
        val aShorts = IntArray(CALL_FRAME_SAMPLES) { random.nextInt(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()) }
        val bShorts = IntArray(CALL_FRAME_SAMPLES) { random.nextInt(-8000, 8000) }
        val mixed = mixPcm16(listOf(shortFrame(aShorts), shortFrame(bShorts)))
        for (i in 0 until CALL_FRAME_SAMPLES) {
            val expected = (aShorts[i] + bShorts[i])
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            val low = mixed[i * 2].toInt() and 0xFF
            val high = mixed[i * 2 + 1].toInt()
            assertEquals(expected, (high shl 8) or low)
        }
    }

    @Test
    fun jitterBufferDropsOldestWhenFullAndIgnoresBadSizes() {
        val buffer = PcmJitterBuffer(capacity = 2)
        val f1 = pcmFrame { 1 }
        val f2 = pcmFrame { 2 }
        val f3 = pcmFrame { 3 }
        buffer.offer(f1)
        buffer.offer(ByteArray(10))
        buffer.offer(f2)
        buffer.offer(f3)
        assertArrayEquals(f2, buffer.poll())
        assertArrayEquals(f3, buffer.poll())
        assertNull(buffer.poll())
    }

    private fun pcmFrame(sample: () -> Int): ByteArray =
        shortFrame(IntArray(CALL_FRAME_SAMPLES) { sample().coerceIn(-32768, 32767) })

    private fun shortFrame(samples: IntArray): ByteArray {
        val bytes = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val sample = samples[i]
            bytes[i * 2] = (sample and 0xFF).toByte()
            bytes[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        return bytes
    }
}
