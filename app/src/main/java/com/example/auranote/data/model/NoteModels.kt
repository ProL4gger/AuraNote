package com.example.auranote.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

const val MAX_INDENT_LEVEL = 5

@Serializable
enum class NoteFontFamily(val label: String) {
    SANS("Sans"),
    SERIF("Serif"),
    MONO("Mono"),
    CURSIVE("Cursive")
}

@Serializable
sealed class NoteBlock {
    abstract val id: String
    abstract val indentLevel: Int
    abstract val updatedAt: Long
}

@Serializable
@SerialName("text")
data class TextBlock(
    override val id: String = UUID.randomUUID().toString(),
    val html: String = "",
    val defaultFont: NoteFontFamily = NoteFontFamily.SANS,
    override val indentLevel: Int = 0,
    override val updatedAt: Long = System.currentTimeMillis()
) : NoteBlock()

@Serializable
@SerialName("checklist")
data class ChecklistItemBlock(
    override val id: String = UUID.randomUUID().toString(),
    val text: String = "",
    val isChecked: Boolean = false,
    override val indentLevel: Int = 0,
    override val updatedAt: Long = System.currentTimeMillis()
) : NoteBlock()

@Serializable
data class Note(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val blocks: List<NoteBlock> = listOf(TextBlock()),
    val isShared: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

private val HtmlTagRegex = Regex("<[^>]*>")
private val WhitespaceRegex = Regex("\\s+")

private fun String.stripHtml(): String = this
    .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
    .replace(Regex("</(p|div|li|h[1-6])>", RegexOption.IGNORE_CASE), "\n")
    .replace(HtmlTagRegex, "")
    .replace("&nbsp;", " ")
    .replace("&amp;", "&")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .trim()

fun Note.isEmptyDraft(): Boolean {
    if (title.isNotBlank()) return false
    return blocks.all { block ->
        when (block) {
            is TextBlock -> block.html.stripHtml().isEmpty()
            is ChecklistItemBlock -> block.text.isBlank()
        }
    }
}

fun Note.previewText(maxLines: Int = 4): String {
    val lines = blocks.flatMap { block ->
        when (block) {
            is TextBlock -> block.html
                .stripHtml()
                .lines()
                .map { it.replace(WhitespaceRegex, " ").trim() }
                .filter { it.isNotEmpty() }

            is ChecklistItemBlock -> {
                val content = block.text.trim()
                if (content.isEmpty()) emptyList()
                else listOf(if (block.isChecked) "☑ $content" else "☐ $content")
            }
        }
    }
    return lines.take(maxLines).joinToString("\n")
}