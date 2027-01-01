package com.example.auranote.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BrightnessAuto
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.auranote.data.model.CanvasAlign
import com.example.auranote.data.model.CanvasFormatting
import com.example.auranote.data.model.CanvasFormattingOps
import com.example.auranote.data.model.CanvasStyleSpan
import com.example.auranote.data.model.CanvasTypingStyle
import com.example.auranote.data.model.CrdtText
import com.example.auranote.data.model.CrdtTextSnapshot
import com.example.auranote.data.model.resolveTextCrdt
import com.example.auranote.data.model.resolveTitleCrdt
import com.example.auranote.data.model.toCanvasBlock
import com.example.auranote.p2p.SocketLinkState
import com.example.auranote.ui.peers.PeersSheet
import com.example.auranote.ui.peers.PeersSheetState
import com.example.auranote.ui.theme.ThemeMode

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
    val bodyFocusRequester = remember(noteId) { FocusRequester() }
    val scrollState = rememberScrollState()
    val canvasTapInteraction = remember { MutableInteractionSource() }
    val density = LocalDensity.current
    var bodyIsFocused by remember(noteId) { mutableStateOf(false) }
    var latestCursorRect by remember(noteId) { mutableStateOf<Rect?>(null) }
    var titleAreaHeightPx by remember(noteId) { mutableIntStateOf(0) }
    var scrollRequestTrigger by remember(noteId) { mutableIntStateOf(0) }
    var lastViewportHeightPx by remember(noteId) { mutableFloatStateOf(0f) }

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
    val canvasBlock = remember(note?.id, note?.blocks) { note?.toCanvasBlock() }
    val titleCrdt = remember(note?.id) {
        CrdtText(note?.resolveTitleCrdt() ?: CrdtTextSnapshot())
    }
    val bodyCrdt = remember(note?.id) {
        CrdtText(canvasBlock?.resolveTextCrdt() ?: CrdtTextSnapshot())
    }
    var bodyCrdtVersion by remember(note?.id) { mutableIntStateOf(0) }

    var titleValue by remember(note?.id) {
        val initialTitle = titleCrdt.toPlainText()
        mutableStateOf(
            TextFieldValue(
                text = initialTitle,
                selection = TextRange(initialTitle.length)
            )
        )
    }

    var bodyValue by remember(note?.id) {
        val initialBody = bodyCrdt.toPlainText()
        mutableStateOf(
            TextFieldValue(
                text = initialBody,
                selection = TextRange(initialBody.length)
            )
        )
    }

    var localFormatting by remember(note?.id) {
        mutableStateOf(canvasBlock?.canvasFormatting ?: CanvasFormatting())
    }
    var lastSyncedFormattingTs by remember(note?.id) {
        mutableLongStateOf(canvasBlock?.formattingUpdatedAt ?: 0L)
    }
    var pendingTypingStyle by remember(note?.id) {
        mutableStateOf<CanvasTypingStyle?>(null)
    }

    LaunchedEffect(note?.titleCrdt) {
        val remoteSnapshot = note?.resolveTitleCrdt() ?: return@LaunchedEffect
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

    LaunchedEffect(canvasBlock?.textCrdt, canvasBlock?.canvasFormatting, canvasBlock?.formattingUpdatedAt) {
        val block = canvasBlock ?: return@LaunchedEffect
        val remoteSnapshot = block.resolveTextCrdt()
        val beforeNodes = bodyCrdt.snapshot().nodes
        val startAnchor = bodyCrdt.captureCursor(bodyValue.selection.start)
        val endAnchor = bodyCrdt.captureCursor(bodyValue.selection.end)
        val crdtChanged = bodyCrdt.mergeSnapshot(remoteSnapshot)

        if (crdtChanged) {
            val afterNodes = bodyCrdt.snapshot().nodes
            val mergedBody = bodyCrdt.toPlainText()
            bodyCrdtVersion++
            localFormatting = if (block.formattingUpdatedAt > lastSyncedFormattingTs) {
                lastSyncedFormattingTs = block.formattingUpdatedAt
                CanvasFormattingOps.remapForCrdt(
                    formatting = block.canvasFormatting,
                    oldNodes = remoteSnapshot.nodes,
                    newNodes = afterNodes
                ).copy(lineAlignments = localFormatting.lineAlignments + block.canvasFormatting.lineAlignments)
            } else {
                CanvasFormattingOps.remapForCrdt(
                    formatting = localFormatting,
                    oldNodes = beforeNodes,
                    newNodes = afterNodes
                )
            }
            if (mergedBody != bodyValue.text) {
                val nextStart = bodyCrdt.resolveCursor(startAnchor).coerceIn(0, mergedBody.length)
                val nextEnd = bodyCrdt.resolveCursor(endAnchor).coerceIn(0, mergedBody.length)
                bodyValue = TextFieldValue(
                    text = mergedBody,
                    selection = TextRange(nextStart, nextEnd)
                )
            }
        } else if (block.formattingUpdatedAt > lastSyncedFormattingTs) {
            lastSyncedFormattingTs = block.formattingUpdatedAt
            localFormatting = block.canvasFormatting
        }
    }

    val lineAnchors = remember(bodyCrdtVersion) {
        CanvasFormattingOps.computeLineAnchors(bodyCrdt.snapshot().nodes)
    }

    val currentLine = remember(bodyValue.text, bodyValue.selection) {
        val pos = bodyValue.selection.min
        parseCanvasLines(bodyValue.text).firstOrNull { pos >= it.start && pos <= it.end }
    }

    val currentAlign = remember(lineAnchors, currentLine?.index, localFormatting.lineAlignments) {
        val idx = currentLine?.index ?: 0
        lineAnchors.getOrNull(idx)?.let { localFormatting.lineAlignments[it] } ?: CanvasAlign.LEFT
    }

    val activeStyle = pendingTypingStyle ?: remember(localFormatting, bodyValue.selection) {
        CanvasFormattingOps.resolveTypingStyle(
            formatting = localFormatting,
            selectionStart = bodyValue.selection.min,
            selectionEnd = bodyValue.selection.max
        )
    }

    val toolbarState = CanvasToolbarState(
        isChecklistLine = currentLine?.markerType == ListMarkerType.CHECKLIST,
        isBulletLine = currentLine?.markerType == ListMarkerType.BULLET,
        isNumberedLine = currentLine?.markerType == ListMarkerType.NUMBERED,
        isBold = activeStyle.bold,
        isItalic = activeStyle.italic,
        isUnderline = activeStyle.underline,
        isStrikethrough = activeStyle.strikethrough,
        fontSizeSp = activeStyle.fontSizeSp ?: 16,
        colorArgb = activeStyle.colorArgb,
        textAlign = currentAlign
    )

    fun commitBodyValue(next: TextFieldValue) {
        val prev = bodyValue
        val blockId = canvasBlock?.id
        if (next.text == prev.text) {
            if (next.selection != prev.selection) {
                pendingTypingStyle = null
            }
            bodyValue = next
            return
        }

        val ops = bodyCrdt.applyLocalText(next.text, viewModel.localDeviceId)
        val newNodes = bodyCrdt.snapshot().nodes
        bodyCrdtVersion++

        val shifted = CanvasFormattingOps.shiftForLocalEdit(
            formatting = localFormatting,
            oldText = prev.text,
            newText = next.text,
            typingStyle = pendingTypingStyle
        )
        val nextFormatting = CanvasFormattingOps.inheritAlignmentOnNewline(
            formatting = shifted,
            oldText = prev.text,
            newText = next.text,
            newNodes = newNodes
        )
        val formattingChanged = nextFormatting != localFormatting
        localFormatting = nextFormatting
        bodyValue = next

        if (blockId != null && (ops.isNotEmpty() || formattingChanged)) {
            val newFmtTs = viewModel.applyLocalCanvasOps(
                blockId = blockId,
                ops = ops,
                formatting = if (formattingChanged) nextFormatting else null
            )
            if (newFmtTs != null) {
                lastSyncedFormattingTs = newFmtTs
            }
        }
    }

    fun applyStyleUpdate(
        transformRange: (List<CanvasStyleSpan>, Int, Int, Int) -> List<CanvasStyleSpan>,
        updateTyping: (CanvasTypingStyle) -> CanvasTypingStyle
    ) {
        val blockId = canvasBlock?.id ?: return
        if (bodyValue.selection.collapsed) {
            val base = pendingTypingStyle ?: CanvasFormattingOps.resolveTypingStyle(
                localFormatting,
                bodyValue.selection.start,
                bodyValue.selection.end
            )
            pendingTypingStyle = updateTyping(base)
        } else {
            val nextSpans = transformRange(
                localFormatting.spans,
                bodyValue.selection.min,
                bodyValue.selection.max,
                bodyValue.text.length
            )
            val nextFormatting = localFormatting.copy(spans = nextSpans)
            if (nextFormatting != localFormatting) {
                localFormatting = nextFormatting
                lastSyncedFormattingTs = viewModel.applyCanvasFormatting(blockId, nextFormatting)
            }
        }
        runCatching { bodyFocusRequester.requestFocus() }
    }

    fun applyAlignSelection(align: CanvasAlign) {
        val blockId = canvasBlock?.id ?: return
        val lines = parseCanvasLines(bodyValue.text)
        val selMin = bodyValue.selection.min
        val selMax = bodyValue.selection.max
        val collapsed = bodyValue.selection.collapsed
        val targetLines = lines.filter { line ->
            if (collapsed) selMin >= line.start && selMin <= line.end
            else line.end >= selMin && line.start < selMax
        }.ifEmpty { listOfNotNull(lines.lastOrNull()) }

        val nodes = bodyCrdt.snapshot().nodes
        val nextMap = localFormatting.lineAlignments.toMutableMap()
        for (line in targetLines) {
            val anchor = CanvasFormattingOps.lineAnchorForLine(nodes, line.index) ?: continue
            if (align == CanvasAlign.LEFT) nextMap.remove(anchor) else nextMap[anchor] = align
        }
        val nextFormatting = localFormatting.copy(lineAlignments = nextMap)
        if (nextFormatting != localFormatting) {
            localFormatting = nextFormatting
            lastSyncedFormattingTs = viewModel.applyCanvasFormatting(blockId, nextFormatting)
        }
        runCatching { bodyFocusRequester.requestFocus() }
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
            if (note != null && canvasBlock != null) {
                FontToolbar(
                    state = toolbarState,
                    selectedFont = canvasBlock.defaultFont,
                    canIndent = true,
                    currentIndentLevel = canvasBlock.indentLevel,
                    onFontSelected = { font ->
                        viewModel.updateTextBlockFont(canvasBlock.id, font)
                    },
                    onFontSizeSelected = { sizeSp ->
                        applyStyleUpdate(
                            transformRange = { spans, lo, hi, maxLen ->
                                CanvasFormattingOps.applyTransform(spans, lo, hi, maxLen) {
                                    it.copy(fontSizeSp = if (sizeSp == 16) null else sizeSp)
                                }
                            },
                            updateTyping = { it.copy(fontSizeSp = if (sizeSp == 16) null else sizeSp) }
                        )
                    },
                    onToggleBold = {
                        applyStyleUpdate(
                            transformRange = { spans, lo, hi, maxLen ->
                                CanvasFormattingOps.toggleBooleanInRange(
                                    spans, lo, hi, maxLen,
                                    getter = { it.bold },
                                    setter = { s, v -> s.copy(bold = v) }
                                )
                            },
                            updateTyping = { it.copy(bold = !it.bold) }
                        )
                    },
                    onToggleItalic = {
                        applyStyleUpdate(
                            transformRange = { spans, lo, hi, maxLen ->
                                CanvasFormattingOps.toggleBooleanInRange(
                                    spans, lo, hi, maxLen,
                                    getter = { it.italic },
                                    setter = { s, v -> s.copy(italic = v) }
                                )
                            },
                            updateTyping = { it.copy(italic = !it.italic) }
                        )
                    },
                    onToggleUnderline = {
                        applyStyleUpdate(
                            transformRange = { spans, lo, hi, maxLen ->
                                CanvasFormattingOps.toggleBooleanInRange(
                                    spans, lo, hi, maxLen,
                                    getter = { it.underline },
                                    setter = { s, v -> s.copy(underline = v) }
                                )
                            },
                            updateTyping = { it.copy(underline = !it.underline) }
                        )
                    },
                    onToggleStrikethrough = {
                        applyStyleUpdate(
                            transformRange = { spans, lo, hi, maxLen ->
                                CanvasFormattingOps.toggleBooleanInRange(
                                    spans, lo, hi, maxLen,
                                    getter = { it.strikethrough },
                                    setter = { s, v -> s.copy(strikethrough = v) }
                                )
                            },
                            updateTyping = { it.copy(strikethrough = !it.strikethrough) }
                        )
                    },
                    onColorSelected = { colorArgb ->
                        applyStyleUpdate(
                            transformRange = { spans, lo, hi, maxLen ->
                                CanvasFormattingOps.applyTransform(spans, lo, hi, maxLen) {
                                    it.copy(colorArgb = colorArgb)
                                }
                            },
                            updateTyping = { it.copy(colorArgb = colorArgb) }
                        )
                    },
                    onToggleChecklist = {
                        commitBodyValue(toggleListMarkerAtSelection(bodyValue, ListMarkerType.CHECKLIST))
                        runCatching { bodyFocusRequester.requestFocus() }
                    },
                    onToggleBulletList = {
                        commitBodyValue(toggleListMarkerAtSelection(bodyValue, ListMarkerType.BULLET))
                        runCatching { bodyFocusRequester.requestFocus() }
                    },
                    onToggleNumberedList = {
                        commitBodyValue(toggleListMarkerAtSelection(bodyValue, ListMarkerType.NUMBERED))
                        runCatching { bodyFocusRequester.requestFocus() }
                    },
                    onAlignSelected = ::applyAlignSelection,
                    onDecreaseIndent = {
                        viewModel.changeBlockIndent(canvasBlock.id, delta = -1)
                    },
                    onIncreaseIndent = {
                        viewModel.changeBlockIndent(canvasBlock.id, delta = 1)
                    },
                    modifier = Modifier
                        .navigationBarsPadding()
                        .imePadding()
                )
            }
        }
    ) { innerPadding ->
        if (note == null || canvasBlock == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
        } else {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                val minCanvasHeight = maxHeight
                val viewportHeightPx = with(density) { maxHeight.toPx() }
                val contentTopPaddingPx = with(density) { 12.dp.toPx() }
                val topMarginPx = with(density) { 8.dp.toPx() }
                val bottomSpacerHeight = (maxHeight * 0.5f).coerceIn(160.dp, 320.dp)

                LaunchedEffect(
                    latestCursorRect,
                    bodyIsFocused,
                    viewportHeightPx,
                    titleAreaHeightPx,
                    scrollRequestTrigger
                ) {
                    if (!bodyIsFocused || viewportHeightPx <= 0f) {
                        lastViewportHeightPx = viewportHeightPx
                        return@LaunchedEffect
                    }
                    val cursorRect = latestCursorRect ?: run {
                        lastViewportHeightPx = viewportHeightPx
                        return@LaunchedEffect
                    }

                    val viewportChanged = lastViewportHeightPx > 0f && viewportHeightPx != lastViewportHeightPx
                    lastViewportHeightPx = viewportHeightPx

                    val bodyTopInContentPx = contentTopPaddingPx + titleAreaHeightPx
                    val cursorTopInContentPx = bodyTopInContentPx + cursorRect.top
                    val cursorBottomInContentPx = bodyTopInContentPx + cursorRect.bottom
                    val comfortZoneBottomPx = viewportHeightPx * 0.90f
                    val currentScroll = scrollState.value.toFloat()

                    val targetScroll = when {
                        cursorTopInContentPx - currentScroll < topMarginPx ->
                            (cursorTopInContentPx - topMarginPx).coerceAtLeast(0f)
                        cursorBottomInContentPx - currentScroll > comfortZoneBottomPx ->
                            minOf(
                                cursorBottomInContentPx - comfortZoneBottomPx,
                                cursorTopInContentPx - topMarginPx
                            ).coerceAtLeast(0f)
                        else -> return@LaunchedEffect
                    }.roundToInt().coerceIn(0, scrollState.maxValue)

                    if (targetScroll != scrollState.value) {
                        if (viewportChanged) {
                            scrollState.scrollTo(targetScroll)
                        } else {
                            scrollState.animateScrollTo(targetScroll)
                        }
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(scrollState)
                        .heightIn(min = minCanvasHeight)
                        .clickable(
                            interactionSource = canvasTapInteraction,
                            indication = null
                        ) {
                            val end = bodyValue.text.length
                            if (bodyValue.selection != TextRange(end)) {
                                bodyValue = bodyValue.copy(selection = TextRange(end))
                                pendingTypingStyle = null
                            }
                            scrollRequestTrigger++
                            runCatching { bodyFocusRequester.requestFocus() }
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { titleAreaHeightPx = it.height }
                            .padding(bottom = 12.dp)
                    ) {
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
                            onValueChange = { incoming ->
                                val next = cleanPastedInput(titleValue, incoming) ?: incoming
                                val ops = titleCrdt.applyLocalText(next.text, viewModel.localDeviceId)
                                titleValue = next
                                if (ops.isNotEmpty()) {
                                    viewModel.applyLocalTitleOps(ops)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.headlineMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Bold
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(
                                onNext = { runCatching { bodyFocusRequester.requestFocus() } }
                            )
                        )
                    }

                    CanvasBodyEditor(
                        value = bodyValue,
                        formatting = localFormatting,
                        lineAnchors = lineAnchors,
                        onValueChange = { incoming ->
                            commitBodyValue(processCanvasInput(bodyValue, incoming))
                        },
                        onToggleLineChecked = { lineIndex ->
                            commitBodyValue(toggleCheckedAtLine(bodyValue, lineIndex))
                        },
                        focusRequester = bodyFocusRequester,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                            fontFamily = canvasBlock.defaultFont.toComposeFontFamily(),
                            lineHeight = TextUnit.Unspecified,
                            platformStyle = PlatformTextStyle(includeFontPadding = true)
                        ),
                        onCursorRectChanged = { latestCursorRect = it },
                        onFocusChanged = { bodyIsFocused = it },
                        modifier = Modifier.padding(start = (canvasBlock.indentLevel * 24).dp)
                    )

                    Spacer(modifier = Modifier.height(bottomSpacerHeight))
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