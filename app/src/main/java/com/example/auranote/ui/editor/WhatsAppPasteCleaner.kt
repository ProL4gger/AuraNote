package com.example.auranote.ui.editor

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

private const val W = "[\\s\\u00A0\\u202F\\u200E\\u200F]"
private const val DATE = "(?:\\d{1,4}[./-]\\d{1,2}(?:[./-]\\d{2,4})?|\\d{1,2}$W+[A-Za-z]{3,9}$W+\\d{2,4})"
private const val TIME = "\\d{1,2}:\\d{2}(?::\\d{2})?(?:$W*[AaPp]\\.?$W*[Mm]\\.?)?"
private const val TIMESTAMP = "(?:$DATE$W*[,،]?$W*$TIME|$TIME$W*[,،]?$W*$DATE)"

// [7/22, 22:46] Anant Mohta: message
private val BRACKET_HEADER = Regex(
    "^$W*(?:\\[$TIMESTAMP\\]|\\($TIMESTAMP\\))$W*(?:[^:\\n]{1,80}?:$W*)?"
)

// [10:30 AM] Alice: message
private val BRACKET_TIME_HEADER = Regex(
    "^$W*\\[$TIME\\]$W*[^:\\n]{1,80}?:$W*"
)

// 22/07/2026, 22:46 - Alice: message
private val DASH_HEADER = Regex(
    "^$W*$TIMESTAMP$W+[-–—]$W*(?:[^:\\n]{1,80}?:$W*)?"
)

// 18:21, 8/30/2026 Ada Lovelace: message
private val WEB_HEADER = Regex(
    "^$W*$TIMESTAMP$W+[^:\\n]{1,80}?:$W*"
)

private val STANDALONE_BRACKET = Regex(
    "^$W*(?:\\[$TIMESTAMP\\]|\\($TIMESTAMP\\))$W*$"
)
private val STANDALONE_DATE_TIME = Regex("^$W*$TIMESTAMP$W*$")
private val STANDALONE_DATE_TIME_DASH = Regex("^$W*$TIMESTAMP$W+[-–—]$W*$")
private val STANDALONE_BRACKET_TIME = Regex("^$W*\\[$TIME\\]$W*$")
private val STANDALONE_TIME_ONLY = Regex("^$W*$TIME$W*$")

private data class StagedLine(
    val text: String,
    val headerStripped: Boolean = false,
    val standaloneTimestamp: Boolean = false,
    val standaloneTimeOnly: Boolean = false
)

/**
 * Cleans timestamps and sender prefixes added by WhatsApp when multiple messages are copied.
 * Returns the input unchanged when it does not look like a WhatsApp multi-message paste.
 */
fun sanitizeWhatsAppChatPaste(text: String): String {
    if (text.isEmpty()) return text
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val lines = normalized.split('\n')

    var headerCount = 0
    var standaloneTimestampCount = 0
    var standaloneTimeOnlyCount = 0

    val staged = lines.map { line ->
        val withoutHeader = stripInlineHeader(line)
        when {
            withoutHeader != null -> {
                headerCount++
                StagedLine(text = withoutHeader, headerStripped = true)
            }

            STANDALONE_BRACKET.matches(line) ||
                    STANDALONE_DATE_TIME.matches(line) ||
                    STANDALONE_DATE_TIME_DASH.matches(line) -> {
                standaloneTimestampCount++
                StagedLine(text = "", standaloneTimestamp = true)
            }

            STANDALONE_BRACKET_TIME.matches(line) -> {
                standaloneTimestampCount++
                StagedLine(text = "", standaloneTimestamp = true)
            }

            STANDALONE_TIME_ONLY.matches(line) -> {
                standaloneTimeOnlyCount++
                StagedLine(text = line, standaloneTimeOnly = true)
            }

            else -> StagedLine(text = line)
        }
    }

    val detected = headerCount > 0 ||
            standaloneTimestampCount > 0 ||
            standaloneTimeOnlyCount >= 2
    if (!detected) return text

    val output = mutableListOf<String>()
    for (line in staged) {
        when {
            line.standaloneTimestamp -> Unit
            line.standaloneTimeOnly -> Unit
            line.headerStripped && line.text.isEmpty() -> Unit
            else -> output.add(line.text)
        }
    }
    return output.joinToString("\n")
}

private fun stripInlineHeader(line: String): String? {
    val patterns = listOf(BRACKET_HEADER, BRACKET_TIME_HEADER, DASH_HEADER, WEB_HEADER)
    for (pattern in patterns) {
        val match = pattern.find(line) ?: continue
        return line.substring(match.range.last + 1)
    }
    return null
}

/**
 * If [incoming] contains a freshly pasted multi-character chunk that looks like a WhatsApp
 * multi-message copy, returns [incoming] with the timestamps/sender prefixes removed and the
 * selection adjusted. Returns null when no paste cleanup is needed.
 */
fun cleanPastedInput(previous: TextFieldValue, incoming: TextFieldValue): TextFieldValue? {
    if (previous.text == incoming.text) return null
    val oldText = previous.text
    val newText = incoming.text

    var prefix = 0
    val minLength = minOf(oldText.length, newText.length)
    while (prefix < minLength && oldText[prefix] == newText[prefix]) {
        prefix++
    }
    var suffix = 0
    val maxSuffix = minOf(oldText.length - prefix, newText.length - prefix)
    while (
        suffix < maxSuffix &&
        oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]
    ) {
        suffix++
    }

    val insertedEnd = newText.length - suffix
    if (insertedEnd <= prefix) return null
    val inserted = newText.substring(prefix, insertedEnd)
    if (inserted.length < 4) return null

    val cleaned = sanitizeWhatsAppChatPaste(inserted)
    if (cleaned == inserted) return null

    val cleanedText = buildString(oldText.length + cleaned.length) {
        append(oldText, 0, prefix)
        append(cleaned)
        append(newText, insertedEnd, newText.length)
    }

    fun mapPosition(pos: Int): Int = when {
        pos <= prefix -> pos
        pos >= insertedEnd -> pos + (cleaned.length - inserted.length)
        else -> prefix + (pos - prefix).coerceAtMost(cleaned.length)
    }

    val selection = TextRange(
        mapPosition(incoming.selection.start).coerceIn(0, cleanedText.length),
        mapPosition(incoming.selection.end).coerceIn(0, cleanedText.length)
    )
    return TextFieldValue(
        text = cleanedText,
        selection = selection
    )
}
