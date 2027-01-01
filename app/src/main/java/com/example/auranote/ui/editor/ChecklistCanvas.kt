package com.example.auranote.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.auranote.data.model.BULLET_CHAR
import com.example.auranote.data.model.CHECKLIST_CHECKED_CHAR
import com.example.auranote.data.model.CHECKLIST_UNCHECKED_CHAR
import com.example.auranote.data.model.CanvasAlign
import com.example.auranote.data.model.CanvasFormatting
import com.example.auranote.data.model.NUMBERED_CHAR
import com.example.auranote.data.model.isChecklistMarker
import com.example.auranote.data.model.isListMarker
import kotlin.math.roundToInt

private const val ZERO_WIDTH_SPACE = '\u200B'
private const val NBSP = '\u00A0'

enum class ListMarkerType {
    NONE,
    CHECKLIST,
    BULLET,
    NUMBERED
}

data class CanvasLine(
    val index: Int,
    val start: Int,
    val end: Int,
    val markerCount: Int,
    val markerType: ListMarkerType,
    val isChecked: Boolean,
    val listNumber: Int
) {
    val isList: Boolean get() = markerType != ListMarkerType.NONE
    val isChecklist: Boolean get() = markerType == ListMarkerType.CHECKLIST
    val contentStart: Int get() = start + markerCount
}

fun parseCanvasLines(text: String): List<CanvasLine> {
    val lines = mutableListOf<CanvasLine>()
    var start = 0
    var lineIndex = 0
    var runningNumber = 0
    while (true) {
        val nl = text.indexOf('\n', start)
        val end = if (nl == -1) text.length else nl
        var markerCount = 0
        var anyChecked = false
        var type = ListMarkerType.NONE
        while (start + markerCount < end && text[start + markerCount].isListMarker()) {
            val marker = text[start + markerCount]
            if (type == ListMarkerType.NONE) {
                type = when {
                    marker.isChecklistMarker() -> ListMarkerType.CHECKLIST
                    marker == BULLET_CHAR -> ListMarkerType.BULLET
                    else -> ListMarkerType.NUMBERED
                }
            }
            if (marker == CHECKLIST_CHECKED_CHAR) anyChecked = true
            markerCount++
        }
        val listNum = if (type == ListMarkerType.NUMBERED) {
            runningNumber += 1
            runningNumber
        } else {
            runningNumber = 0
            0
        }
        lines.add(
            CanvasLine(
                index = lineIndex,
                start = start,
                end = end,
                markerCount = markerCount,
                markerType = type,
                isChecked = anyChecked,
                listNumber = listNum
            )
        )
        if (nl == -1) break
        start = nl + 1
        lineIndex++
    }
    return lines
}

private data class LineGutterMetrics(
    val lineFontSizeSp: Float,
    val boxSizeSp: Float,
    val totalGutterSp: Float,
    val nbspScaleX: Float
)

private fun resolveLineFontSizeSp(
    line: CanvasLine,
    formatting: CanvasFormatting,
    baseFontSizeSp: Float
): Float {
    var maxSp = baseFontSizeSp
    var foundContentSpan = false
    for (span in formatting.spans) {
        if (span.end <= line.contentStart || span.start >= line.end) continue
        val size = span.fontSizeSp?.toFloat() ?: baseFontSizeSp
        if (!foundContentSpan) {
            maxSp = size
            foundContentSpan = true
        } else if (size > maxSp) {
            maxSp = size
        }
    }
    if (foundContentSpan && maxSp < baseFontSizeSp && line.contentStart < line.end) {
        var covered = line.contentStart
        for (span in formatting.spans) {
            if (span.end <= covered) continue
            if (span.start > covered) return baseFontSizeSp
            covered = maxOf(covered, span.end)
            if (covered >= line.end) break
        }
        if (covered < line.end) return baseFontSizeSp
    }
    return maxSp
}

