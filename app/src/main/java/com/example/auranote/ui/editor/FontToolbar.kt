package com.example.auranote.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.rounded.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.FormatAlignCenter
import androidx.compose.material.icons.rounded.FormatAlignLeft
import androidx.compose.material.icons.rounded.FormatAlignRight
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.FormatItalic
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.FormatStrikethrough
import androidx.compose.material.icons.rounded.FormatUnderlined
import androidx.compose.material.icons.rounded.Notes
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.auranote.data.model.MAX_INDENT_LEVEL
import com.example.auranote.data.model.NoteFontFamily
import com.mohamedrejeb.richeditor.model.RichTextState
import kotlin.math.roundToInt

const val MIN_FONT_SIZE_SP = 6
const val MAX_FONT_SIZE_SP = 64

fun NoteFontFamily.toComposeFontFamily(): FontFamily = when (this) {
    NoteFontFamily.SANS -> FontFamily.SansSerif
    NoteFontFamily.SERIF -> FontFamily.Serif
    NoteFontFamily.MONO -> FontFamily.Monospace
    NoteFontFamily.CURSIVE -> FontFamily.Cursive
}

private val AccentSwatches = listOf(
    Color(0xFFE53935),
    Color(0xFF1E88E5),
    Color(0xFF43A047),
    Color(0xFFFB8C00),
    Color(0xFF8E24AA)
)

