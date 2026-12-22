package com.example.auranote.ui.notes

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.auranote.data.local.NoteRepository
import com.example.auranote.data.model.Note
import com.example.auranote.data.model.previewText
import com.example.auranote.p2p.NoteSyncCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class NotesListViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = NoteRepository.getInstance(application)
    private val syncCoordinator = NoteSyncCoordinator.getInstance(application)

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val notes: StateFlow<List<Note>> = combine(
        repository.observeNotes(),
        _searchQuery
    ) { allNotes, query ->
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            allNotes
        } else {
            allNotes.filter { note ->
                note.title.contains(trimmed, ignoreCase = true) ||
                        note.previewText(maxLines = 20).contains(trimmed, ignoreCase = true)
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun createNote(onCreated: (String) -> Unit) {
        viewModelScope.launch {
            val newNote = repository.createLocalNote()
            onCreated(newNote.id)
        }
    }

    fun setNoteShared(noteId: String, isShared: Boolean) {
        viewModelScope.launch {
            repository.setNoteShared(noteId, isShared)
            if (isShared) {
                syncCoordinator.shareNoteByIdAsync(noteId)
            }
        }
    }

    fun deleteNote(noteId: String) {
        viewModelScope.launch {
            repository.deleteNote(noteId)
        }
    }
}