private fun computeLineGutterMetrics(
    line: CanvasLine,
    formatting: CanvasFormatting,
    baseFontSizeSp: Float,
    maxListNumber: Int,
    nbspWidthEm: Float
): LineGutterMetrics {
    val lineFontSizeSp = resolveLineFontSizeSp(line, formatting, baseFontSizeSp)
    val boxSizeSp = (lineFontSizeSp * 0.95f).coerceIn(5.5f, 60f)
    val totalGutterSp = when (line.markerType) {
        ListMarkerType.CHECKLIST -> {
            val gapSp = (boxSizeSp * 0.4f).coerceIn(2f, 18f)
            boxSizeSp + gapSp
        }
        ListMarkerType.BULLET -> {
            val gapSp = (boxSizeSp * 0.3f).coerceIn(2f, 14f)
            maxOf(lineFontSizeSp * 0.5f + gapSp, boxSizeSp * 0.7f)
        }
        ListMarkerType.NUMBERED -> {
            val digitsFactor = if (maxListNumber >= 10) 1.35f else 0.95f
            val gapSp = (lineFontSizeSp * 0.25f).coerceIn(2f, 12f)
            lineFontSizeSp * digitsFactor + gapSp
        }
        ListMarkerType.NONE -> 0f
    }
    val nbspAdvanceSp = (lineFontSizeSp * nbspWidthEm).coerceAtLeast(0.1f)
    val nbspScaleX = (totalGutterSp / nbspAdvanceSp).coerceAtLeast(1f)
    return LineGutterMetrics(
        lineFontSizeSp = lineFontSizeSp,
        boxSizeSp = boxSizeSp,
        totalGutterSp = totalGutterSp,
        nbspScaleX = nbspScaleX
    )
}

class CanvasVisualTransformation(
    private val checkedTextColor: Color,
    private val formatting: CanvasFormatting,
    private val lineAnchors: List<String>,
    private val baseFontSizeSp: Float = 16f,
    private val maxListNumber: Int = 0,
    private val nbspWidthEm: Float = 0.25f
) : VisualTransformation {

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val lines = parseCanvasLines(raw)
        val sanitized = buildString(raw.length) {
            for (line in lines) {
                if (line.isList) {
                    append(NBSP)
                    repeat(line.markerCount - 1) { append(ZERO_WIDTH_SPACE) }
                    append(raw, line.contentStart, line.end)
                } else {
                    append(raw, line.start, line.end)
                }
                if (line.end < raw.length) append('\n')
            }
        }
        val maxLen = sanitized.length
        val builder = AnnotatedString.Builder(sanitized)

        for (span in formatting.spans) {
            val s = span.start.coerceIn(0, maxLen)
            val e = span.end.coerceIn(0, maxLen)
            if (s >= e) continue
            val decorations = buildList {
                if (span.underline) add(TextDecoration.Underline)
                if (span.strikethrough) add(TextDecoration.LineThrough)
            }
            val textDecoration = when (decorations.size) {
                0 -> TextDecoration.None
                1 -> decorations[0]
                else -> TextDecoration.combine(decorations)
            }
            builder.addStyle(
                style = SpanStyle(
                    color = span.colorArgb?.let { Color(it) } ?: Color.Unspecified,
                    fontSize = span.fontSizeSp?.sp ?: TextUnit.Unspecified,
                    fontWeight = if (span.bold) FontWeight.Bold else null,
                    fontStyle = if (span.italic) FontStyle.Italic else null,
                    textDecoration = textDecoration
                ),
                start = s,
                end = e
            )
        }

        for (line in lines) {
            if (line.isList) {
                val metrics = computeLineGutterMetrics(
                    line = line,
                    formatting = formatting,
                    baseFontSizeSp = baseFontSizeSp,
                    maxListNumber = maxListNumber,
                    nbspWidthEm = nbspWidthEm
                )
                builder.addStyle(
                    style = SpanStyle(
                        fontSize = metrics.lineFontSizeSp.sp,
                        fontWeight = FontWeight.Normal,
                        fontStyle = FontStyle.Normal,
                        letterSpacing = 0.sp,
                        textGeometricTransform = TextGeometricTransform(scaleX = metrics.nbspScaleX),
                        textDecoration = TextDecoration.None
                    ),
                    start = line.start,
                    end = (line.start + 1).coerceAtMost(maxLen)
                )
            }

            val anchor = lineAnchors.getOrNull(line.index)
            val align = anchor?.let { formatting.lineAlignments[it] } ?: CanvasAlign.LEFT
            val textAlign = when (align) {
                CanvasAlign.CENTER -> TextAlign.Center
                CanvasAlign.RIGHT -> TextAlign.Right
                CanvasAlign.LEFT -> TextAlign.Unspecified
            }
            if (textAlign != TextAlign.Unspecified) {
                val paraEnd = if (line.end < maxLen) line.end + 1 else line.end
                if (line.start < paraEnd) {
                    builder.addStyle(
                        style = ParagraphStyle(textAlign = textAlign),
                        start = line.start,
                        end = paraEnd
                    )
                }
            }

            if (line.isChecklist && line.isChecked && line.contentStart < line.end) {
                builder.addStyle(
                    style = SpanStyle(
                        color = checkedTextColor,
                        textDecoration = TextDecoration.LineThrough
                    ),
                    start = line.contentStart,
                    end = line.end
                )
            }
        }

        return TransformedText(builder.toAnnotatedString(), OffsetMapping.Identity)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CanvasVisualTransformation) return false
        return checkedTextColor == other.checkedTextColor &&
                formatting == other.formatting &&
                lineAnchors == other.lineAnchors &&
                baseFontSizeSp == other.baseFontSizeSp &&
                maxListNumber == other.maxListNumber &&
                nbspWidthEm == other.nbspWidthEm
    }

    override fun hashCode(): Int {
        var result = checkedTextColor.hashCode()
        result = 31 * result + formatting.hashCode()
        result = 31 * result + lineAnchors.hashCode()
        result = 31 * result + baseFontSizeSp.hashCode()
        result = 31 * result + maxListNumber
        result = 31 * result + nbspWidthEm.hashCode()
        return result
    }
}

