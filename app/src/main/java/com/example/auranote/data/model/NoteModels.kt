package com.example.auranote.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

const val MAX_INDENT_LEVEL = 5
const val CHECKLIST_UNCHECKED_CHAR = '\uE001'
const val CHECKLIST_CHECKED_CHAR = '\uE002'
const val BULLET_CHAR = '\uE003'
const val NUMBERED_CHAR = '\uE004'

fun Char.isChecklistMarker(): Boolean =
    this == CHECKLIST_UNCHECKED_CHAR || this == CHECKLIST_CHECKED_CHAR

fun Char.isListMarker(): Boolean =
    isChecklistMarker() || this == BULLET_CHAR || this == NUMBERED_CHAR

fun String.stripListMarkers(): String =
    filterNot { it.isListMarker() }

fun String.stripChecklistMarkers(): String =
    filterNot { it.isChecklistMarker() }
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
    val textCrdt: CrdtTextSnapshot = CrdtTextSnapshot(),
    val htmlUpdatedAt: Long = 0L,
    val canvasFormatting: CanvasFormatting = CanvasFormatting(),
    val formattingUpdatedAt: Long = 0L,
    override val indentLevel: Int = 0,
    override val updatedAt: Long = System.currentTimeMillis()
) : NoteBlock()

@Serializable
@SerialName("checklist")
data class ChecklistItemBlock(
    override val id: String = UUID.randomUUID().toString(),
    val text: String = "",
    val isChecked: Boolean = false,
    val textCrdt: CrdtTextSnapshot = CrdtTextSnapshot(),
    override val indentLevel: Int = 0,
    override val updatedAt: Long = System.currentTimeMillis()
) : NoteBlock()

@Serializable
data class Note(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val titleCrdt: CrdtTextSnapshot = CrdtTextSnapshot(),
    val blocks: List<NoteBlock> = listOf(TextBlock()),
    val isShared: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
private fun CrdtTextSnapshot.isUninitialized(): Boolean =
    nodes.isEmpty() && pendingInserts.isEmpty() && pendingDeletes.isEmpty()

fun Note.resolveTitleCrdt(): CrdtTextSnapshot =
    if (titleCrdt.isUninitialized() && title.isNotEmpty()) CrdtText.seed(title) else titleCrdt

fun TextBlock.resolveTextCrdt(): CrdtTextSnapshot {
    if (!textCrdt.isUninitialized()) return textCrdt
    val plain = html.htmlToEditablePlainText()
    return if (plain.isNotEmpty()) CrdtText.seed(plain) else textCrdt
}

fun ChecklistItemBlock.resolveTextCrdt(): CrdtTextSnapshot =
    if (textCrdt.isUninitialized() && text.isNotEmpty()) CrdtText.seed(text) else textCrdt

fun Note.toCanvasBlock(): TextBlock {
    val firstText = blocks.filterIsInstance<TextBlock>().firstOrNull()
    if (blocks.size == 1 && firstText != null) {
        return if (firstText.textCrdt.isUninitialized() && firstText.html.isNotEmpty()) {
            firstText.copy(textCrdt = firstText.resolveTextCrdt())
        } else {
            firstText
        }
    }

    val combined = blocks.joinToString("\n") { block ->
        when (block) {
            is TextBlock -> {
                if (!block.textCrdt.isUninitialized()) CrdtText(block.textCrdt).toPlainText()
                else block.html.htmlToEditablePlainText()
            }
            is ChecklistItemBlock -> {
                val marker = if (block.isChecked) CHECKLIST_CHECKED_CHAR else CHECKLIST_UNCHECKED_CHAR
                if (block.text.isEmpty()) marker.toString() else "$marker${block.text}"
            }
        }
    }
    val latestTs = blocks.maxOfOrNull { it.updatedAt } ?: updatedAt
    return TextBlock(
        id = firstText?.id ?: blocks.firstOrNull()?.id ?: id,
        html = HtmlTextPatcher.plainTextToHtml(combined),
        defaultFont = firstText?.defaultFont ?: NoteFontFamily.SANS,
        textCrdt = if (combined.isNotEmpty()) CrdtText.seed(combined) else CrdtTextSnapshot(),
        htmlUpdatedAt = latestTs,
        indentLevel = firstText?.indentLevel ?: 0,
        updatedAt = latestTs
    )
}

fun Note.normalizeToCanvas(): Note {
    val single = blocks.singleOrNull() as? TextBlock
    if (single != null && (!single.textCrdt.isUninitialized() || single.html.isEmpty())) {
        return this
    }
    return copy(blocks = listOf(toCanvasBlock()))
}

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
            is TextBlock -> {
                val raw = if (!block.textCrdt.isUninitialized()) {
                    CrdtText(block.textCrdt).toPlainText()
                } else {
                    block.html.stripHtml()
                }
                raw.stripListMarkers().isBlank()
            }
            is ChecklistItemBlock -> block.text.isBlank()
        }
    }
}

fun Note.previewText(maxLines: Int = 4): String {
    val lines = blocks.flatMap { block ->
        when (block) {
            is TextBlock -> {
                val raw = if (!block.textCrdt.isUninitialized()) {
                    CrdtText(block.textCrdt).toPlainText()
                } else {
                    block.html.stripHtml()
                }
                var runningNumber = 0
                raw.lines().mapNotNull { line ->
                    val first = line.firstOrNull()
                    if (first != null && first.isListMarker()) {
                        var idx = 0
                        var anyChecked = false
                        while (idx < line.length && line[idx].isListMarker()) {
                            if (line[idx] == CHECKLIST_CHECKED_CHAR) anyChecked = true
                            idx++
                        }
                        val content = line.substring(idx).stripListMarkers()
                            .replace(WhitespaceRegex, " ").trim()
                        val prefix = when {
                            first.isChecklistMarker() -> {
                                runningNumber = 0
                                if (anyChecked) "☑ " else "☐ "
                            }
                            first == BULLET_CHAR -> {
                                runningNumber = 0
                                "• "
                            }
                            else -> {
                                runningNumber++
                                "$runningNumber. "
                            }
                        }
                        if (content.isEmpty()) null else "$prefix$content"
                    } else {
                        runningNumber = 0
                        line.stripListMarkers().replace(WhitespaceRegex, " ").trim()
                            .ifEmpty { null }
                    }
                }
            }
            is ChecklistItemBlock -> {
                val content = block.text.trim()
                if (content.isEmpty()) emptyList()
                else listOf(if (block.isChecked) "☑ $content" else "☐ $content")
            }
        }
    }
    return lines.take(maxLines).joinToString("\n")
}