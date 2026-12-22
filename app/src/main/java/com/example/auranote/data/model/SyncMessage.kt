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
@SerialName("title_crdt")
data class TitleCrdtOps(
    override val senderId: String,
    val noteId: String,
    val ops: List<CrdtOp>,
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
@SerialName("text_crdt")
data class TextBlockCrdtOps(
    override val senderId: String,
    val noteId: String,
    val blockId: String,
    val ops: List<CrdtOp>,
    val updatedAt: Long
) : SyncMessage()

@Serializable
@SerialName("canvas_formatting")
data class UpdateCanvasFormatting(
    override val senderId: String,
    val noteId: String,
    val blockId: String,
    val formatting: CanvasFormatting,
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

// --- ADD START ---
@Serializable
@SerialName("checklist_crdt")
data class ChecklistCrdtOps(
    override val senderId: String,
    val noteId: String,
    val blockId: String,
    val ops: List<CrdtOp>,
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
    is TitleCrdtOps -> this.noteId == noteId
    is UpsertBlock -> this.noteId == noteId
    is UpdateTextBlockHtml -> this.noteId == noteId
    is TextBlockCrdtOps -> this.noteId == noteId
    is UpdateCanvasFormatting -> this.noteId == noteId
    is UpdateTextBlockFont -> this.noteId == noteId
    is UpdateChecklistChecked -> this.noteId == noteId
    is UpdateChecklistText -> this.noteId == noteId
    is ChecklistCrdtOps -> this.noteId == noteId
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
            val titleEngine = CrdtText(resolveTitleCrdt())
            titleEngine.mergeSnapshot(remote.resolveTitleCrdt())
            val mergedTitleCrdt = titleEngine.snapshot()
            val mergedTitle = titleEngine.toPlainText()

            val localById = blocks.associateBy { it.id }
            val mergedBlocks = blocks.map { localBlock ->
                val remoteBlock = remote.blocks.firstOrNull { it.id == localBlock.id }
                    ?: return@map localBlock
                when {
                    localBlock is TextBlock && remoteBlock is TextBlock -> {
                        val localCrdtSnapshot = localBlock.resolveTextCrdt()
                        val remoteCrdtSnapshot = remoteBlock.resolveTextCrdt()
                        val textEngine = CrdtText(localCrdtSnapshot)
                        textEngine.mergeSnapshot(remoteCrdtSnapshot)
                        val mergedCrdtSnapshot = textEngine.snapshot()
                        val mergedPlain = textEngine.toPlainText()

                        val takeRemoteHtml = when {
                            remoteBlock.htmlUpdatedAt > localBlock.htmlUpdatedAt -> true
                            remoteBlock.htmlUpdatedAt == localBlock.htmlUpdatedAt ->
                                remoteBlock.html > localBlock.html
                            else -> false
                        }
                        val baseHtml = if (takeRemoteHtml) remoteBlock.html else localBlock.html
                        val baseNodes = if (takeRemoteHtml) remoteCrdtSnapshot.nodes else localCrdtSnapshot.nodes
                        val mergedHtml = HtmlTextPatcher.applyCrdtDiff(
                            html = baseHtml,
                            oldNodes = baseNodes,
                            newNodes = mergedCrdtSnapshot.nodes
                        )
                        val newer = if (remoteBlock.updatedAt > localBlock.updatedAt) remoteBlock else localBlock
                        val takeRemoteFmt = when {
                            remoteBlock.formattingUpdatedAt > localBlock.formattingUpdatedAt -> true
                            remoteBlock.formattingUpdatedAt == localBlock.formattingUpdatedAt ->
                                remoteBlock.canvasFormatting.spans.size > localBlock.canvasFormatting.spans.size
                            else -> false
                        }
                        val baseFmt = if (takeRemoteFmt) remoteBlock.canvasFormatting else localBlock.canvasFormatting
                        val baseFmtNodes = if (takeRemoteFmt) remoteCrdtSnapshot.nodes else localCrdtSnapshot.nodes
                        val remappedFmt = CanvasFormattingOps.remapForCrdt(
                            formatting = baseFmt,
                            oldNodes = baseFmtNodes,
                            newNodes = mergedCrdtSnapshot.nodes
                        )
                        val mergedAlignments = if (takeRemoteFmt) {
                            localBlock.canvasFormatting.lineAlignments + remoteBlock.canvasFormatting.lineAlignments
                        } else {
                            remoteBlock.canvasFormatting.lineAlignments + localBlock.canvasFormatting.lineAlignments
                        }
                        localBlock.copy(
                            html = if (mergedHtml.isEmpty() && mergedPlain.isNotEmpty()) {
                                HtmlTextPatcher.plainTextToHtml(mergedPlain)
                            } else {
                                mergedHtml
                            },
                            defaultFont = newer.defaultFont,
                            textCrdt = mergedCrdtSnapshot,
                            htmlUpdatedAt = maxOf(localBlock.htmlUpdatedAt, remoteBlock.htmlUpdatedAt),
                            canvasFormatting = remappedFmt.copy(lineAlignments = mergedAlignments),
                            formattingUpdatedAt = maxOf(localBlock.formattingUpdatedAt, remoteBlock.formattingUpdatedAt),
                            indentLevel = newer.indentLevel,
                            updatedAt = maxOf(localBlock.updatedAt, remoteBlock.updatedAt)
                        )
                    }

                    localBlock is ChecklistItemBlock && remoteBlock is ChecklistItemBlock -> {
                        val textEngine = CrdtText(localBlock.resolveTextCrdt())
                        textEngine.mergeSnapshot(remoteBlock.resolveTextCrdt())
                        val mergedCrdtSnapshot = textEngine.snapshot()
                        val newer = if (remoteBlock.updatedAt > localBlock.updatedAt) remoteBlock else localBlock
                        localBlock.copy(
                            text = textEngine.toPlainText(),
                            isChecked = newer.isChecked,
                            textCrdt = mergedCrdtSnapshot,
                            indentLevel = newer.indentLevel,
                            updatedAt = maxOf(localBlock.updatedAt, remoteBlock.updatedAt)
                        )
                    }

                    else -> if (remoteBlock.updatedAt > localBlock.updatedAt) remoteBlock else localBlock
                }
            }.toMutableList()

            for (remoteBlock in remote.blocks) {
                if (remoteBlock.id !in localById) {
                    mergedBlocks.add(remoteBlock)
                }
            }

            val merged = copy(
                title = mergedTitle,
                titleCrdt = mergedTitleCrdt,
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
                titleCrdt = CrdtText.seed(message.title),
                updatedAt = maxOf(updatedAt, message.updatedAt)
            )
        }

        is TitleCrdtOps -> {
            if (message.ops.isEmpty()) return null
            val engine = CrdtText(resolveTitleCrdt())
            if (!engine.applyRemoteOps(message.ops)) return null
            copy(
                title = engine.toPlainText(),
                titleCrdt = engine.snapshot(),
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
                    message.updatedAt >= block.htmlUpdatedAt
                ) {
                    val crdtSnapshot = block.resolveTextCrdt()
                    val crdtPlain = CrdtText(crdtSnapshot).toPlainText()
                    val incomingPlain = message.html.htmlToEditablePlainText()
                    val safeHtml = if (incomingPlain == crdtPlain) {
                        message.html
                    } else {
                        HtmlTextPatcher.patchToPlainText(message.html, crdtPlain)
                    }
                    if (safeHtml != block.html || message.updatedAt > block.htmlUpdatedAt) {
                        changed = true
                        block.copy(
                            html = safeHtml,
                            htmlUpdatedAt = maxOf(block.htmlUpdatedAt, message.updatedAt),
                            updatedAt = maxOf(block.updatedAt, message.updatedAt)
                        )
                    } else {
                        block
                    }
                } else {
                    block
                }
            }
            if (!changed) null
            else copy(blocks = updatedBlocks, updatedAt = maxOf(updatedAt, message.updatedAt))
        }

        is TextBlockCrdtOps -> {
            if (message.ops.isEmpty()) return null
            var changed = false
            val updatedBlocks = blocks.map { block ->
                if (block is TextBlock && block.id == message.blockId) {
                    val oldSnapshot = block.resolveTextCrdt()
                    val engine = CrdtText(oldSnapshot)
                    if (!engine.applyRemoteOps(message.ops)) {
                        block
                    } else {
                        changed = true
                        val newSnapshot = engine.snapshot()
                        val patchedHtml = HtmlTextPatcher.applyCrdtDiff(
                            html = block.html,
                            oldNodes = oldSnapshot.nodes,
                            newNodes = newSnapshot.nodes
                        )
                        val remappedFormatting = CanvasFormattingOps.remapForCrdt(
                            formatting = block.canvasFormatting,
                            oldNodes = oldSnapshot.nodes,
                            newNodes = newSnapshot.nodes
                        )
                        block.copy(
                            html = patchedHtml,
                            textCrdt = newSnapshot,
                            canvasFormatting = remappedFormatting,
                            updatedAt = maxOf(block.updatedAt, message.updatedAt)
                        )
                    }
                } else {
                    block
                }
            }
            if (!changed) null
            else copy(blocks = updatedBlocks, updatedAt = maxOf(updatedAt, message.updatedAt))
        }

        is UpdateCanvasFormatting -> {
            var changed = false
            val updatedBlocks = blocks.map { block ->
                if (block is TextBlock && block.id == message.blockId &&
                    message.updatedAt >= block.formattingUpdatedAt
                ) {
                    val plainLen = CrdtText(block.resolveTextCrdt()).toPlainText().length
                    val sanitized = CanvasFormattingOps.sanitize(message.formatting, plainLen)
                    if (sanitized != block.canvasFormatting || message.updatedAt > block.formattingUpdatedAt) {
                        changed = true
                        block.copy(
                            canvasFormatting = sanitized,
                            formattingUpdatedAt = maxOf(block.formattingUpdatedAt, message.updatedAt),
                            updatedAt = maxOf(block.updatedAt, message.updatedAt)
                        )
                    } else {
                        block
                    }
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
                    block.copy(
                        text = message.text,
                        textCrdt = CrdtText.seed(message.text),
                        updatedAt = message.updatedAt
                    )
                } else {
                    block
                }
            }
            if (!changed) null
            else copy(blocks = updatedBlocks, updatedAt = maxOf(updatedAt, message.updatedAt))
        }

        is ChecklistCrdtOps -> {
            if (message.ops.isEmpty()) return null
            var changed = false
            val updatedBlocks = blocks.map { block ->
                if (block is ChecklistItemBlock && block.id == message.blockId) {
                    val engine = CrdtText(block.resolveTextCrdt())
                    if (!engine.applyRemoteOps(message.ops)) {
                        block
                    } else {
                        changed = true
                        block.copy(
                            text = engine.toPlainText(),
                            textCrdt = engine.snapshot(),
                            updatedAt = maxOf(block.updatedAt, message.updatedAt)
                        )
                    }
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