fun processCanvasInput(
    previous: TextFieldValue,
    incoming: TextFieldValue
): TextFieldValue {
    if (previous.text == incoming.text) {
        if (!incoming.selection.collapsed) return incoming
        val pos = incoming.selection.start
        val line = parseCanvasLines(incoming.text).firstOrNull {
            pos >= it.start && pos <= it.end
        }
        return if (line != null && line.isList && pos < line.contentStart) {
            incoming.copy(selection = TextRange(line.contentStart))
        } else {
            incoming
        }
    }

    cleanPastedInput(previous, incoming)?.let { return it }

    if (incoming.text.length == previous.text.length + 1) {
        val candidatePos = if (
            incoming.selection.collapsed &&
            incoming.selection.end > 0 &&
            incoming.text[incoming.selection.end - 1] == '\n' &&
            incoming.text.removeRange(incoming.selection.end - 1, incoming.selection.end) == previous.text
        ) {
            incoming.selection.end - 1
        } else {
            var prefix = 0
            while (prefix < previous.text.length && previous.text[prefix] == incoming.text[prefix]) {
                prefix++
            }
            prefix
        }

        if (incoming.text.getOrNull(candidatePos) == '\n') {
            val line = parseCanvasLines(previous.text).firstOrNull {
                candidatePos >= it.start && candidatePos <= it.end
            }
            if (line != null && line.isList) {
                if (line.contentStart == line.end && candidatePos == line.contentStart) {
                    val cleaned = previous.text.removeRange(line.start, line.end)
                    return TextFieldValue(
                        text = cleaned,
                        selection = TextRange(line.start)
                    )
                }
                if (candidatePos >= line.contentStart) {
                    val continuationMarker = when (line.markerType) {
                        ListMarkerType.CHECKLIST -> CHECKLIST_UNCHECKED_CHAR
                        ListMarkerType.BULLET -> BULLET_CHAR
                        ListMarkerType.NUMBERED -> NUMBERED_CHAR
                        ListMarkerType.NONE -> return incoming
                    }
                    val continued = incoming.text.substring(0, candidatePos + 1) +
                            continuationMarker +
                            incoming.text.substring(candidatePos + 1)
                    return TextFieldValue(
                        text = continued,
                        selection = TextRange(candidatePos + 2)
                    )
                }
            }
        }
    }

    if (incoming.text.length == previous.text.length - 1) {
        var prefix = 0
        while (prefix < incoming.text.length && previous.text[prefix] == incoming.text[prefix]) {
            prefix++
        }
        if (previous.text.getOrNull(prefix)?.isListMarker() == true) {
            val prevLine = parseCanvasLines(previous.text).firstOrNull {
                prefix >= it.start && prefix < it.contentStart
            }
            if (prevLine != null && prevLine.markerCount > 1) {
                val cleaned = previous.text.removeRange(prevLine.start, prevLine.contentStart)
                return TextFieldValue(
                    text = cleaned,
                    selection = TextRange(prevLine.start)
                )
            }
        }
    }

    return incoming
}

