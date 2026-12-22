package com.example.auranote.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val SyncJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
    classDiscriminator = "type"
}

@Serializable
sealed class SyncMessage {
    abstract val senderId: String
}

@Serializable
@SerialName("snapshot")
data class FullNoteSnapshot(
    override val senderId: String,
    val note: Note
) : SyncMessage()

@Serializable
@SerialName("title")
data class UpdateTitle(
    override val senderId: String,
    val noteId: String,
    val title: String,
    val updatedAt: Long
) : SyncMessage()

@Serializable
@SerialName("upsert_block")
data class UpsertBlock(
    override val senderId: String,
    val noteId: String,
    val block: NoteBlock,
    val index: Int
) : SyncMessage()

@Serializable
@SerialName("text_html")
data class UpdateTextBlockHtml(
    override val senderId: String,
    val noteId: String,
    val blockId: String,
    val html: String,
    val updatedAt: Long
) : SyncMessage()

@Serializable
@SerialName("text_font")
data class UpdateTextBlockFont(
    override val senderId: String,
    val noteId: String,
    val blockId: String,
    val font: NoteFontFamily,
    val updatedAt: Long
) : SyncMessage()

@Serializable
@SerialName("checklist_checked")
data class UpdateChecklistChecked(
    override val senderId: String,
    val noteId: String,
    val blockId: String,
    val isChecked: Boolean,
    val updatedAt: Long
) : SyncMessage()

@Serializable
@SerialName("checklist_text")
data class UpdateChecklistText(
    override val senderId: String,
    val noteId: String,
    val blockId: String,
    val text: String,
    val updatedAt: Long
) : SyncMessage()

@Serializable
@SerialName("block_indent")
data class UpdateBlockIndent(
    override val senderId: String,
    val noteId: String,
    val blockId: String,
    val indentLevel: Int,
    val updatedAt: Long
) : SyncMessage()

@Serializable
@SerialName("delete_block")
data class DeleteBlock(
    override val senderId: String,
    val noteId: String,
    val blockId: String
) : SyncMessage()

fun SyncMessage.targetsNote(noteId: String): Boolean = when (this) {
    is FullNoteSnapshot -> note.id == noteId
    is UpdateTitle -> this.noteId == noteId
    is UpsertBlock -> this.noteId == noteId
    is UpdateTextBlockHtml -> this.noteId == noteId
    is UpdateTextBlockFont -> this.noteId == noteId
    is UpdateChecklistChecked -> this.noteId == noteId
    is UpdateChecklistText -> this.noteId == noteId
    is UpdateBlockIndent -> this.noteId == noteId
    is DeleteBlock -> this.noteId == noteId
}

/**
 * Applies a remote SyncMessage onto an existing local Note.
 * Returns the updated Note, or null if the message should be ignored.
 */
