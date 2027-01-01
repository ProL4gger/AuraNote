package com.example.auranote.data.local

import android.content.Context
import com.example.auranote.data.model.CrdtTextSnapshot
import com.example.auranote.data.model.Note
import com.example.auranote.data.model.NoteBlock
import com.example.auranote.data.model.SyncJson
import com.example.auranote.data.model.TextBlock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer

private val blocksSerializer = ListSerializer(NoteBlock.serializer())
private val titleCrdtSerializer = CrdtTextSnapshot.serializer()

internal fun NoteEntity.toDomainNote(): Note {
    val decodedBlocks = runCatching {
        SyncJson.decodeFromString(blocksSerializer, blocksJson)
    }.getOrElse { listOf(TextBlock(updatedAt = updatedAt)) }
        .ifEmpty { listOf(TextBlock(updatedAt = updatedAt)) }

    val decodedTitleCrdt = titleCrdtJson?.let { json ->
        runCatching { SyncJson.decodeFromString(titleCrdtSerializer, json) }.getOrNull()
    } ?: CrdtTextSnapshot()

    return Note(
        id = id,
        title = title,
        titleCrdt = decodedTitleCrdt,
        blocks = decodedBlocks,
        isShared = isShared,
        createdAt = createdAt,
        updatedAt = updatedAt
    )
}

internal fun Note.toEntity(): NoteEntity = NoteEntity(
    id = id,
    title = title,
    titleCrdtJson = SyncJson.encodeToString(titleCrdtSerializer, titleCrdt),
    blocksJson = SyncJson.encodeToString(blocksSerializer, blocks),
    isShared = isShared,
    createdAt = createdAt,
    updatedAt = updatedAt
)

class NoteRepository private constructor(private val noteDao: NoteDao) {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun observeNotes(): Flow<List<Note>> =
        noteDao.observeAllNotes().map { entities -> entities.map { it.toDomainNote() } }

    suspend fun getNote(id: String): Note? = noteDao.getNoteById(id)?.toDomainNote()

    suspend fun createLocalNote(): Note {
        val now = System.currentTimeMillis()
        val note = Note(
            blocks = listOf(TextBlock(updatedAt = now)),
            isShared = false,
            createdAt = now,
            updatedAt = now
        )
        noteDao.upsertNote(note.toEntity())
        return note
    }

    suspend fun saveNote(note: Note) {
        noteDao.upsertNote(note.toEntity())
    }

    fun saveNoteAsync(note: Note) {
        ioScope.launch {
            noteDao.upsertNote(note.toEntity())
        }
    }

    suspend fun setNoteShared(id: String, isShared: Boolean) {
        noteDao.setNoteShared(id, isShared)
    }

    fun setNoteSharedAsync(id: String, isShared: Boolean) {
        ioScope.launch {
            noteDao.setNoteShared(id, isShared)
        }
    }

    suspend fun deleteNote(id: String) {
        noteDao.deleteNoteById(id)
    }

    fun deleteNoteAsync(id: String) {
        ioScope.launch {
            noteDao.deleteNoteById(id)
        }
    }

    suspend fun getSharedNotes(): List<Note> =
        noteDao.getSharedNotes().map { it.toDomainNote() }

    companion object {
        @Volatile
        private var INSTANCE: NoteRepository? = null

        fun getInstance(context: Context): NoteRepository {
            return INSTANCE ?: synchronized(this) {
                val db = AuraNoteDatabase.getInstance(context)
                INSTANCE ?: NoteRepository(db.noteDao()).also { INSTANCE = it }
            }
        }
    }
}