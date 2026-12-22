package com.example.auranote.data.model

import kotlinx.serialization.Serializable
import java.util.TreeSet

@Serializable
enum class CanvasAlign { LEFT, CENTER, RIGHT }

@Serializable
data class CanvasStyleSpan(
    val start: Int,
    val end: Int,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val fontSizeSp: Int? = null,
    val colorArgb: Long? = null
) {
    fun hasAnyAttribute(): Boolean =
        bold || italic || underline || strikethrough || fontSizeSp != null || colorArgb != null

    fun sameStyleAs(other: CanvasStyleSpan): Boolean =
        bold == other.bold &&
                italic == other.italic &&
                underline == other.underline &&
                strikethrough == other.strikethrough &&
                fontSizeSp == other.fontSizeSp &&
                colorArgb == other.colorArgb
}

@Serializable
data class CanvasFormatting(
    val spans: List<CanvasStyleSpan> = emptyList(),
    val lineAlignments: Map<String, CanvasAlign> = emptyMap()
)

data class CanvasTypingStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val fontSizeSp: Int? = null,
    val colorArgb: Long? = null
) {
    fun toSpan(start: Int, end: Int): CanvasStyleSpan = CanvasStyleSpan(
        start = start,
        end = end,
        bold = bold,
        italic = italic,
        underline = underline,
        strikethrough = strikethrough,
        fontSizeSp = fontSizeSp,
        colorArgb = colorArgb
    )

    companion object {
        fun fromSpan(span: CanvasStyleSpan?): CanvasTypingStyle = if (span == null) {
            CanvasTypingStyle()
        } else {
            CanvasTypingStyle(
                bold = span.bold,
                italic = span.italic,
                underline = span.underline,
                strikethrough = span.strikethrough,
                fontSizeSp = span.fontSizeSp,
                colorArgb = span.colorArgb
            )
        }
    }
}

object CanvasFormattingOps {
    const val START_LINE_ANCHOR = "__start__"

    fun sanitize(formatting: CanvasFormatting, maxLength: Int): CanvasFormatting =
        formatting.copy(spans = normalizeSpans(formatting.spans, maxLength))