fun toggleListMarkerAtSelection(
    current: TextFieldValue,
    targetType: ListMarkerType
): TextFieldValue {
    if (targetType == ListMarkerType.NONE) return current
    val text = current.text
    val lines = parseCanvasLines(text)
    val origStart = current.selection.start
    val origEnd = current.selection.end
    val selMin = current.selection.min
    val selMax = current.selection.max
    val collapsed = current.selection.collapsed

    val targetLines = lines.filter { line ->
        if (collapsed) {
            selMin >= line.start && selMin <= line.end
        } else {
            line.end >= selMin && line.start < selMax
        }
    }.ifEmpty {
        listOfNotNull(lines.lastOrNull())
    }

    val removeMarkers = targetLines.all { it.markerType == targetType }
    val targetIndices = targetLines.map { it.index }.toSet()
    val insertChar = when (targetType) {
        ListMarkerType.CHECKLIST -> CHECKLIST_UNCHECKED_CHAR
        ListMarkerType.BULLET -> BULLET_CHAR
        ListMarkerType.NUMBERED -> NUMBERED_CHAR
        ListMarkerType.NONE -> return current
    }

    var newStart = origStart
    var newEnd = origEnd
    var deltaSoFar = 0
    val out = StringBuilder(text.length + targetLines.size)

    for (line in lines) {
        val rawLine = text.substring(line.start, line.end)
        if (line.index in targetIndices) {
            when {
                removeMarkers && line.isList -> {
                    val change = -line.markerCount
                    if (line.start < origStart) {
                        newStart = maxOf(line.start + deltaSoFar, newStart + change)
                    }
                    if (line.start < origEnd) {
                        newEnd = maxOf(line.start + deltaSoFar, newEnd + change)
                    }
                    out.append(rawLine.substring(line.markerCount))
                    deltaSoFar += change
                }
                !removeMarkers && line.markerType != targetType -> {
                    val change = 1 - line.markerCount
                    if (line.isList) {
                        if (line.start < origStart) {
                            newStart = maxOf(line.start + deltaSoFar + 1, newStart + change)
                        }
                        if (line.start < origEnd) {
                            newEnd = maxOf(line.start + deltaSoFar + 1, newEnd + change)
                        }
                        out.append(insertChar)
                        out.append(rawLine.substring(line.markerCount))
                    } else {
                        if (line.start <= origStart) newStart += change
                        if (line.start <= origEnd) newEnd += change
                        out.append(insertChar)
                        out.append(rawLine)
                    }
                    deltaSoFar += change
                }
                else -> out.append(rawLine)
            }
        } else {
            out.append(rawLine)
        }
        if (line.end < text.length) out.append('\n')
    }

    val updatedText = out.toString()
    return TextFieldValue(
        text = updatedText,
        selection = TextRange(
            newStart.coerceIn(0, updatedText.length),
            newEnd.coerceIn(0, updatedText.length)
        )
    )
}

fun toggleCheckedAtLine(current: TextFieldValue, lineIndex: Int): TextFieldValue {
    val line = parseCanvasLines(current.text).getOrNull(lineIndex) ?: return current
    if (!line.isChecklist) return current
    val replacement = if (line.isChecked) CHECKLIST_UNCHECKED_CHAR else CHECKLIST_CHECKED_CHAR
    val updatedText = buildString(current.text.length) {
        append(current.text, 0, line.start)
        append(replacement)
        append(current.text, line.contentStart, current.text.length)
    }
    val delta = 1 - line.markerCount
    val nextStart = if (current.selection.start > line.start) {
        (current.selection.start + delta).coerceIn(0, updatedText.length)
    } else {
        current.selection.start.coerceIn(0, updatedText.length)
    }
    val nextEnd = if (current.selection.end > line.start) {
        (current.selection.end + delta).coerceIn(0, updatedText.length)
    } else {
        current.selection.end.coerceIn(0, updatedText.length)
    }
    return TextFieldValue(
        text = updatedText,
        selection = TextRange(nextStart, nextEnd)
    )
}

