package com.example.auranote.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey val id: String,
    val title: String,
    val titleCrdtJson: String? = null,
    val blocksJson: String,
    val isShared: Boolean,
    val createdAt: Long,
    val updatedAt: Long
)