    fun applyTransform(
        spans: List<CanvasStyleSpan>,
        rangeStart: Int,
        rangeEnd: Int,
        maxLength: Int,
        transform: (CanvasStyleSpan) -> CanvasStyleSpan
    ): List<CanvasStyleSpan> {
        val lo = rangeStart.coerceIn(0, maxLength)
        val hi = rangeEnd.coerceIn(0, maxLength)
        if (lo >= hi) return normalizeSpans(spans, maxLength)

        val current = normalizeSpans(spans, maxLength)
        val boundaries = TreeSet<Int>()
        boundaries.add(lo)
        boundaries.add(hi)
        for (span in current) {
            boundaries.add(span.start)
            boundaries.add(span.end)
        }

        val sorted = boundaries.toList()
        val rebuilt = mutableListOf<CanvasStyleSpan>()
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (a >= b) continue
            val existing = current.firstOrNull { it.start <= a && it.end >= b }
            val insideRange = a >= lo && b <= hi
            val piece = when {
                insideRange -> transform(
                    existing?.copy(start = a, end = b) ?: CanvasStyleSpan(start = a, end = b)
                )
                existing != null -> existing.copy(start = a, end = b)
                else -> null
            }
            if (piece != null && piece.hasAnyAttribute()) {
                rebuilt.add(piece)
            }
        }
        return coalesce(rebuilt, maxLength)
    }

    fun toggleBooleanInRange(
        spans: List<CanvasStyleSpan>,
        rangeStart: Int,
        rangeEnd: Int,
        maxLength: Int,
        getter: (CanvasStyleSpan) -> Boolean,
        setter: (CanvasStyleSpan, Boolean) -> CanvasStyleSpan
    ): List<CanvasStyleSpan> {
        val current = normalizeSpans(spans, maxLength)
        val nextValue = !isAllTrueInRange(current, rangeStart, rangeEnd, getter)
        return applyTransform(current, rangeStart, rangeEnd, maxLength) { setter(it, nextValue) }
    }

    fun resolveTypingStyle(
        formatting: CanvasFormatting,
        selectionStart: Int,
        selectionEnd: Int
    ): CanvasTypingStyle {
        val lo = minOf(selectionStart, selectionEnd)
        val hi = maxOf(selectionStart, selectionEnd)
        val spans = formatting.spans
        if (lo == hi) {
            val probe = if (lo > 0) lo - 1 else 0
            val hit = spans.firstOrNull { probe >= it.start && probe < it.end }
            return CanvasTypingStyle.fromSpan(hit)
        }
        val firstHit = spans.firstOrNull { lo >= it.start && lo < it.end }
        return CanvasTypingStyle(
            bold = isAllTrueInRange(spans, lo, hi) { it.bold },
            italic = isAllTrueInRange(spans, lo, hi) { it.italic },
            underline = isAllTrueInRange(spans, lo, hi) { it.underline },
            strikethrough = isAllTrueInRange(spans, lo, hi) { it.strikethrough },
            fontSizeSp = firstHit?.fontSizeSp,
            colorArgb = firstHit?.colorArgb
        )
    }

    fun shiftForLocalEdit(
        formatting: CanvasFormatting,
        oldText: String,
        newText: String,
        typingStyle: CanvasTypingStyle?
    ): CanvasFormatting {
        if (oldText == newText) return formatting

        var prefix = 0
        val minLen = minOf(oldText.length, newText.length)
        while (prefix < minLen && oldText[prefix] == newText[prefix]) {
            prefix++
        }
        if (prefix > 0 && prefix < oldText.length && prefix < newText.length &&
            oldText[prefix - 1].isHighSurrogate() &&
            (oldText[prefix].isLowSurrogate() || newText[prefix].isLowSurrogate())
        ) {
            prefix--
        }

        var suffix = 0
        val maxSuffix = minLen - prefix
        while (
            suffix < maxSuffix &&
            oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]
        ) {
            suffix++
        }
        if (suffix > 0) {
            val oldSuffixStart = oldText.length - suffix
            val newSuffixStart = newText.length - suffix
            if ((oldSuffixStart > 0 &&
                        oldText[oldSuffixStart].isLowSurrogate() &&
                        oldText[oldSuffixStart - 1].isHighSurrogate()) ||
                (newSuffixStart > 0 &&
                        newText[newSuffixStart].isLowSurrogate() &&
                        newText[newSuffixStart - 1].isHighSurrogate())
            ) {
                suffix--
            }
        }

        val oldDeleteEnd = oldText.length - suffix
        val insertedLen = (newText.length - suffix) - prefix
        val delta = newText.length - oldText.length

        if (formatting.spans.isEmpty() && (insertedLen <= 0 || typingStyle == null)) {
            return formatting
        }

        val shifted = mutableListOf<CanvasStyleSpan>()
        for (span in formatting.spans) {
            if (span.start < prefix) {
                val leftEnd = minOf(span.end, prefix)
                if (span.start < leftEnd) {
                    shifted.add(span.copy(end = leftEnd))
                }
            }
            if (span.end > oldDeleteEnd) {
                val rightStart = maxOf(span.start, oldDeleteEnd) + delta
                val rightEnd = span.end + delta
                if (rightStart < rightEnd) {
                    shifted.add(span.copy(start = rightStart, end = rightEnd))
                }
            }
        }

        if (insertedLen > 0) {
            val inherited = typingStyle?.toSpan(prefix, prefix + insertedLen)
                ?: if (prefix > 0) {
                    formatting.spans.firstOrNull { (prefix - 1) in it.start until it.end }
                        ?.copy(start = prefix, end = prefix + insertedLen)
                } else {
                    null
                }
            if (inherited != null && inherited.hasAnyAttribute()) {
                shifted.add(inherited)
            }
        }

        return formatting.copy(spans = coalesce(shifted.sortedBy { it.start }, newText.length))
    }

    fun remapForCrdt(
        formatting: CanvasFormatting,
        oldNodes: List<CrdtNode>,
        newNodes: List<CrdtNode>
    ): CanvasFormatting {
        if (formatting.spans.isEmpty()) return formatting
        val oldVisible = oldNodes.filter { !it.deleted }
        val newVisible = newNodes.filter { !it.deleted }
        if (newVisible.isEmpty()) return formatting.copy(spans = emptyList())

        val newIndexById = HashMap<CrdtId, Int>(newVisible.size)
        newVisible.forEachIndexed { idx, node -> newIndexById[node.id] = idx }

        val mapped = mutableListOf<CanvasStyleSpan>()
        for (span in formatting.spans) {
            val s = span.start.coerceIn(0, oldVisible.size)
            val e = span.end.coerceIn(0, oldVisible.size)
            var minNew = Int.MAX_VALUE
            var maxNew = Int.MIN_VALUE
            for (i in s until e) {
                val newIdx = newIndexById[oldVisible[i].id] ?: continue
                if (newIdx < minNew) minNew = newIdx
                if (newIdx > maxNew) maxNew = newIdx
            }
            if (minNew <= maxNew) {
                mapped.add(span.copy(start = minNew, end = maxNew + 1))
            }
        }
        return formatting.copy(spans = normalizeSpans(mapped, newVisible.size))
    }

    fun computeLineAnchors(nodes: List<CrdtNode>): List<String> {
        val anchors = mutableListOf(START_LINE_ANCHOR)
        for (node in nodes) {
            if (!node.deleted && node.value == '\n') {
                anchors.add(node.id.asAnchorKey())
            }
        }
        return anchors
    }

    fun lineAnchorForLine(nodes: List<CrdtNode>, lineIndex: Int): String? {
        if (lineIndex <= 0) return START_LINE_ANCHOR
        var seen = 0
        for (node in nodes) {
            if (!node.deleted && node.value == '\n') {
                seen++
                if (seen == lineIndex) return node.id.asAnchorKey()
            }
        }
        return null
    }

    fun inheritAlignmentOnNewline(
        formatting: CanvasFormatting,
        oldText: String,
        newText: String,
        newNodes: List<CrdtNode>
    ): CanvasFormatting {
        if (formatting.lineAlignments.isEmpty()) return formatting
        if (newText.length <= oldText.length) return formatting

        var prefix = 0
        val minLen = minOf(oldText.length, newText.length)
        while (prefix < minLen && oldText[prefix] == newText[prefix]) prefix++
        var suffix = 0
        val maxSuffix = minLen - prefix
        while (
            suffix < maxSuffix &&
            oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]
        ) {
            suffix++
        }

        val insertEnd = newText.length - suffix
        val anchors = computeLineAnchors(newNodes)
        val validAnchors = anchors.toHashSet()
        val updated = formatting.lineAlignments.filterKeys { it in validAnchors }.toMutableMap()

        val sourceLineIndex = newText.substring(0, prefix).count { it == '\n' }
        val sourceAnchor = anchors.getOrNull(sourceLineIndex)
        val sourceAlign = sourceAnchor?.let { formatting.lineAlignments[it] } ?: CanvasAlign.LEFT

        if (sourceAlign != CanvasAlign.LEFT) {
            for (i in prefix until insertEnd) {
                if (newText[i] == '\n') {
                    val newLineIdx = newText.substring(0, i + 1).count { it == '\n' }
                    anchors.getOrNull(newLineIdx)?.let { updated[it] = sourceAlign }
                }
            }
        }
        return formatting.copy(lineAlignments = updated)
    }

    private fun CrdtId.asAnchorKey(): String = "$lamport:$siteId"

    private fun isAllTrueInRange(
        spans: List<CanvasStyleSpan>,
        rangeStart: Int,
        rangeEnd: Int,
        getter: (CanvasStyleSpan) -> Boolean
    ): Boolean {
        if (rangeStart >= rangeEnd) return false
        var cursor = rangeStart
        for (span in spans) {
            if (span.end <= cursor) continue
            if (span.start > cursor) return false
            if (!getter(span)) return false
            cursor = maxOf(cursor, span.end)
            if (cursor >= rangeEnd) return true
        }
        return cursor >= rangeEnd
    }

    private fun normalizeSpans(spans: List<CanvasStyleSpan>, maxLength: Int): List<CanvasStyleSpan> {
        val clipped = spans.mapNotNull { span ->
            val s = span.start.coerceIn(0, maxLength)
            val e = span.end.coerceIn(0, maxLength)
            if (s < e && span.hasAnyAttribute()) span.copy(start = s, end = e) else null
        }
        if (clipped.isEmpty()) return emptyList()

        val boundaries = TreeSet<Int>()
        for (span in clipped) {
            boundaries.add(span.start)
            boundaries.add(span.end)
        }
        val sorted = boundaries.toList()
        val flat = mutableListOf<CanvasStyleSpan>()
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]
            val b = sorted[i + 1]
            val covering = clipped.filter { it.start <= a && it.end >= b }
            if (covering.isEmpty()) continue
            val merged = CanvasStyleSpan(
                start = a,
                end = b,
                bold = covering.any { it.bold },
                italic = covering.any { it.italic },
                underline = covering.any { it.underline },
                strikethrough = covering.any { it.strikethrough },
                fontSizeSp = covering.lastOrNull { it.fontSizeSp != null }?.fontSizeSp,
                colorArgb = covering.lastOrNull { it.colorArgb != null }?.colorArgb
            )
            if (merged.hasAnyAttribute()) flat.add(merged)
        }
        return coalesce(flat, maxLength)
    }

    private fun coalesce(spans: List<CanvasStyleSpan>, maxLength: Int): List<CanvasStyleSpan> {
        val result = mutableListOf<CanvasStyleSpan>()
        for (span in spans) {
            val s = span.start.coerceIn(0, maxLength)
            val e = span.end.coerceIn(0, maxLength)
            if (s >= e || !span.hasAnyAttribute()) continue
            val prev = result.lastOrNull()
            if (prev != null && prev.end == s && prev.sameStyleAs(span)) {
                result[result.lastIndex] = prev.copy(end = e)
            } else {
                result.add(span.copy(start = s, end = e))
            }
        }
        return result
    }
}