package com.example.auranote

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.example.auranote.ui.editor.cleanPastedInput
import com.example.auranote.ui.editor.sanitizeWhatsAppChatPaste
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WhatsAppPasteCleanerTest {

    @Test
    fun stripsBracketedTimestampAndSenderFromEachMessage() {
        val pasted = """
            [7/22, 22:46] Anant Mohta: Milk
            [7/22, 22:46] Anant Mohta: Eggs
            [7/22, 22:47] Anant Mohta: Bread
        """.trimIndent()

        assertEquals(
            "Milk\nEggs\nBread",
            sanitizeWhatsAppChatPaste(pasted)
        )
    }

    @Test
    fun preservesMultilineMessageContent() {
        val pasted = """
            [1/2/27, 9:15 AM] Alice: Milk
            [1/2/27, 9:15 AM] Alice: Eggs
              - brown
            [1/2/27, 9:16 AM] Bob: Bread
        """.trimIndent()

        assertEquals(
            "Milk\nEggs\n  - brown\nBread",
            sanitizeWhatsAppChatPaste(pasted)
        )
    }

    @Test
    fun stripsAndroidExportStyleHeaders() {
        val pasted = """
            22/07/2026, 22:46 - Alice: Milk
            22/07/2026, 22:47 - Alice: Eggs
        """.trimIndent()

        assertEquals("Milk\nEggs", sanitizeWhatsAppChatPaste(pasted))
    }

    @Test
    fun stripsWhatsAppWebSharingStyleHeaders() {
        val pasted = """
            18:21, 8/30/2026 Ada Lovelace: Milk
            18:22, 8/30/2026 Ada Lovelace: Eggs
        """.trimIndent()

        assertEquals("Milk\nEggs", sanitizeWhatsAppChatPaste(pasted))
    }

    @Test
    fun stripsStandaloneTimestampLines() {
        val pasted = "Milk\n[7/22, 22:46]\nEggs\n7/22/2026, 22:47\nBread"
        assertEquals("Milk\nEggs\nBread", sanitizeWhatsAppChatPaste(pasted))
    }

    @Test
    fun stripsRepeatedTimeOnlyLines() {
        val pasted = "10:30 AM\nMilk\n10:31 AM\nEggs"
        assertEquals("Milk\nEggs", sanitizeWhatsAppChatPaste(pasted))
    }

    @Test
    fun handlesNarrowNoBreakSpaceBeforeAmPm() {
        val pasted = "[1/2/27, 9:15\u202FAM] Alice: Milk"
        assertEquals("Milk", sanitizeWhatsAppChatPaste(pasted))
    }

    @Test
    fun leavesOrdinaryPastedTextUntouched() {
        val pasted = "Milk\nEggs\nBread"
        assertEquals(pasted, sanitizeWhatsAppChatPaste(pasted))
        assertEquals("Meeting at 10:30 AM", sanitizeWhatsAppChatPaste("Meeting at 10:30 AM"))
    }

    @Test
    fun cleansPastedChunkAtCursorAndMovesSelection() {
        val previous = TextFieldValue("Shopping:\n", TextRange(10))
        val pastedText = "Shopping:\n[1/2/27, 9:15 AM] Alice: Milk\n[1/2/27, 9:16 AM] Alice: Eggs"
        val incoming = TextFieldValue(pastedText, TextRange(pastedText.length))

        val cleaned = cleanPastedInput(previous, incoming)

        assertEquals("Shopping:\nMilk\nEggs", cleaned?.text)
        assertEquals(TextRange(19), cleaned?.selection)
    }

    @Test
    fun cleansPastedChunkInMiddleOfExistingText() {
        val previous = TextFieldValue("abXXcd", TextRange(4))
        val pasted = "[1/2/27, 9:15 AM] Alice: Milk"
        val incoming = TextFieldValue("abXX$pasted" + "cd", TextRange(4 + pasted.length))

        val cleaned = cleanPastedInput(previous, incoming)

        assertEquals("abXXMilkcd", cleaned?.text)
        assertEquals(TextRange(8), cleaned?.selection)
    }

    @Test
    fun returnsNullWhenPasteNeedsNoCleanup() {
        val previous = TextFieldValue("Milk\n", TextRange(5))
        val incoming = TextFieldValue("Milk\nEggs\n", TextRange(10))
        assertNull(cleanPastedInput(previous, incoming))
    }
}