@Composable
fun FontToolbar(
    richTextState: RichTextState?,
    selectedFont: NoteFontFamily,
    canIndent: Boolean,
    currentIndentLevel: Int,
    onFontSelected: (NoteFontFamily) -> Unit,
    onDecreaseIndent: () -> Unit,
    onIncreaseIndent: () -> Unit,
    onAddTextBlock: () -> Unit,
    onAddChecklistItem: () -> Unit,
    modifier: Modifier = Modifier
) {
    val controlsEnabled = richTextState != null
    val spanStyle = richTextState?.currentSpanStyle
    val paragraphStyle = richTextState?.currentParagraphStyle
    var showFontMenu by remember { mutableStateOf(false) }
    var showSizeDialog by remember { mutableStateOf(false) }

    val currentSizeSp = (spanStyle?.fontSize
        ?.takeIf { it.isSp }
        ?.value
        ?.roundToInt()
        ?: 16)
        .coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)

    val currentAlign = paragraphStyle?.textAlign
    val isLeftAligned = currentAlign == null ||
            currentAlign == TextAlign.Unspecified ||
            currentAlign == TextAlign.Left ||
            currentAlign == TextAlign.Start
    val isCenterAligned = currentAlign == TextAlign.Center
    val isRightAligned = currentAlign == TextAlign.Right || currentAlign == TextAlign.End

    val currentColor = spanStyle?.color
    val isAutoColor = currentColor == null || currentColor == Color.Unspecified

    if (showSizeDialog) {
        FontSizeDialog(
            initialSize = currentSizeSp,
            previewFont = selectedFont,
            onDismiss = { showSizeDialog = false },
            onConfirm = { newSize ->
                richTextState?.addSpanStyle(SpanStyle(fontSize = newSize.sp))
                showSizeDialog = false
            }
        )
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        tonalElevation = 3.dp,
        shadowElevation = 4.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            IconButton(onClick = onAddChecklistItem) {
                Icon(
                    imageVector = Icons.Rounded.CheckBox,
                    contentDescription = "Add checklist item"
                )
            }
            IconButton(onClick = onAddTextBlock) {
                Icon(
                    imageVector = Icons.Rounded.Notes,
                    contentDescription = "Add text block"
                )
            }

            VerticalDivider(modifier = Modifier.height(24.dp).padding(horizontal = 4.dp))

            Box {
                TextButton(
                    onClick = { showFontMenu = true },
                    enabled = controlsEnabled
                ) {
                    Text(text = selectedFont.label)
                }
                DropdownMenu(
                    expanded = showFontMenu,
                    onDismissRequest = { showFontMenu = false }
                ) {
                    NoteFontFamily.entries.forEach { font ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = font.label,
                                    fontFamily = font.toComposeFontFamily()
                                )
                            },
                            onClick = {
                                onFontSelected(font)
                                showFontMenu = false
                            }
                        )
                    }
                }
            }

            IconButton(
                enabled = controlsEnabled && currentSizeSp > MIN_FONT_SIZE_SP,
                onClick = {
                    val nextSize = (currentSizeSp - 1).coerceAtLeast(MIN_FONT_SIZE_SP)
                    richTextState?.addSpanStyle(SpanStyle(fontSize = nextSize.sp))
                }
            ) {
                Icon(Icons.Rounded.Remove, contentDescription = "Decrease font size by 1")
            }

            TextButton(
                enabled = controlsEnabled,
                onClick = { showSizeDialog = true }
            ) {
                Text(
                    text = "${currentSizeSp}sp",
                    style = MaterialTheme.typography.labelLarge
                )
            }

            IconButton(
                enabled = controlsEnabled && currentSizeSp < MAX_FONT_SIZE_SP,
                onClick = {
                    val nextSize = (currentSizeSp + 1).coerceAtMost(MAX_FONT_SIZE_SP)
                    richTextState?.addSpanStyle(SpanStyle(fontSize = nextSize.sp))
                }
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Increase font size by 1")
            }

            VerticalDivider(modifier = Modifier.height(24.dp).padding(horizontal = 4.dp))

            IconToggleButton(
                checked = spanStyle?.fontWeight == FontWeight.Bold,
                enabled = controlsEnabled,
                onCheckedChange = {
                    richTextState?.toggleSpanStyle(SpanStyle(fontWeight = FontWeight.Bold))
                }
            ) {
                Icon(Icons.Rounded.FormatBold, contentDescription = "Bold")
            }

            IconToggleButton(
                checked = spanStyle?.fontStyle == FontStyle.Italic,
                enabled = controlsEnabled,
                onCheckedChange = {
                    richTextState?.toggleSpanStyle(SpanStyle(fontStyle = FontStyle.Italic))
                }
            ) {
                Icon(Icons.Rounded.FormatItalic, contentDescription = "Italic")
            }

            IconToggleButton(
                checked = spanStyle?.textDecoration?.contains(TextDecoration.Underline) == true,
                enabled = controlsEnabled,
                onCheckedChange = {
                    richTextState?.toggleSpanStyle(
                        SpanStyle(textDecoration = TextDecoration.Underline)
                    )
                }
            ) {
                Icon(Icons.Rounded.FormatUnderlined, contentDescription = "Underline")
            }

            IconToggleButton(
                checked = spanStyle?.textDecoration?.contains(TextDecoration.LineThrough) == true,
                enabled = controlsEnabled,
                onCheckedChange = {
                    richTextState?.toggleSpanStyle(
                        SpanStyle(textDecoration = TextDecoration.LineThrough)
                    )
                }
            ) {
                Icon(Icons.Rounded.FormatStrikethrough, contentDescription = "Strikethrough")
            }

            VerticalDivider(modifier = Modifier.height(24.dp).padding(horizontal = 4.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .border(
                            width = if (isAutoColor) 2.5.dp else 1.dp,
                            color = if (isAutoColor) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                            shape = CircleShape
                        )
                        .clickable(enabled = controlsEnabled) {
                            if (currentColor != null && currentColor != Color.Unspecified) {
                                richTextState?.removeSpanStyle(SpanStyle(color = currentColor))
                            }
                        }
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawArc(
                            color = Color(0xFF1B1B1F),
                            startAngle = 90f,
                            sweepAngle = 180f,
                            useCenter = true
                        )
                        drawArc(
                            color = Color(0xFFFAF9FD),
                            startAngle = 270f,
                            sweepAngle = 180f,
                            useCenter = true
                        )
                    }
                }

                AccentSwatches.forEach { swatch ->
                    val isSelected = currentColor == swatch
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(swatch)
                            .border(
                                width = if (isSelected) 2.5.dp else 1.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                                shape = CircleShape
                            )
                            .clickable(enabled = controlsEnabled) {
                                richTextState?.addSpanStyle(SpanStyle(color = swatch))
                            }
                    )
                }
            }

            VerticalDivider(modifier = Modifier.height(24.dp).padding(horizontal = 4.dp))

            IconToggleButton(
                checked = richTextState?.isUnorderedList == true,
                enabled = controlsEnabled,
                onCheckedChange = { richTextState?.toggleUnorderedList() }
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.FormatListBulleted,
                    contentDescription = "Bullet list"
                )
            }

            IconToggleButton(
                checked = richTextState?.isOrderedList == true,
                enabled = controlsEnabled,
                onCheckedChange = { richTextState?.toggleOrderedList() }
            ) {
                Icon(Icons.Rounded.FormatListNumbered, contentDescription = "Numbered list")
            }

            IconToggleButton(
                checked = isLeftAligned,
                enabled = controlsEnabled,
                onCheckedChange = {
                    richTextState?.addParagraphStyle(ParagraphStyle(textAlign = TextAlign.Left))
                }
            ) {
                Icon(Icons.Rounded.FormatAlignLeft, contentDescription = "Align left")
            }

            IconToggleButton(
                checked = isCenterAligned,
                enabled = controlsEnabled,
                onCheckedChange = {
                    richTextState?.addParagraphStyle(ParagraphStyle(textAlign = TextAlign.Center))
                }
            ) {
                Icon(Icons.Rounded.FormatAlignCenter, contentDescription = "Align center")
            }

            IconToggleButton(
                checked = isRightAligned,
                enabled = controlsEnabled,
                onCheckedChange = {
                    richTextState?.addParagraphStyle(ParagraphStyle(textAlign = TextAlign.Right))
                }
            ) {
                Icon(Icons.Rounded.FormatAlignRight, contentDescription = "Align right")
            }

            VerticalDivider(modifier = Modifier.height(24.dp).padding(horizontal = 4.dp))

            IconButton(
                enabled = canIndent && currentIndentLevel > 0,
                onClick = onDecreaseIndent
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.FormatIndentDecrease,
                    contentDescription = "Decrease indent"
                )
            }

            IconButton(
                enabled = canIndent && currentIndentLevel < MAX_INDENT_LEVEL,
                onClick = onIncreaseIndent
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.FormatIndentIncrease,
                    contentDescription = "Increase indent"
                )
            }
        }
    }
}

