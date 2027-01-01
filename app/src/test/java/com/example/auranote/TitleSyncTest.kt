package com.example.auranote

import com.example.auranote.data.local.toDomainNote
import com.example.auranote.data.local.toEntity
import com.example.auranote.data.model.CrdtText
import com.example.auranote.data.model.FullNoteSnapshot
import com.example.auranote.data.model.Note
import com.example.auranote.data.model.TextBlock
import com.example.auranote.data.model.applySyncMessage
import com.example.auranote.data.model.resolveTitleCrdt
import org.junit.Assert.assertEquals
import org.junit.Test

class TitleSyncTest {

    @Test
    fun reconnectSnapshotDoesNotDuplicateEditedTitle() {
        val host = Note(
            id = "note-1",
            title = "Hello",
            titleCrdt = CrdtText.seed("Hello"),
            blocks = listOf(TextBlock(id = "block-1")),
            isShared = true
        )
        val client = host.copy()

        val hostTitleEngine = CrdtText(host.resolveTitleCrdt())
        hostTitleEngine.applyLocalText("Hello world", "host-site")
        val editedHost = host.copy(
            title = hostTitleEngine.toPlainText(),
            titleCrdt = hostTitleEngine.snapshot()
        )

        val syncedClient = client.applySyncMessage(
            FullNoteSnapshot(senderId = "host-site", note = editedHost)
        ) ?: client
        assertEquals("Hello world", syncedClient.title)

        // Simulate closing/reopening the note: the note is loaded back from the database.
        val reloadedClient = syncedClient.toEntity().toDomainNote()
        assertEquals(syncedClient.titleCrdt, reloadedClient.titleCrdt)

        // Reconnect: host pushes its snapshot again and the client merges it.
        val afterReconnect = reloadedClient.applySyncMessage(
            FullNoteSnapshot(senderId = "host-site", note = editedHost)
        ) ?: reloadedClient
        assertEquals("Hello world", afterReconnect.title)
    }
}
