package com.example.auranote.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.auranote.data.model.ChecklistItemBlock
import com.example.auranote.data.model.CrdtOp
import com.example.auranote.data.model.CrdtText
import com.example.auranote.data.model.NoteFontFamily
import com.example.auranote.data.model.TextBlock
import com.example.auranote.data.model.resolveTextCrdt
import com.example.auranote.data.model.resolveTitleCrdt
import com.example.auranote.ui.theme.ThemeMode
import com.example.auranote.ui.peers.PeersSheet
import com.example.auranote.ui.peers.PeersSheetState
import com.example.auranote.p2p.SocketLinkState
import com.mohamedrejeb.richeditor.model.RichTextState
import com.mohamedrejeb.richeditor.ui.BasicRichTextEditor
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged



@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    noteId: String,
    themeMode: ThemeMode,
    peersSheetState: PeersSheetState,
    onCycleThemeMode: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val viewModel: EditorViewModel = viewModel(
        key = noteId,
        factory = EditorViewModel.factory(context, noteId)
    )

    val noteState by viewModel.note.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var activeBlockId by remember(noteId) { mutableStateOf<String?>(null) }
    var activeTextBlockId by remember(noteId) { mutableStateOf<String?>(null) }
    var activeRichTextState by remember(noteId) { mutableStateOf<RichTextState?>(null) }
    var pendingFocusBlockId by remember(noteId) { mutableStateOf<String?>(null) }
    var showPeersSheet by remember(noteId) { mutableStateOf(false) }

    val handleBack = {
        viewModel.flushAndClose()
        onNavigateBack()
    }

    BackHandler(onBack = handleBack)

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.flushPendingChanges()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(isLoading, noteState) {
        if (!isLoading && noteState == null) {
            onNavigateBack()
        }
    }

    val note = noteState
    val activeBlock = note?.blocks?.find { it.id == activeBlockId }
    val activeFont = (note?.blocks?.find { it.id == activeTextBlockId } as? TextBlock)
        ?.defaultFont
        ?: NoteFontFamily.SANS

    LaunchedEffect(note?.blocks) {
        val currentBlocks = note?.blocks ?: return@LaunchedEffect
        if (activeBlockId != null && currentBlocks.none { it.id == activeBlockId }) {
            activeBlockId = null
            activeTextBlockId = null
            activeRichTextState = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = handleBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back to notes"
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = "AuraNote",
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (note != null) {
                            val socketState = peersSheetState.session.socketState
                            val subtitle = when {
                                !note.isShared -> "Local only"
                                socketState is SocketLinkState.Live -> "Live sync active"
                                socketState is SocketLinkState.ConnectingToHost -> "Connecting socket..."
                                socketState is SocketLinkState.WaitingForPeers -> "Waiting for peer..."
                                socketState is SocketLinkState.Error -> "Sync error · open P2P"
                                else -> "Shared via P2P (offline)"
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (note.isShared) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                },
                actions = {
                    if (note != null) {
                        IconButton(onClick = { showPeersSheet = true }) {
                            Icon(
                                imageVector = if (note.isShared) {
                                    Icons.Rounded.WifiTethering
                                } else {
                                    Icons.Rounded.Share
                                },
                                contentDescription = if (note.isShared) {
                                    "Manage P2P sharing"
                                } else {
                                    "Share this note via P2P"
                                },
                                tint = if (note.isShared) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                        }
                    }
                    IconButton(onClick = onCycleThemeMode) {
                        val icon = when (themeMode) {
                            ThemeMode.SYSTEM -> Icons.Rounded.BrightnessAuto
                            ThemeMode.LIGHT -> Icons.Rounded.LightMode
                            ThemeMode.DARK -> Icons.Rounded.DarkMode
                        }
                        Icon(
                            imageVector = icon,
                            contentDescription = "Theme: ${themeMode.label}"
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (note != null) {
                FontToolbar(
                    richTextState = activeRichTextState,
                    selectedFont = activeFont,
                    canIndent = activeBlock != null,
                    currentIndentLevel = activeBlock?.indentLevel ?: 0,
                    onFontSelected = { font ->
                        activeTextBlockId?.let { id ->
                            viewModel.updateTextBlockFont(id, font)
                        }
                    },
                    onDecreaseIndent = {
                        activeBlockId?.let { id ->
                            viewModel.changeBlockIndent(id, delta = -1)
                        }
                    },
                    onIncreaseIndent = {
                        activeBlockId?.let { id ->
                            viewModel.changeBlockIndent(id, delta = 1)
                        }
                    },
                    onAddTextBlock = {
                        pendingFocusBlockId = viewModel.addTextBlock(afterBlockId = activeBlockId)
                    },
                    onAddChecklistItem = {
                        pendingFocusBlockId = viewModel.addChecklistItem(afterBlockId = activeBlockId)
                    },
                    modifier = Modifier
                        .navigationBarsPadding()
                        .imePadding()
                )
            }
        }
    ) { innerPadding ->
        if (note == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "note-title") {
                    val titleCrdt = remember(note.id) { CrdtText(note.resolveTitleCrdt()) }
                    var titleValue by remember(note.id) {
                        mutableStateOf(
                            TextFieldValue(
                                text = note.title,
                                selection = TextRange(note.title.length)
                            )
                        )
                    }

                    LaunchedEffect(note.titleCrdt, note.title) {
                        val remoteSnapshot = note.resolveTitleCrdt()
                        val startAnchor = titleCrdt.captureCursor(titleValue.selection.start)
                        val endAnchor = titleCrdt.captureCursor(titleValue.selection.end)
                        if (titleCrdt.mergeSnapshot(remoteSnapshot)) {
                            val mergedTitle = titleCrdt.toPlainText()
                            if (mergedTitle != titleValue.text) {
                                val nextStart = titleCrdt.resolveCursor(startAnchor).coerceIn(0, mergedTitle.length)
                                val nextEnd = titleCrdt.resolveCursor(endAnchor).coerceIn(0, mergedTitle.length)
                                titleValue = TextFieldValue(
                                    text = mergedTitle,
                                    selection = TextRange(nextStart, nextEnd)
                                )
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                    ) {
                        // --- REPLACE START ---
                        if (titleValue.text.isEmpty()) {
                            Text(
                                text = "Title",
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        BasicTextField(
                            value = titleValue,
                            onValueChange = { next ->
                                val ops = titleCrdt.applyLocalText(next.text, viewModel.localDeviceId)
                                titleValue = next
                                if (ops.isNotEmpty()) {
                                    viewModel.applyLocalTitleOps(ops)
                                }
                            },
                            // --- REPLACE END ---
                            modifier = Modifier.fillMaxWidth(),
                            textStyle = MaterialTheme.typography.headlineMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Bold
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary)
                        )
                    }
                }

                items(items = note.blocks, key = { it.id }) { block ->
                    val requester = remember(block.id) { FocusRequester() }

                    LaunchedEffect(pendingFocusBlockId) {
                        if (pendingFocusBlockId == block.id) {
                            runCatching { requester.requestFocus() }
                            pendingFocusBlockId = null
                        }
                    }

                    when (block) {
                        is TextBlock -> {
                            RichTextBlockItem(
                                block = block,
                                siteId = viewModel.localDeviceId,
                                focusRequester = requester,
                                canDelete = note.blocks.size > 1,
                                onStateReady = { state ->
                                    if (activeBlockId == null) {
                                        activeBlockId = block.id
                                        activeTextBlockId = block.id
                                        activeRichTextState = state
                                    }
                                },
                                onFocused = { state ->
                                    activeBlockId = block.id
                                    activeTextBlockId = block.id
                                    activeRichTextState = state
                                },
                                onBlockOps = { ops, html, htmlChanged, flushImmediately ->
                                    viewModel.applyLocalTextBlockOps(
                                        blockId = block.id,
                                        ops = ops,
                                        html = html,
                                        htmlChanged = htmlChanged,
                                        flushImmediately = flushImmediately
                                    )
                                },
                                onDelete = {
                                    viewModel.deleteBlock(block.id)
                                }
                            )
                        }

                        is ChecklistItemBlock -> {
                            ChecklistRow(
                                item = block,
                                siteId = viewModel.localDeviceId,
                                focusRequester = requester,
                                onFocused = {
                                    activeBlockId = block.id
                                    activeTextBlockId = null
                                    activeRichTextState = null
                                },
                                onCheckedChange = { checked ->
                                    viewModel.toggleChecklistItem(block.id, checked)
                                },
                                onTextOps = { ops ->
                                    viewModel.applyLocalChecklistOps(block.id, ops)
                                },
                                onAddNext = {
                                    pendingFocusBlockId = viewModel.addChecklistItem(
                                        afterBlockId = block.id,
                                        indentLevel = block.indentLevel
                                    )
                                },
                                onDelete = {
                                    viewModel.deleteBlock(block.id)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
    if (showPeersSheet && note != null) {
        PeersSheet(
            targetNote = note,
            sheetState = peersSheetState,
            onToggleNoteShared = { shared -> viewModel.setShared(shared) },
            onDismiss = { showPeersSheet = false }
        )
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun RichTextBlockItem(
    block: TextBlock,
    siteId: String,
    focusRequester: FocusRequester,
    canDelete: Boolean,
    onStateReady: (RichTextState) -> Unit,
    onFocused: (RichTextState) -> Unit,
    onBlockOps: (List<CrdtOp>, String, Boolean, Boolean) -> Unit,
    onDelete: () -> Unit
) {
    val richTextState = remember(block.id) {
        RichTextState().apply {
            if (block.html.isNotEmpty()) {
                setHtml(block.html)
            }
        }
    }
    val localCrdt = remember(block.id) { CrdtText(block.resolveTextCrdt()) }
    var lastSyncedHtml by remember(block.id) { mutableStateOf(block.html) }
    var lastEmittedPlain by remember(block.id) { mutableStateOf(richTextState.annotatedString.text) }
    var lastEmittedHtml by remember(block.id) { mutableStateOf(richTextState.toHtml()) }
    val currentOnBlockOps by rememberUpdatedState(onBlockOps)
    val lifecycleOwner = LocalLifecycleOwner.current

    fun flushLocalState(plain: String, html: String, flushImmediately: Boolean) {
        val plainChanged = plain != lastEmittedPlain
        val htmlChanged = html != lastEmittedHtml
        if (!plainChanged && !htmlChanged && !flushImmediately) return
        val ops = if (plainChanged) localCrdt.applyLocalText(plain, siteId) else emptyList()
        if (ops.isNotEmpty() || htmlChanged) {
            lastEmittedPlain = plain
            lastEmittedHtml = html
            lastSyncedHtml = html
            currentOnBlockOps(ops, html, htmlChanged, flushImmediately)
        }
    }

    LaunchedEffect(richTextState) {
        onStateReady(richTextState)
    }

    LaunchedEffect(richTextState, block.id) {
        snapshotFlow { richTextState.annotatedString.text to richTextState.toHtml() }
            .distinctUntilChanged()
            .debounce(50)
            .collect { (plain, html) ->
                if (plain != lastEmittedPlain || html != lastEmittedHtml) {
                    flushLocalState(plain, html, flushImmediately = false)
                }
            }
    }

    DisposableEffect(richTextState, block.id, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                flushLocalState(
                    plain = richTextState.annotatedString.text,
                    html = richTextState.toHtml(),
                    flushImmediately = true
                )
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            flushLocalState(
                plain = richTextState.annotatedString.text,
                html = richTextState.toHtml(),
                flushImmediately = true
            )
        }
    }

    LaunchedEffect(block.html, block.textCrdt) {
        val remoteSnapshot = block.resolveTextCrdt()
        val currentPlain = richTextState.annotatedString.text
        val currentHtml = richTextState.toHtml()
        if (currentPlain != lastEmittedPlain || currentHtml != lastEmittedHtml) {
            flushLocalState(currentPlain, currentHtml, flushImmediately = false)
            return@LaunchedEffect
        }

        val cursorAnchor = localCrdt.captureCursor(richTextState.selection.end)
        val crdtChanged = localCrdt.mergeSnapshot(remoteSnapshot)
        val htmlChangedRemotely = block.html != lastSyncedHtml

        if (crdtChanged || htmlChangedRemotely) {
            val mergedPlain = localCrdt.toPlainText()
            if (mergedPlain != currentPlain || htmlChangedRemotely) {
                richTextState.setHtml(block.html)
                val targetCursor = localCrdt.resolveCursor(cursorAnchor)
                    .coerceIn(0, richTextState.annotatedString.text.length)
                richTextState.selection = TextRange(targetCursor)
                lastSyncedHtml = block.html
                lastEmittedPlain = richTextState.annotatedString.text
                lastEmittedHtml = richTextState.toHtml()
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (block.indentLevel * 24).dp),
        verticalAlignment = Alignment.Top
    ) {
        BasicRichTextEditor(
            state = richTextState,
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .focusRequester(focusRequester)
                .onFocusChanged { state ->
                    if (state.isFocused) {
                        onFocused(richTextState)
                    }
                },
            textStyle = MaterialTheme.typography.bodyLarge.copy(
                color = MaterialTheme.colorScheme.onSurface,
                fontFamily = block.defaultFont.toComposeFontFamily()
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            decorationBox = { innerTextField ->
                Box(modifier = Modifier.fillMaxWidth()) {
                    if (richTextState.annotatedString.text.isEmpty()) {
                        Text(
                            text = "Start writing...",
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontFamily = block.defaultFont.toComposeFontFamily()
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    innerTextField()
                }
            }
        )

        if (canDelete) {
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Delete text block"
                )
            }
        }
    }

}