package com.example.auranote

import com.example.auranote.data.model.CrdtText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextCrdtTest {

    @Test
    fun concurrentInsertsAtSamePositionConverge() {
        val seed = CrdtText.seed("Hi ")
        val a = CrdtText(seed)
        val b = CrdtText(seed)

        val opsA = a.applyLocalText("Hi cat", "site-a")
        val opsB = b.applyLocalText("Hi dog", "site-b")

        a.applyRemoteOps(opsB)
        b.applyRemoteOps(opsA)

        assertEquals("Hi dogcat", a.toPlainText())
        assertEquals(a.toPlainText(), b.toPlainText())
    }

    @Test
    fun concurrentInsertAndDeleteConverge() {
        val seed = CrdtText.seed("hello world")
        val a = CrdtText(seed)
        val b = CrdtText(seed)

        val opsA = a.applyLocalText("hello AuraNote", "site-a")
        val opsB = b.applyLocalText("hello world!", "site-b")

        a.applyRemoteOps(opsB)
        b.applyRemoteOps(opsA)

        assertEquals("hello AuraNote!", a.toPlainText())
        assertEquals(a.toPlainText(), b.toPlainText())
    }

    @Test
    fun duplicateAndOutOfOrderOpsAreIdempotentAndConverge() {
        val seed = CrdtText.seed("ab")
        val a = CrdtText(seed)
        val b = CrdtText(seed)

        val ops = a.applyLocalText("abcd", "site-a")
        b.applyRemoteOps(listOf(ops[1], ops[0], ops[1], ops[0]))

        assertEquals("abcd", b.toPlainText())
        assertTrue(b.snapshot().pendingInserts.isEmpty())
    }

    @Test
    fun deleteBeforeInsertBuffersProperly() {
        val a = CrdtText()
        val b = CrdtText()

        val insertOps = a.applyLocalText("X", "site-a")
        val deleteOps = a.applyLocalText("", "site-a")

        b.applyRemoteOps(deleteOps)
        b.applyRemoteOps(insertOps)

        assertEquals("", b.toPlainText())
        assertTrue(b.snapshot().pendingDeletes.isEmpty())
    }

    @Test
    fun legacySeedAvoidsDuplication() {
        val a = CrdtText(CrdtText.seed("Hello"))
        val b = CrdtText(CrdtText.seed("Hello"))

        a.applyLocalText("Hello!", "site-a")
        b.applyLocalText("Say Hello", "site-b")

        val snapA = a.snapshot()
        val snapB = b.snapshot()
        a.mergeSnapshot(snapB)
        b.mergeSnapshot(snapA)

        assertEquals("Say Hello!", a.toPlainText())
        assertEquals(a.toPlainText(), b.toPlainText())
    }

    @Test
    fun cursorAnchorStaysStableAcrossRemoteEdits() {
        val a = CrdtText(CrdtText.seed("ab"))
        val b = CrdtText(CrdtText.seed("ab"))
        val anchor = a.captureCursor(1)

        val insertBefore = b.applyLocalText("Xab", "site-b")
        a.applyRemoteOps(insertBefore)
        assertEquals(2, a.resolveCursor(anchor))

        val deleteAnchor = b.applyLocalText("Xb", "site-b")
        a.applyRemoteOps(deleteAnchor)
        assertEquals(1, a.resolveCursor(anchor))
    }

    @Test
    fun surrogatePairEmojiEditReplacesWholePair() {
        val a = CrdtText(CrdtText.seed("a\uD83D\uDE00"))
        val b = CrdtText(CrdtText.seed("a\uD83D\uDE00"))

        val ops = a.applyLocalText("a\uD83D\uDE01", "site-a")
        assertEquals(4, ops.size)

        b.applyRemoteOps(ops)
        assertEquals("a\uD83D\uDE01", b.toPlainText())
    }
}