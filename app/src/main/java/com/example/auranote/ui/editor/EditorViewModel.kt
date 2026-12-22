package com.example.auranote.ui.editor

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.auranote.data.local.NoteRepository
import com.example.auranote.data.model.ChecklistItemBlock
import com.example.auranote.data.model.DeleteBlock
import com.example.auranote.data.model.MAX_INDENT_LEVEL
import com.example.auranote.data.model.Note
import com.example.auranote.data.model.NoteBlock
import com.example.auranote.data.model.NoteFontFamily
import com.example.auranote.data.model.SyncMessage
import com.example.auranote.data.model.TextBlock
import com.example.auranote.data.model.UpdateBlockIndent
import com.example.auranote.data.model.UpdateChecklistChecked
import com.example.auranote.data.model.UpdateChecklistText
import com.example.auranote.data.model.UpdateTextBlockFont
import com.example.auranote.data.model.UpdateTextBlockHtml
import com.example.auranote.data.model.UpdateTitle
import com.example.auranote.data.model.UpsertBlock
import com.example.auranote.data.model.applySyncMessage
import com.example.auranote.data.model.isEmptyDraft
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

    private var saveJob: Job? = null
    private var titleBroadcastJob: Job? = null
    private val checklistBroadcastJobs = mutableMapOf<String, Job>()
    private var discardedEmptyNote = false

    init {
        viewModelScope.launch {
            val loaded = repository.getNote(noteId)
            _note.value = loaded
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

    private fun flushPendingTextBroadcasts() {
        val current = _note.value ?: return
        if (titleBroadcastJob?.isActive == true) {
            titleBroadcastJob?.cancel()
            titleBroadcastJob = null
            if (current.isShared) {
                syncCoordinator.broadcastAsync(
                    UpdateTitle(
                        senderId = syncCoordinator.localDeviceId,
                        noteId = current.id,
                        title = current.title,
                        updatedAt = current.updatedAt
                    )
                )
            }
        }
        val pendingChecklistIds = checklistBroadcastJobs.filterValues { it.isActive }.keys.toList()
        for (blockId in pendingChecklistIds) {
            checklistBroadcastJobs.remove(blockId)?.cancel()
            val item = current.blocks.firstOrNull { it.id == blockId } as? ChecklistItemBlock ?: continue
            if (current.isShared) {
                syncCoordinator.broadcastAsync(
                    UpdateChecklistText(
                        senderId = syncCoordinator.localDeviceId,
                        noteId = current.id,
                        blockId = item.id,
                        text = item.text,
                        updatedAt = item.updatedAt
                    )
                )
            }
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
        flushPendingTextBroadcasts()
        if (saveJob?.isActive == true) {
            saveJob?.cancel()
            saveJob = null
            _note.value?.let { repository.saveNoteAsync(it) }
        }
    }

    fun flushAndClose() {
        flushPendingTextBroadcasts()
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
        flushPendingTextBroadcasts()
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

    fun updateTitle(title: String) {
        val now = System.currentTimeMillis()
        val updated = mutateNote { current ->
            if (current.title == title) current
            else current.copy(title = title, updatedAt = now)
        } ?: return

        titleBroadcastJob?.cancel()
        titleBroadcastJob = viewModelScope.launch {
            delay(150)
            broadcastIfShared(
                UpdateTitle(
                    senderId = syncCoordinator.localDeviceId,
                    noteId = updated.id,
                    title = title,
                    updatedAt = now
                )
            )
        }
    }

    fun updateTextBlockHtml(
        blockId: String,
        html: String,
        flushImmediately: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        val updated = mutateNote { current ->
            var changed = false
            val updatedBlocks = current.blocks.map { block ->
                if (block is TextBlock && block.id == blockId && block.html != html) {
                    changed = true
                    block.copy(html = html, updatedAt = now)
                } else {
                    block
                }
            }
            if (!changed) current else current.copy(blocks = updatedBlocks, updatedAt = now)
        } ?: return

        if (flushImmediately) {
            saveJob?.cancel()
            saveJob = null
            repository.saveNoteAsync(updated)
        }

        broadcastIfShared(
            UpdateTextBlockHtml(
                senderId = syncCoordinator.localDeviceId,
                noteId = updated.id,
                blockId = blockId,
                html = html,
                updatedAt = now
            )
        )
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

    fun updateChecklistText(blockId: String, text: String) {
        val now = System.currentTimeMillis()
        val updated = mutateNote { current ->
            var changed = false
            val updatedBlocks = current.blocks.map { block ->
                if (block is ChecklistItemBlock && block.id == blockId && block.text != text) {
                    changed = true
                    block.copy(text = text, updatedAt = now)
                } else {
                    block
                }
            }
            if (!changed) current else current.copy(blocks = updatedBlocks, updatedAt = now)
        } ?: return

        checklistBroadcastJobs[blockId]?.cancel()
        checklistBroadcastJobs[blockId] = viewModelScope.launch {
            delay(150)
            broadcastIfShared(
                UpdateChecklistText(
                    senderId = syncCoordinator.localDeviceId,
                    noteId = updated.id,
                    blockId = blockId,
                    text = text,
                    updatedAt = now
                )
            )
        }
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
        checklistBroadcastJobs.remove(blockId)?.cancel()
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