fun Note.applySyncMessage(message: SyncMessage): Note? {
    if (!message.targetsNote(id) || !isShared) return null

    return when (message) {
        is FullNoteSnapshot -> {
            val remote = message.note
            val mergedTitle = when {
                remote.updatedAt > updatedAt -> remote.title
                remote.updatedAt == updatedAt && remote.title > title -> remote.title
                else -> title
            }
            val localById = blocks.associateBy { it.id }
            val mergedBlocks = blocks.map { localBlock ->
                val remoteBlock = remote.blocks.firstOrNull { it.id == localBlock.id }
                    ?: return@map localBlock
                if (remoteBlock.updatedAt > localBlock.updatedAt) remoteBlock else localBlock
            }.toMutableList()

            for (remoteBlock in remote.blocks) {
                if (remoteBlock.id !in localById) {
                    mergedBlocks.add(remoteBlock)
                }
            }

            val merged = copy(
                title = mergedTitle,
                blocks = mergedBlocks.ifEmpty { listOf(TextBlock()) },
                isShared = true,
                updatedAt = maxOf(updatedAt, remote.updatedAt)
            )
            if (merged == this) null else merged
        }

        is UpdateTitle -> {
            if (title == message.title) null
            else copy(
                title = message.title,
                updatedAt = maxOf(updatedAt, message.updatedAt)
            )
        }

        is UpsertBlock -> {
            val list = blocks.toMutableList()
            val existingIdx = list.indexOfFirst { it.id == message.block.id }
            if (existingIdx >= 0) {
                val existing = list[existingIdx]
                if (message.block.updatedAt < existing.updatedAt) return null
                if (existing == message.block) return null
                list[existingIdx] = message.block
            } else {
                val insertAt = message.index.coerceIn(0, list.size)
                list.add(insertAt, message.block)
            }
            copy(blocks = list, updatedAt = maxOf(updatedAt, message.block.updatedAt))
        }

        is UpdateTextBlockHtml -> {
            var changed = false
            val updatedBlocks = blocks.map { block ->
                if (block is TextBlock && block.id == message.blockId &&
                    block.html != message.html && message.updatedAt >= block.updatedAt
                ) {
                    changed = true
                    block.copy(html = message.html, updatedAt = message.updatedAt)
                } else {
                    block
                }
            }
            if (!changed) null
            else copy(blocks = updatedBlocks, updatedAt = maxOf(updatedAt, message.updatedAt))
        }

        is UpdateTextBlockFont -> {
            var changed = false
            val updatedBlocks = blocks.map { block ->
                if (block is TextBlock && block.id == message.blockId &&
                    block.defaultFont != message.font
                ) {
                    changed = true
                    block.copy(
                        defaultFont = message.font,
                        updatedAt = maxOf(block.updatedAt, message.updatedAt)
                    )
                } else {
                    block
                }
            }
            if (!changed) null
            else copy(blocks = updatedBlocks, updatedAt = maxOf(updatedAt, message.updatedAt))
        }

        is UpdateChecklistChecked -> {
            var changed = false
            val updatedBlocks = blocks.map { block ->
                if (block is ChecklistItemBlock && block.id == message.blockId &&
                    block.isChecked != message.isChecked
                ) {
                    changed = true
                    block.copy(
                        isChecked = message.isChecked,
                        updatedAt = maxOf(block.updatedAt, message.updatedAt)
                    )
                } else {
                    block
                }
            }
            if (!changed) null
            else copy(blocks = updatedBlocks, updatedAt = maxOf(updatedAt, message.updatedAt))
        }

        is UpdateChecklistText -> {
            var changed = false
            val updatedBlocks = blocks.map { block ->
                if (block is ChecklistItemBlock && block.id == message.blockId &&
                    block.text != message.text && message.updatedAt >= block.updatedAt
                ) {
                    changed = true
                    block.copy(text = message.text, updatedAt = message.updatedAt)
                } else {
                    block
                }
            }
            if (!changed) null
            else copy(blocks = updatedBlocks, updatedAt = maxOf(updatedAt, message.updatedAt))
        }

        is UpdateBlockIndent -> {
            val clamped = message.indentLevel.coerceIn(0, MAX_INDENT_LEVEL)
            var changed = false
            val updatedBlocks = blocks.map { block ->
                if (block.id != message.blockId || block.indentLevel == clamped) {
                    block
                } else {
                    changed = true
                    val nextTs = maxOf(block.updatedAt, message.updatedAt)
                    when (block) {
                        is TextBlock -> block.copy(indentLevel = clamped, updatedAt = nextTs)
                        is ChecklistItemBlock -> block.copy(indentLevel = clamped, updatedAt = nextTs)
                    }
                }
            }
            if (!changed) null
            else copy(blocks = updatedBlocks, updatedAt = maxOf(updatedAt, message.updatedAt))
        }

        is DeleteBlock -> {
            val remaining = blocks.filterNot { it.id == message.blockId }
            if (remaining.size == blocks.size) null
            else copy(
                blocks = remaining.ifEmpty { listOf(TextBlock()) },
                updatedAt = System.currentTimeMillis()
            )
        }
    }
}