@Composable
private fun FontSizeDialog(
    initialSize: Int,
    previewFont: NoteFontFamily,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    val clampedInitial = initialSize.coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)
    var sliderValue by remember { mutableFloatStateOf(clampedInitial.toFloat()) }
    var textInput by remember { mutableStateOf(clampedInitial.toString()) }

    val parsed = textInput.toIntOrNull()
    val isValid = parsed != null && parsed in MIN_FONT_SIZE_SP..MAX_FONT_SIZE_SP
    val previewSize = (parsed?.coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)
        ?: sliderValue.roundToInt())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Font size") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(88.dp)
                        .background(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.medium
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Aa Sample",
                        fontSize = previewSize.sp,
                        fontFamily = previewFont.toComposeFontFamily(),
                        maxLines = 1,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                OutlinedTextField(
                    value = textInput,
                    onValueChange = { raw ->
                        val digits = raw.filter(Char::isDigit).take(3)
                        textInput = digits
                        digits.toIntOrNull()
                            ?.takeIf { it in MIN_FONT_SIZE_SP..MAX_FONT_SIZE_SP }
                            ?.let { sliderValue = it.toFloat() }
                    },
                    label = { Text("Size (sp)") },
                    supportingText = {
                        Text("Whole number from $MIN_FONT_SIZE_SP to $MAX_FONT_SIZE_SP")
                    },
                    isError = textInput.isNotEmpty() && !isValid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (isValid) {
                                onConfirm(parsed)
                            }
                        }
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Slider(
                    value = sliderValue,
                    onValueChange = { value ->
                        val snapped = value.roundToInt()
                            .coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)
                        sliderValue = snapped.toFloat()
                        textInput = snapped.toString()
                    },
                    valueRange = MIN_FONT_SIZE_SP.toFloat()..MAX_FONT_SIZE_SP.toFloat(),
                    steps = MAX_FONT_SIZE_SP - MIN_FONT_SIZE_SP - 1
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
        confirmButton = {
            TextButton(
                enabled = isValid,
                onClick = { onConfirm(parsed!!) }
            ) {
                Text("Apply")
            }
        }
    )
}