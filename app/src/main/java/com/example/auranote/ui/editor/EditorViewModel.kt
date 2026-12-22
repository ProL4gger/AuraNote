package com.example.auranote.ui.editor

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.auranote.data.local.NoteRepository
import com.example.auranote.data.model.ChecklistItemBlock
import com.example.auranote.data.model.ChecklistCrdtOps
import com.example.auranote.data.model.CanvasFormatting
import com.example.auranote.data.model.CanvasFormattingOps
import com.example.auranote.data.model.CrdtOp
import com.example.auranote.data.model.CrdtText
import com.example.auranote.data.model.DeleteBlock
import com.example.auranote.data.model.HtmlTextPatcher
import com.example.auranote.data.model.MAX_INDENT_LEVEL
import com.example.auranote.data.model.Note
import com.example.auranote.data.model.NoteBlock
import com.example.auranote.data.model.NoteFontFamily
import com.example.auranote.data.model.SyncMessage
import com.example.auranote.data.model.TextBlock
import com.example.auranote.data.model.TextBlockCrdtOps
import com.example.auranote.data.model.TitleCrdtOps
import com.example.auranote.data.model.UpdateBlockIndent
import com.example.auranote.data.model.UpdateCanvasFormatting
import com.example.auranote.data.model.UpdateChecklistChecked
import com.example.auranote.data.model.UpdateTextBlockFont
import com.example.auranote.data.model.UpdateTextBlockHtml
import com.example.auranote.data.model.UpsertBlock
import com.example.auranote.data.model.applySyncMessage
import com.example.auranote.data.model.htmlToEditablePlainText
import com.example.auranote.data.model.isEmptyDraft
import com.example.auranote.data.model.normalizeToCanvas
import com.example.auranote.data.model.resolveTextCrdt
import com.example.auranote.data.model.resolveTitleCrdt
import com.example.auranote.data.model.targetsNote
import com.example.auranote.p2p.NoteSyncCoordinator
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class EditorViewModel(
    private val repository: NoteRepository,
    private val syncCoordinator: NoteSyncCoordinator,
    private val noteId: String
) : ViewModel() {

    private val _note = MutableStateFlow<Note?>(null)
    val note: StateFlow<Note?> = _note.asStateFlow()

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    val localDeviceId: String
        get() = syncCoordinator.localDeviceId

    private var saveJob: Job? = null
    private var discardedEmptyNote = false

    init {
        viewModelScope.launch {
            val loaded = repository.getNote(noteId)
            val normalized = loaded?.normalizeToCanvas()
            _note.value = normalized
            if (loaded != null && normalized != null && normalized != loaded) {
                repository.saveNote(normalized)
            }
            _isLoading.value = false
        }
        viewModelScope.launch {
            syncCoordinator.appliedRemoteMessages.collect { message ->
                if (!message.targetsNote(noteId)) return@collect
                _note.update { current ->
                    current?.applySyncMessage(message) ?: current
                }
            }
        }
    }

    private fun mutateNote(transform: (Note) -> Note): Note? {
        var result: Note? = null
        var changed = false
        _note.update { current ->
            if (current == null) return@update null
            val updated = transform(current)
            if (updated == current) {
                result = current
                current
            } else {
                changed = true
                result = updated
                updated
            }
        }
        if (changed) {
            scheduleSave()
        }
        return if (changed) result else null
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(300)
            _note.value?.let { repository.saveNote(it) }
        }
    }

    private fun broadcastIfShared(message: SyncMessage) {
        if (_note.value?.isShared == true) {
            syncCoordinator.broadcastAsync(message)
        }
    }

    fun setShared(isShared: Boolean) {
        val current = _note.value ?: return
        if (current.isShared == isShared) return
        val updated = current.copy(isShared = isShared)
        _note.value = updated
        repository.setNoteSharedAsync(updated.id, isShared)
        if (isShared) {
            syncCoordinator.broadcastSnapshotAsync(updated)
        }
    }

    fun toggleShared(onUpdated: (Boolean) -> Unit = {}) {
        val current = _note.value ?: return
        val nextShared = !current.isShared
        setShared(nextShared)
        onUpdated(nextShared)
    }

    fun flushPendingChanges() {
        if (saveJob?.isActive == true) {
            saveJob?.cancel()
            saveJob = null
            _note.value?.let { repository.saveNoteAsync(it) }
        }
    }

    fun flushAndClose() {
        saveJob?.cancel()
        val current = _note.value ?: return
        if (current.isEmptyDraft() && !current.isShared) {
            discardedEmptyNote = true
            repository.deleteNoteAsync(current.id)
        } else {
            repository.saveNoteAsync(current)
        }
    }

    override fun onCleared() {
        saveJob?.cancel()
        if (!discardedEmptyNote) {
            _note.value?.let { current ->
                if (current.isEmptyDraft() && !current.isShared) {
                    repository.deleteNoteAsync(current.id)
                } else {
                    repository.saveNoteAsync(current)
                }
            }
        }
        super.onCleared()
    }

    fun applyLocalTitleOps(ops: List<CrdtOp>) {
        if (ops.isEmpty()) return
        val now = System.currentTimeMillis()
        val updated = mutateNote { current ->
            val engine = CrdtText(current.resolveTitleCrdt())
            if (!engine.applyRemoteOps(ops)) current
            else current.copy(
                title = engine.toPlainText(),
                titleCrdt = engine.snapshot(),
                updatedAt = now
            )
        } ?: return

        broadcastIfShared(
            TitleCrdtOps(
                senderId = syncCoordinator.localDeviceId,
                noteId = updated.id,
                ops = ops,
                updatedAt = now
            )
        )
    }

    fun applyLocalTextBlockOps(
        blockId: String,
        ops: List<CrdtOp>,
        html: String,
        htmlChanged: Boolean,
        flushImmediately: Boolean = false
    ) {
        if (ops.isEmpty() && !htmlChanged) return
        val now = System.currentTimeMillis()
        var shouldBroadcastHtml = false
        var broadcastHtmlPayload = html

        val updated = mutateNote { current ->
            var changed = false
            val updatedBlocks = current.blocks.map { block ->
                if (block !is TextBlock || block.id != blockId) return@map block

                val oldSnapshot = block.resolveTextCrdt()
                val engine = CrdtText(oldSnapshot)
                val textChanged = ops.isNotEmpty() && engine.applyRemoteOps(ops)
                val newSnapshot = if (textChanged) engine.snapshot() else oldSnapshot
                val crdtPlain = engine.toPlainText()

                val expectedPatchedHtml = if (textChanged) {
                    HtmlTextPatcher.applyCrdtDiff(block.html, oldSnapshot.nodes, newSnapshot.nodes)
                } else {
                    block.html
                }

                val formattingChanged = htmlChanged && if (textChanged) {
                    HtmlTextPatcher.hasFormattingDifference(expectedPatchedHtml, html)
                } else {
                    html != block.html
                }

                val nextHtml = when {
                    htmlChanged && html.htmlToEditablePlainText() == crdtPlain -> html
                    formattingChanged -> HtmlTextPatcher.patchToPlainText(html, crdtPlain)
                    textChanged -> expectedPatchedHtml
                    else -> block.html
                }

                if (!textChanged && !formattingChanged && nextHtml == block.html) {
                    block
                } else {
                    changed = true
                    if (formattingChanged) {
                        shouldBroadcastHtml = true
                        broadcastHtmlPayload = nextHtml
                    }
                    block.copy(
                        html = nextHtml,
                        textCrdt = newSnapshot,
                        htmlUpdatedAt = if (formattingChanged) now else block.htmlUpdatedAt,
                        updatedAt = now
                    )
                }
            }
            if (!changed) current else current.copy(blocks = updatedBlocks, updatedAt = now)
        } ?: return

        if (flushImmediately) {
            saveJob?.cancel()
            saveJob = null
            repository.saveNoteAsync(updated)
        }

        if (ops.isNotEmpty()) {
            broadcastIfShared(
                TextBlockCrdtOps(
                    senderId = syncCoordinator.localDeviceId,
                    noteId = updated.id,
                    blockId = blockId,
                    ops = ops,
                    updatedAt = now
                )
            )
        }
        if (shouldBroadcastHtml) {
            broadcastIfShared(
                UpdateTextBlockHtml(
                    senderId = syncCoordinator.localDeviceId,
                    noteId = updated.id,
                    blockId = blockId,
                    html = broadcastHtmlPayload,
                    updatedAt = now
                )
            )
        }
    }

    fun applyLocalCanvasOps(
        blockId: String,
        ops: List<CrdtOp>,
        formatting: CanvasFormatting? = null
    ): Long? {
        if (ops.isEmpty() && formatting == null) return null
        val now = System.currentTimeMillis()
        var appliedFmtTs: Long? = null

        val updated = mutateNote { current ->
            var changed = false
            val updatedBlocks = current.blocks.map { block ->
                if (block !is TextBlock || block.id != blockId) return@map block
                val engine = CrdtText(block.resolveTextCrdt())
                val textChanged = ops.isNotEmpty() && engine.applyRemoteOps(ops)
                val plain = engine.toPlainText()
                val nextFmt = formatting?.let { CanvasFormattingOps.sanitize(it, plain.length) }
                val fmtChanged = nextFmt != null && nextFmt != block.canvasFormatting

                if (!textChanged && !fmtChanged) {
                    block
                } else {
                    changed = true
                    if (fmtChanged) appliedFmtTs = now
                    block.copy(
                        html = if (textChanged) HtmlTextPatcher.plainTextToHtml(plain) else block.html,
                        textCrdt = if (textChanged) engine.snapshot() else block.textCrdt,
                        canvasFormatting = nextFmt ?: block.canvasFormatting,
                        formattingUpdatedAt = if (fmtChanged) now else block.formattingUpdatedAt,
                        updatedAt = now
                    )
                }
            }
            if (!changed) current else current.copy(blocks = updatedBlocks, updatedAt = now)
        } ?: return null

        if (ops.isNotEmpty()) {
            broadcastIfShared(
                TextBlockCrdtOps(
                    senderId = syncCoordinator.localDeviceId,
                    noteId = updated.id,
                    blockId = blockId,
                    ops = ops,
                    updatedAt = now
                )
            )
        }
        if (appliedFmtTs != null && formatting != null) {
            broadcastIfShared(
                UpdateCanvasFormatting(
                    senderId = syncCoordinator.localDeviceId,
                    noteId = updated.id,
                    blockId = blockId,
                    formatting = formatting,
                    updatedAt = now
                )
            )
        }
        return appliedFmtTs
    }

    fun applyCanvasFormatting(blockId: String, formatting: CanvasFormatting): Long {
        val now = System.currentTimeMillis()
        var sanitizedToSend = formatting
        val updated = mutateNote { current ->
            var changed = false
            val updatedBlocks = current.blocks.map { block ->
                if (block !is TextBlock || block.id != blockId) return@map block
                val plainLen = CrdtText(block.resolveTextCrdt()).toPlainText().length
                val sanitized = CanvasFormattingOps.sanitize(formatting, plainLen)
                sanitizedToSend = sanitized
                if (sanitized == block.canvasFormatting) {
                    block
                } else {
                    changed = true
                    block.copy(
                        canvasFormatting = sanitized,
                        formattingUpdatedAt = now,
                        updatedAt = now
                    )
                }
            }
            if (!changed) current else current.copy(blocks = updatedBlocks, updatedAt = now)
        } ?: return now

        broadcastIfShared(
            UpdateCanvasFormatting(
                senderId = syncCoordinator.localDeviceId,
                noteId = updated.id,
                blockId = blockId,
                formatting = sanitizedToSend,
                updatedAt = now
            )
        )
        return now
    }

    fun updateTextBlockFont(blockId: String, font: NoteFontFamily) {
        val now = System.currentTimeMillis()
        val updated = mutateNote { current ->
            var changed = false
            val updatedBlocks = current.blocks.map { block ->
                if (block is TextBlock && block.id == blockId && block.defaultFont != font) {
                    changed = true
                    block.copy(defaultFont = font, updatedAt = now)
                } else {
                    block
                }
            }
            if (!changed) current else current.copy(blocks = updatedBlocks, updatedAt = now)
        } ?: return

        broadcastIfShared(
            UpdateTextBlockFont(
                senderId = syncCoordinator.localDeviceId,
                noteId = updated.id,
                blockId = blockId,
                font = font,
                updatedAt = now
            )
        )
    }

    fun changeBlockIndent(blockId: String, delta: Int) {
        val now = System.currentTimeMillis()
        var targetIndent = 0
        val updated = mutateNote { current ->
            var changed = false
            val updatedBlocks = current.blocks.map { block ->
                if (block.id != blockId) return@map block
                val newIndent = (block.indentLevel + delta).coerceIn(0, MAX_INDENT_LEVEL)
                if (newIndent == block.indentLevel) return@map block
                changed = true
                targetIndent = newIndent
                when (block) {
                    is TextBlock -> block.copy(indentLevel = newIndent, updatedAt = now)
                    is ChecklistItemBlock -> block.copy(indentLevel = newIndent, updatedAt = now)
                }
            }
            if (!changed) current else current.copy(blocks = updatedBlocks, updatedAt = now)
        } ?: return

        broadcastIfShared(
            UpdateBlockIndent(
                senderId = syncCoordinator.localDeviceId,
                noteId = updated.id,
                blockId = blockId,
                indentLevel = targetIndent,
                updatedAt = now
            )
        )
    }

    fun addTextBlock(afterBlockId: String? = null, indentLevel: Int = 0): String {
        val newBlock = TextBlock(indentLevel = indentLevel.coerceIn(0, MAX_INDENT_LEVEL))
        insertBlock(newBlock, afterBlockId)
        return newBlock.id
    }

    fun addChecklistItem(afterBlockId: String? = null, indentLevel: Int = 0): String {
        val newBlock = ChecklistItemBlock(indentLevel = indentLevel.coerceIn(0, MAX_INDENT_LEVEL))
        insertBlock(newBlock, afterBlockId)
        return newBlock.id
    }

    private fun insertBlock(block: NoteBlock, afterBlockId: String?) {
        val now = System.currentTimeMillis()
        var insertedIndex = 0
        val updated = mutateNote { current ->
            val list = current.blocks.toMutableList()
            val targetIndex = afterBlockId
                ?.let { id -> list.indexOfFirst { it.id == id } }
                ?.takeIf { it >= 0 }
                ?.plus(1)
                ?: list.size
            insertedIndex = targetIndex
            list.add(targetIndex, block)
            current.copy(blocks = list, updatedAt = now)
        } ?: return

        broadcastIfShared(
            UpsertBlock(
                senderId = syncCoordinator.localDeviceId,
                noteId = updated.id,
                block = block,
                index = insertedIndex
            )
        )
    }

    fun applyLocalChecklistOps(blockId: String, ops: List<CrdtOp>) {
        if (ops.isEmpty()) return
        val now = System.currentTimeMillis()
        val updated = mutateNote { current ->
            var changed = false
            val updatedBlocks = current.blocks.map { block ->
                if (block !is ChecklistItemBlock || block.id != blockId) return@map block
                val engine = CrdtText(block.resolveTextCrdt())
                if (!engine.applyRemoteOps(ops)) {
                    block
                } else {
                    changed = true
                    block.copy(
                        text = engine.toPlainText(),
                        textCrdt = engine.snapshot(),
                        updatedAt = now
                    )
                }
            }
            if (!changed) current else current.copy(blocks = updatedBlocks, updatedAt = now)
        } ?: return

        broadcastIfShared(
            ChecklistCrdtOps(
                senderId = syncCoordinator.localDeviceId,
                noteId = updated.id,
                blockId = blockId,
                ops = ops,
                updatedAt = now
            )
        )
    }

    fun toggleChecklistItem(blockId: String, isChecked: Boolean) {
        val now = System.currentTimeMillis()
        val updated = mutateNote { current ->
            var changed = false
            val updatedBlocks = current.blocks.map { block ->
                if (block is ChecklistItemBlock && block.id == blockId && block.isChecked != isChecked) {
                    changed = true
                    block.copy(isChecked = isChecked, updatedAt = now)
                } else {
                    block
                }
            }
            if (!changed) current else current.copy(blocks = updatedBlocks, updatedAt = now)
        } ?: return

        broadcastIfShared(
            UpdateChecklistChecked(
                senderId = syncCoordinator.localDeviceId,
                noteId = updated.id,
                blockId = blockId,
                isChecked = isChecked,
                updatedAt = now
            )
        )
    }

    fun deleteBlock(blockId: String) {
        val now = System.currentTimeMillis()
        var fallbackBlock: TextBlock? = null
        val updated = mutateNote { current ->
            val remaining = current.blocks.filterNot { it.id == blockId }
            val safeBlocks = if (remaining.isEmpty()) {
                val fresh = TextBlock(updatedAt = now)
                fallbackBlock = fresh
                listOf(fresh)
            } else {
                remaining
            }
            current.copy(blocks = safeBlocks, updatedAt = now)
        } ?: return

        broadcastIfShared(
            DeleteBlock(
                senderId = syncCoordinator.localDeviceId,
                noteId = updated.id,
                blockId = blockId
            )
        )
        fallbackBlock?.let { replacement ->
            broadcastIfShared(
                UpsertBlock(
                    senderId = syncCoordinator.localDeviceId,
                    noteId = updated.id,
                    block = replacement,
                    index = 0
                )
            )
        }
    }

    companion object {
        fun factory(context: Context, noteId: String): ViewModelProvider.Factory {
            val appContext = context.applicationContext
            val repository = NoteRepository.getInstance(appContext)
            val syncCoordinator = NoteSyncCoordinator.getInstance(appContext)
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return EditorViewModel(repository, syncCoordinator, noteId) as T
                }
            }
        }
    }
}