// --- ADD START ---
private class CachedCanvasLayout(
    val lines: List<CanvasLine>,
    val layout: TextLayoutResult
)

@Composable
fun CanvasBodyEditor(
    value: TextFieldValue,
    formatting: CanvasFormatting,
    lineAnchors: List<String>,
    onValueChange: (TextFieldValue) -> Unit,
    onToggleLineChecked: (Int) -> Unit,
    focusRequester: FocusRequester,
    textStyle: TextStyle,
    onCursorRectChanged: (Rect) -> Unit = {},
    onFocusChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val checkedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val lines = remember(value.text) { parseCanvasLines(value.text) }
    val maxListNumber = remember(lines) { lines.maxOfOrNull { it.listNumber } ?: 0 }
    val density = LocalDensity.current
    val baseFontSizeSp = textStyle.fontSize.takeIf { it.isSp }?.value ?: 16f
    val textMeasurer = rememberTextMeasurer()
    val nbspWidthEm = remember(
        textMeasurer,
        textStyle.fontFamily,
        baseFontSizeSp,
        density.density,
        density.fontScale
    ) {
        val sampleCount = 10
        val sampleStyle = textStyle.copy(
            fontSize = baseFontSizeSp.sp,
            fontWeight = FontWeight.Normal,
            fontStyle = FontStyle.Normal,
            letterSpacing = 0.sp,
            lineHeight = TextUnit.Unspecified,
            textGeometricTransform = null
        )
        val measuredPx = textMeasurer.measure(
            text = NBSP.toString().repeat(sampleCount),
            style = sampleStyle,
            softWrap = false,
            maxLines = 1
        ).size.width.toFloat()
        val baseFontPx = with(density) { baseFontSizeSp.sp.toPx() }
        if (baseFontPx > 0f && measuredPx > 0f) {
            (measuredPx / (sampleCount * baseFontPx)).coerceIn(0.15f, 1.0f)
        } else {
            if (textStyle.fontFamily == FontFamily.Monospace) 0.60f else 0.25f
        }
    }

    val visualTransformation = remember(
        checkedColor,
        formatting,
        lineAnchors,
        baseFontSizeSp,
        maxListNumber,
        nbspWidthEm
    ) {
        CanvasVisualTransformation(
            checkedTextColor = checkedColor,
            formatting = formatting,
            lineAnchors = lineAnchors,
            baseFontSizeSp = baseFontSizeSp,
            maxListNumber = maxListNumber,
            nbspWidthEm = nbspWidthEm
        )
    }

    val latestLines by rememberUpdatedState(lines)
    var lastMatchedLayout by remember { mutableStateOf<CachedCanvasLayout?>(null) }
    val latestOnCursorRectChanged by rememberUpdatedState(onCursorRectChanged)
    val latestOnFocusChanged by rememberUpdatedState(onFocusChanged)

    LaunchedEffect(lastMatchedLayout, value.selection.end, value.text.length) {
        val layout = lastMatchedLayout?.layout ?: return@LaunchedEffect
        val layoutLen = layout.layoutInput.text.text.length
        if (layoutLen != value.text.length) return@LaunchedEffect
        val cursorOffset = value.selection.end.coerceIn(0, layoutLen)
        latestOnCursorRectChanged(layout.getCursorRect(cursorOffset))
    }

    Box(modifier = modifier.fillMaxWidth()) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 240.dp)
                .focusRequester(focusRequester)
                .onFocusChanged { latestOnFocusChanged(it.isFocused) },
            textStyle = textStyle,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            visualTransformation = visualTransformation,
            onTextLayout = { result ->
                val currentLines = latestLines
                val expectedLength = currentLines.lastOrNull()?.end ?: 0
                if (result.layoutInput.text.text.length == expectedLength) {
                    lastMatchedLayout = CachedCanvasLayout(currentLines, result)
                }
            },
            decorationBox = { innerTextField ->
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    propagateMinConstraints = true
                ) {
                    if (value.text.isEmpty()) {
                        Text(
                            text = "Start writing...",
                            style = textStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    innerTextField()
                }
            }
        )

        val cached = lastMatchedLayout
        val renderSnapshot = if (
            cached != null &&
            cached.layout.layoutInput.text.text.length == value.text.length
        ) {
            CachedCanvasLayout(lines, cached.layout)
        } else {
            cached
        }

        if (renderSnapshot != null) {
            val layout = renderSnapshot.layout
            val layoutLen = layout.layoutInput.text.text.length
            for (line in renderSnapshot.lines) {
                if (!line.isList || line.start >= layoutLen) continue
                val visualLine = layout.getLineForOffset(line.start)
                val metrics = computeLineGutterMetrics(
                    line = line,
                    formatting = formatting,
                    baseFontSizeSp = baseFontSizeSp,
                    maxListNumber = maxListNumber,
                    nbspWidthEm = nbspWidthEm
                )
                val lineFontSizePx = with(density) { metrics.lineFontSizeSp.sp.toPx() }
                val boxSizeDp = with(density) { metrics.boxSizeSp.sp.toDp() }
                val gutterWidthDp = with(density) { metrics.totalGutterSp.sp.toDp() }
                val tapHeightSp = (metrics.lineFontSizeSp * 1.15f).coerceIn(8f, 72f)
                val tapHeightDp = with(density) { tapHeightSp.sp.toDp() }
                val tapHeightPx = with(density) { tapHeightDp.toPx() }

                val centerY = layout.getLineBaseline(visualLine) - lineFontSizePx * 0.35f
                val offsetY = (centerY - tapHeightPx / 2f).roundToInt()

                val anchor = lineAnchors.getOrNull(line.index)
                val align = anchor?.let { formatting.lineAlignments[it] } ?: CanvasAlign.LEFT
                val offsetX = if (align == CanvasAlign.LEFT) {
                    0
                } else {
                    layout.getLineLeft(visualLine).coerceAtLeast(0f).roundToInt()
                }

                key(line.index) {
                    when (line.markerType) {
                        ListMarkerType.CHECKLIST -> {
                            val cornerDp = with(density) {
                                (metrics.boxSizeSp * 0.22f).sp.toDp()
                            }.coerceIn(1.5.dp, 12.dp)
                            val borderDp = with(density) {
                                (metrics.boxSizeSp * 0.095f).sp.toDp()
                            }.coerceIn(0.8.dp, 3.dp)
                            val checkIconDp = with(density) {
                                (metrics.boxSizeSp * 0.72f).sp.toDp()
                            }

                            Box(
                                modifier = Modifier
                                    .offset { IntOffset(offsetX, offsetY) }
                                    .width(gutterWidthDp)
                                    .height(tapHeightDp)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) {
                                        onToggleLineChecked(line.index)
                                    },
                                contentAlignment = Alignment.CenterStart
                            ) {
                                val shape = RoundedCornerShape(cornerDp)
                                if (line.isChecked) {
                                    Box(
                                        modifier = Modifier
                                            .size(boxSizeDp)
                                            .clip(shape)
                                            .background(MaterialTheme.colorScheme.primary),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "Uncheck item",
                                            tint = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(checkIconDp)
                                        )
                                    }
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(boxSizeDp)
                                            .clip(shape)
                                            .border(
                                                width = borderDp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                shape = shape
                                            )
                                    )
                                }
                            }
                        }

                        ListMarkerType.BULLET -> {
                            val startPadDp = with(density) {
                                (metrics.boxSizeSp * 0.15f).sp.toDp()
                            }
                            Box(
                                modifier = Modifier
                                    .offset { IntOffset(offsetX, offsetY) }
                                    .width(gutterWidthDp)
                                    .height(tapHeightDp)
                                    .padding(start = startPadDp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    text = "•",
                                    fontSize = (metrics.lineFontSizeSp * 1.1f).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        ListMarkerType.NUMBERED -> {
                            Box(
                                modifier = Modifier
                                    .offset { IntOffset(offsetX, offsetY) }
                                    .width(gutterWidthDp)
                                    .height(tapHeightDp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    text = "${line.listNumber}.",
                                    style = textStyle.copy(
                                        fontSize = (metrics.lineFontSizeSp * 0.94f).sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        ListMarkerType.NONE -> Unit
                    }
                }
            }
        }
    }
}