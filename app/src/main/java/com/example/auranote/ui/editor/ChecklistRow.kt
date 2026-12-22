package com.example.auranote.ui.editor

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.example.auranote.data.model.ChecklistItemBlock
import com.example.auranote.data.model.CrdtOp
import com.example.auranote.data.model.CrdtText
import com.example.auranote.data.model.resolveTextCrdt
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme

@Composable
fun ChecklistRow(
    item: ChecklistItemBlock,
    siteId: String,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onCheckedChange: (Boolean) -> Unit,
    onTextOps: (List<CrdtOp>) -> Unit,
    onAddNext: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val localCrdt = remember(item.id) { CrdtText(item.resolveTextCrdt()) }
    var textValue by remember(item.id) {
        mutableStateOf(
            TextFieldValue(
                text = item.text,
                selection = TextRange(item.text.length)
            )
        )
    }

    LaunchedEffect(item.textCrdt, item.text) {
        val remoteSnapshot = item.resolveTextCrdt()
        val startAnchor = localCrdt.captureCursor(textValue.selection.start)
        val endAnchor = localCrdt.captureCursor(textValue.selection.end)
        if (localCrdt.mergeSnapshot(remoteSnapshot)) {
            val mergedText = localCrdt.toPlainText()
            if (mergedText != textValue.text) {
                val nextStart = localCrdt.resolveCursor(startAnchor).coerceIn(0, mergedText.length)
                val nextEnd = localCrdt.resolveCursor(endAnchor).coerceIn(0, mergedText.length)
                textValue = TextFieldValue(
                    text = mergedText,
                    selection = TextRange(nextStart, nextEnd)
                )
            }
        }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = (item.indentLevel * 24).dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = item.isChecked,
            onCheckedChange = onCheckedChange
        )

        Box(modifier = Modifier.weight(1f)) {
            if (textValue.text.isEmpty()) {
                Text(
                    text = "To-do item",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            BasicTextField(
                value = textValue,
                onValueChange = { next ->
                    val ops = localCrdt.applyLocalText(next.text, siteId)
                    textValue = next
                    if (ops.isNotEmpty()) {
                        onTextOps(ops)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { state ->
                        if (state.isFocused) {
                            onFocused()
                        }
                    },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = if (item.isChecked) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    textDecoration = if (item.isChecked) {
                        TextDecoration.LineThrough
                    } else {
                        TextDecoration.None
                    }
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { onAddNext() })
            )
        }

        IconButton(onClick = onDelete) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Delete checklist item"
            )
        }
    }
}