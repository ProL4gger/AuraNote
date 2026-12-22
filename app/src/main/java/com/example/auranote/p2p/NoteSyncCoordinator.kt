package com.example.auranote.p2p

import android.content.Context
import com.example.auranote.data.local.NoteRepository
import com.example.auranote.data.model.FullNoteSnapshot
import com.example.auranote.data.model.Note
import com.example.auranote.data.model.SyncMessage
import com.example.auranote.data.model.applySyncMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class NoteSyncCoordinator private constructor(
    context: Context,
    private val repository: NoteRepository,
    private val transport: P2pTransport
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mergeMutex = Mutex()

    val localDeviceId: String = loadOrCreateDeviceId(context.applicationContext)

    private val _appliedRemoteMessages = MutableSharedFlow<SyncMessage>(extraBufferCapacity = 128)
    val appliedRemoteMessages: Flow<SyncMessage> = _appliedRemoteMessages.asSharedFlow()

    init {
        scope.launch {
            transport.incomingMessages.collect { message ->
                if (message.senderId == localDeviceId) return@collect
                applyIncomingMessage(message)
            }
        }
        scope.launch {
            transport.peerJoinedEvents.collect { clientId ->
                pushAllSharedNotes(targetClientId = clientId)
            }
        }
    }

    fun broadcastAsync(message: SyncMessage) {
        scope.launch {
            transport.sendMessage(message)
        }
    }

    fun broadcastSnapshotAsync(note: Note) {
        if (!note.isShared) return
        val snapshot = FullNoteSnapshot(senderId = localDeviceId, note = note)
        broadcastAsync(snapshot)
    }

    fun shareNoteByIdAsync(noteId: String) {
        scope.launch {
            val note = repository.getNote(noteId) ?: return@launch
            if (!note.isShared) return@launch
            transport.sendMessage(FullNoteSnapshot(senderId = localDeviceId, note = note))
        }
    }

    private suspend fun pushAllSharedNotes(targetClientId: String?) {
        val sharedNotes = repository.getSharedNotes()
        for (note in sharedNotes) {
            val snapshot = FullNoteSnapshot(senderId = localDeviceId, note = note)
            if (targetClientId != null) {
                transport.sendMessageToPeer(targetClientId, snapshot)
            } else {
                transport.sendMessage(snapshot)
            }
        }
    }

    private suspend fun applyIncomingMessage(message: SyncMessage) {
        mergeMutex.withLock {
            when (message) {
                is FullNoteSnapshot -> {
                    val existing = repository.getNote(message.note.id)
                    if (existing == null) {
                        val imported = message.note.copy(isShared = true)
                        repository.saveNote(imported)
                        _appliedRemoteMessages.tryEmit(message.copy(note = imported))
                    } else if (existing.isShared) {
                        val merged = existing.applySyncMessage(message) ?: return@withLock
                        repository.saveNote(merged)
                        _appliedRemoteMessages.tryEmit(message.copy(note = merged))
                    }
                }

                else -> {
                    val targetId = message.extractNoteId() ?: return@withLock
                    val existing = repository.getNote(targetId) ?: return@withLock
                    val merged = existing.applySyncMessage(message) ?: return@withLock
                    repository.saveNote(merged)
                    _appliedRemoteMessages.tryEmit(message)
                }
            }
        }
    }

    private fun SyncMessage.extractNoteId(): String? = when (this) {
        is FullNoteSnapshot -> note.id
        is com.example.auranote.data.model.UpdateTitle -> noteId
        is com.example.auranote.data.model.TitleCrdtOps -> noteId
        is com.example.auranote.data.model.UpsertBlock -> noteId
        is com.example.auranote.data.model.UpdateTextBlockHtml -> noteId
        is com.example.auranote.data.model.TextBlockCrdtOps -> noteId
        is com.example.auranote.data.model.UpdateCanvasFormatting -> noteId
        is com.example.auranote.data.model.UpdateTextBlockFont -> noteId
        is com.example.auranote.data.model.UpdateChecklistChecked -> noteId
        is com.example.auranote.data.model.UpdateChecklistText -> noteId
        is com.example.auranote.data.model.ChecklistCrdtOps -> noteId
        is com.example.auranote.data.model.UpdateBlockIndent -> noteId
        is com.example.auranote.data.model.DeleteBlock -> noteId
    }

    private fun loadOrCreateDeviceId(context: Context): String {
        val prefs = context.getSharedPreferences("auranote_prefs", Context.MODE_PRIVATE)
        val existing = prefs.getString("local_device_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString("local_device_id", created).apply()
        return created
    }

    companion object {
        @Volatile
        private var INSTANCE: NoteSyncCoordinator? = null

        fun getInstance(context: Context): NoteSyncCoordinator {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: NoteSyncCoordinator(
                    context = context.applicationContext,
                    repository = NoteRepository.getInstance(context.applicationContext),
                    transport = WifiDirectManager.getInstance(context.applicationContext)
                ).also { INSTANCE = it }
            }
        }
    }
}