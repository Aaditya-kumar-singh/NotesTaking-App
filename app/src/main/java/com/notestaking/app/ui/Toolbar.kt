package com.notestaking.app.ui

import android.animation.ValueAnimator
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.notestaking.app.R
import com.notestaking.app.core.model.Rgba
import com.notestaking.app.core.tools.Tool
import com.notestaking.app.core.tools.EraseMode
import com.notestaking.app.core.tools.ToolConfig
import com.notestaking.app.core.tools.ToolConversions
import com.notestaking.app.core.tools.ToolbarItem
import com.notestaking.app.core.tools.ToolbarLayout
import com.notestaking.app.platform.ImageDecoder
import com.notestaking.app.ui.icons.NotesTakingIcons
import com.notestaking.app.ui.theme.LocalPalette
import com.notestaking.app.ui.theme.toComposeColor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Describe actual ink and stroke settings without changing the saved preset. */
internal fun strokeStyleDescription(
    tool: Tool,
    config: ToolConfig,
    activeInk: Rgba,
    name: String,
    colourLabel: String,
    widthLabel: String,
    pressureLabel: String,
    sensitivityLabel: String,
    offLabel: String,
): String {
    val ink = config.colorOverride ?: activeInk
    val base = "$name, $colourLabel ${Rgba.toHex(ink)}, $widthLabel ${"%.1f".format(config.baseWidth)}"
    if (tool != Tool.PEN && tool != Tool.CALLIGRAPHY && tool != Tool.SPEED && tool != Tool.TAPER) return base
    val value = if (config.pressureEnabled) {
        "$sensitivityLabel ${ToolConversions.minFactorToSensitivity(config.pressureMinFactor).roundToInt()}%"
    } else offLabel
    return "$base, $pressureLabel $value"
}

/** The armed stroke preview is shared by paged and infinite toolbars. */
@Composable
internal fun strokeToolAnnouncement(host: ToolPopupHost, tool: Tool, name: String): String {
    val config = host.toolConfig(tool)
    val activeInk = host.hostToolbarColors.getOrNull(host.hostActiveColorIndex) ?: config.rgba
    return strokeStyleDescription(
        tool, config, activeInk, name,
        stringResource(R.string.colour), stringResource(R.string.caption_width),
        stringResource(R.string.caption_pressure), stringResource(R.string.caption_sensitivity),
        stringResource(R.string.off),
    )
}

internal fun pdfReadingToolbarActive(hasPdf: Boolean, tool: Tool): Boolean = hasPdf && tool == Tool.PAN

/** Reading PDF uses a short navigation-first strip; the saved annotation layout stays untouched. */
internal fun toolbarSectionsWithoutHeader(
    sections: List<List<ToolbarItem>>,
    headerChromeVisible: Boolean,
): List<List<ToolbarItem>> =
    if (!headerChromeVisible) sections else sections
        .map { section -> section.filterNot { it == ToolbarItem.HOME || it == ToolbarItem.TITLE } }
        .filter { it.isNotEmpty() }

internal fun pagedToolbarSections(
    layout: ToolbarLayout,
    readingPdf: Boolean,
    headerChromeVisible: Boolean = false,
): List<List<ToolbarItem>> = toolbarSectionsWithoutHeader(
    if (readingPdf) listOf(listOf(
        ToolbarItem.PAGE_NAV, ToolbarItem.SIDEBAR, ToolbarItem.FIT,
        ToolbarItem.FULLSCREEN, ToolbarItem.HOME,
    )) else layout.visibleSections.map { section -> section.visibleEntries.map { it.item } },
    headerChromeVisible,
)

/** Document/navigation controls stay separate from ink and editing tools. */
private val PAGED_NOTE_ACTIONS = setOf(
    ToolbarItem.HOME, ToolbarItem.TITLE, ToolbarItem.SIDEBAR, ToolbarItem.IMAGE,
    ToolbarItem.UNDO, ToolbarItem.REDO, ToolbarItem.PAGE_NAV, ToolbarItem.STYLES,
    ToolbarItem.MARGINS, ToolbarItem.VIEW, ToolbarItem.ZOOM, ToolbarItem.FIT,
    ToolbarItem.ZOOM_LOCK, ToolbarItem.FULLSCREEN,
)

internal fun splitPagedToolbarSections(
    sections: List<List<ToolbarItem>>,
    actionsOnly: Boolean,
): List<List<ToolbarItem>> = sections.map { section ->
    section.filter { (it in PAGED_NOTE_ACTIONS) == actionsOnly }
}.filter { it.isNotEmpty() }

@Composable
fun Toolbar(
    editor: Editor,
    onToggleFullscreen: () -> Unit,
    onOpenBackstage: () -> Unit,
    onInsertImage: () -> Unit,
    onAddStickers: () -> Unit,
    onClosePane: (() -> Unit)? = null,
    onImportTemplate: () -> Unit = {},
    onInsertAudio: () -> Unit = {},
    onRecordAudio: () -> Unit = {},
    onTakePhoto: () -> Unit = {},
    headerChromeVisible: Boolean = false,
    actionsOnly: Boolean = false,
) {
    // The six stroke tools use the designed vector drawables (res/drawable/ic_stroke_*),
    // tinted at the call site like every other icon; the rest use the built-in line set.
    val toolIcons: Map<Tool, ImageVector> = mapOf(
        Tool.PEN to ImageVector.vectorResource(R.drawable.ic_stroke_regular),
        Tool.DASHED to ImageVector.vectorResource(R.drawable.ic_stroke_dashed),
        Tool.CALLIGRAPHY to ImageVector.vectorResource(R.drawable.ic_stroke_calligraphy),
        Tool.SPEED to ImageVector.vectorResource(R.drawable.ic_stroke_speed),
        Tool.TAPER to ImageVector.vectorResource(R.drawable.ic_stroke_taper),
        Tool.HIGHLIGHTER to ImageVector.vectorResource(R.drawable.ic_stroke_highlighter),
        Tool.ERASER to NotesTakingIcons.eraser,
        Tool.PAN to NotesTakingIcons.pan,
        Tool.SELECT to NotesTakingIcons.select,
        Tool.LASSO to NotesTakingIcons.lasso,
        Tool.SCREENSHOT to NotesTakingIcons.scissors,
        Tool.SHAPE to NotesTakingIcons.shape,
        Tool.TEXT to NotesTakingIcons.text,
        Tool.TEXT_BOX to NotesTakingIcons.textBox,
        Tool.MARKUP to NotesTakingIcons.markup,
        Tool.TAPE to NotesTakingIcons.tape,
    )
    var configForTool by remember { mutableStateOf<Tool?>(null) }
    var switcherIndex by remember { mutableStateOf<Int?>(null) }
    var renaming by remember { mutableStateOf(false) }
    val readingPdf = pdfReadingToolbarActive(editor.hasPdf, editor.tool)
    LaunchedEffect(readingPdf) {
        if (readingPdf) {
            configForTool = null
            switcherIndex = null
        }
    }
    // Note actions stay docked; the drawing strip retains its chosen edge and floating preference.
    ToolbarFrame(
        armed = if (actionsOnly) null else editor.tool,
        collapsed = if (actionsOnly) null else ({ expand ->
            ToolbarIcon(
                toolIcons[editor.tool] ?: NotesTakingIcons.edit,
                stringResource(editor.tool.labelRes),
                active = true,
                reportSelection = true,
                onClick = expand,
            )
            val selectedInk = editor.toolbarColors.getOrNull(editor.activeColorIndex)
            if (selectedInk != null) Swatch(selectedInk.toComposeColor(), active = true, ink = selectedInk, onClick = expand)
            PagedCanvasQuickAccess(editor, onInsertImage, onImportTemplate, null, showPageActions = false)
        }),
        pinnedButtons = if (actionsOnly) (if (readingPdf) 0 else 1) + (if (editor.hasPdf) 1 else 0) + (if (!headerChromeVisible && onClosePane != null) 1 else 0) else 0,
        trailing = if (actionsOnly) null else ({ PagedCanvasQuickAccess(editor, onInsertImage, onImportTemplate, null, showPageActions = false) }),
        pinned = {
            if (actionsOnly) {
                if (!readingPdf) PinnedPageInsertion(editor)
                if (editor.hasPdf) PdfModeButton(editor)
                if (!headerChromeVisible) onClosePane?.let { ClosePaneButton(it) }
            }
        },
    ) {
        // Preserve saved custom visibility and ordering within each independent toolbar.
        val sections = pagedToolbarSections(editor.toolbarLayout, readingPdf, headerChromeVisible)
        splitPagedToolbarSections(sections, actionsOnly).forEachIndexed { si, section ->
            if (si > 0) Separator()
            section.forEach { item ->
                ToolbarItemView(
                    editor = editor,
                    item = item,
                    toolIcons = toolIcons,
                    configForTool = configForTool,
                    setConfigForTool = { configForTool = it },
                    switcherIndex = switcherIndex,
                    setSwitcherIndex = { switcherIndex = it },
                    onRename = { renaming = true },
                    onOpenBackstage = onOpenBackstage,
                    onInsertImage = onInsertImage,
                    onAddStickers = onAddStickers,
                    onToggleFullscreen = onToggleFullscreen,
                    onImportTemplate = onImportTemplate,
                    onInsertAudio = onInsertAudio,
                    onRecordAudio = onRecordAudio,
                    onTakePhoto = onTakePhoto,
                )
            }
        }
    }

    if (renaming) {
        val renameFailed = stringResource(R.string.err_rename_note)
        RenameDialog(
            initial = editor.title,
            onConfirm = { name ->
                renaming = false
                if (!editor.renameCurrentDocument(name)) editor.message = renameFailed
            },
            onDismiss = { renaming = false },
        )
    }
}

/** Page arrows move between rows, not between pages within a two-page spread. */
internal fun pageNavigationEnabled(row: IntRange, pageCount: Int, forward: Boolean): Boolean =
    if (forward) row.last < pageCount - 1 else row.first > 0

/** Match CanvasState's zoom clamp and tolerance so boundary buttons cannot offer no-op steps. */
internal fun toolbarZoomStepEnabled(zoom: Double, minZoom: Double, maxZoom: Double, locked: Boolean, zoomIn: Boolean): Boolean =
    !locked && (if (zoomIn) zoom < maxZoom - 1e-9 else zoom > minZoom + 1e-9)

/** Renders one toolbar item by id, reusing the same controls/popups the bar has always used. */
@Composable
private fun ToolbarItemView(
    editor: Editor,
    item: ToolbarItem,
    toolIcons: Map<Tool, ImageVector>,
    configForTool: Tool?,
    setConfigForTool: (Tool?) -> Unit,
    switcherIndex: Int?,
    setSwitcherIndex: (Int?) -> Unit,
    onRename: () -> Unit,
    onOpenBackstage: () -> Unit,
    onInsertImage: () -> Unit,
    onAddStickers: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onImportTemplate: () -> Unit,
    onInsertAudio: () -> Unit,
    onRecordAudio: () -> Unit,
    onTakePhoto: () -> Unit,
) {
    when (item) {
        // Canvas-only items; a stored paged layout can never hold one, so nothing is drawn.
        ToolbarItem.WAYPOINTS, ToolbarItem.MINIMAP -> Unit

        ToolbarItem.HOME -> ToolbarIcon(NotesTakingIcons.prev, stringResource(R.string.toolbar_home)) { onOpenBackstage() }
        // Show a compact rename action on a side rail instead of hiding the Title item.
        ToolbarItem.TITLE -> {
            val renameLabel = stringResource(R.string.rename_note)
            if (LocalBar.current.vertical) {
                ToolbarIcon(NotesTakingIcons.edit, renameLabel, onClick = onRename)
            } else {
                Tooltip(renameLabel) {
                    Label(
                        if (editor.state.document.displayName == null && editor.state.document.path == null) stringResource(R.string.untitled) else editor.title,
                        modifier = Modifier.widthIn(max = 160.dp).toolbarTextAction(renameLabel, onRename),
                    )
                }
            }
        }
        ToolbarItem.SIDEBAR ->
            ToolbarIcon(NotesTakingIcons.sidebar, stringResource(R.string.side_panel), active = editor.sidebarVisible, reportSelection = true, shortcut = Keys.SIDEBAR) { editor.toggleSidebar() }

        ToolbarItem.PEN, ToolbarItem.DASHED, ToolbarItem.CALLIGRAPHY, ToolbarItem.SPEED,
        ToolbarItem.TAPER, ToolbarItem.HIGHLIGHTER, ToolbarItem.ERASER, ToolbarItem.PAN,
        ToolbarItem.SELECT, ToolbarItem.LASSO, ToolbarItem.SCREENSHOT, ToolbarItem.SHAPE,
        ToolbarItem.TEXT, ToolbarItem.TEXT_BOX, ToolbarItem.TAPE -> {
            val tool = Tool.fromId(item.id)
            if (tool != null) ToolButton(editor, tool, toolIcons[tool], configForTool, setConfigForTool)
        }

        // Marks a PDF's text, so a note without a PDF has no use for it.
        ToolbarItem.MARKUP ->
            if (editor.hasPdf) ToolButton(editor, Tool.MARKUP, toolIcons[Tool.MARKUP], configForTool, setConfigForTool)

        ToolbarItem.WAND ->
            ToolbarIcon(NotesTakingIcons.magicWand, stringResource(R.string.tool_wand), active = editor.wandEnabled, reportSelection = true) { editor.toggleWand() }
        ToolbarItem.RULER ->
            ToolbarIcon(NotesTakingIcons.ruler, stringResource(R.string.tool_ruler), active = editor.rulerVisible, reportSelection = true) { editor.toggleRuler() }

        ToolbarItem.IMAGE -> NoteInsertMenu(editor, onInsertImage, onTakePhoto, onAddStickers, onInsertAudio, onRecordAudio)

        ToolbarItem.UNDO -> ToolbarIcon(NotesTakingIcons.undo, stringResource(R.string.undo), enabled = editor.canUndo, shortcut = Keys.UNDO) { editor.undo() }
        ToolbarItem.REDO -> ToolbarIcon(NotesTakingIcons.redo, stringResource(R.string.redo), enabled = editor.canRedo, shortcut = Keys.REDO) { editor.redo() }

        ToolbarItem.PAGE_NAV -> {
            val currentRow = if (editor.pageCount > 0) editor.state.rowOf(editor.pageIndex) else 0..0
            ToolbarIcon(
                NotesTakingIcons.prev, stringResource(R.string.previous_page),
                enabled = pageNavigationEnabled(currentRow, editor.pageCount, forward = false),
                shortcut = Keys.PREV_PAGE,
            ) { editor.prevPage() }
            var jumpOpen by remember { mutableStateOf(false) }
            Box {
                val jumpLabel = stringResource(R.string.title_go_to_page)
                val pageDescription = stringResource(R.string.page_position_count, editor.pageIndex + 1, editor.pageCount)
                Tooltip(jumpLabel) {
                    PageCounter(
                        editor.pageIndex + 1,
                        editor.pageCount,
                        Modifier.semantics { contentDescription = pageDescription }
                            .toolbarTextAction(jumpLabel) { jumpOpen = true },
                    )
                }
                if (jumpOpen) PageJumpPopup(editor) { jumpOpen = false }
            }
            ToolbarIcon(
                NotesTakingIcons.next, stringResource(R.string.next_page),
                enabled = pageNavigationEnabled(currentRow, editor.pageCount, forward = true),
                shortcut = Keys.NEXT_PAGE,
            ) { editor.nextPage() }
        }
        ToolbarItem.STYLES -> StylesButton(editor, onImportTemplate)
        ToolbarItem.MARGINS -> MarginsButton(editor)
        ToolbarItem.VIEW -> ViewButton(editor)

        ToolbarItem.ZOOM -> {
            val zoom = editor.state.zoom
            val zoomOutEnabled = toolbarZoomStepEnabled(zoom, editor.state.minZoom, editor.state.maxZoom, editor.zoomLocked, zoomIn = false)
            val zoomInEnabled = toolbarZoomStepEnabled(zoom, editor.state.minZoom, editor.state.maxZoom, editor.zoomLocked, zoomIn = true)
            ToolbarIcon(NotesTakingIcons.zoomOut, stringResource(R.string.zoom_out), enabled = zoomOutEnabled, shortcut = Keys.ZOOM_OUT) { editor.zoomOut() }
            var zoomMenuOpen by remember { mutableStateOf(false) }
            Box {
                val zoomLabel = stringResource(R.string.title_zoom)
                val zoomDescription = stringResource(R.string.caption_value_percent, zoomLabel, editor.zoomPercent)
                Tooltip(zoomLabel) {
                    Label(
                        "${editor.zoomPercent}%",
                        modifier = Modifier.semantics { contentDescription = zoomDescription }
                            .toolbarTextAction(zoomLabel) { zoomMenuOpen = true },
                    )
                }
                if (zoomMenuOpen) ZoomMenuPopup(editor) { zoomMenuOpen = false }
            }
            ToolbarIcon(NotesTakingIcons.zoomIn, stringResource(R.string.zoom_in), enabled = zoomInEnabled, shortcut = Keys.ZOOM_IN) { editor.zoomIn() }
        }
        ToolbarItem.FIT -> FitMenu(editor)
        ToolbarItem.ZOOM_LOCK -> ToolbarIcon(
            if (editor.zoomLocked) NotesTakingIcons.lock else NotesTakingIcons.unlock,
            stringResource(if (editor.zoomLocked) R.string.unlock_zoom else R.string.lock_zoom),
            active = editor.zoomLocked,
            reportSelection = true,
        ) { editor.toggleZoomLock() }

        ToolbarItem.FULLSCREEN -> ToolbarIcon(NotesTakingIcons.fullscreen, stringResource(R.string.toolbar_fullscreen), shortcut = Keys.FULLSCREEN) { onToggleFullscreen() }

        ToolbarItem.COLORS -> editor.toolbarColors.take(editor.toolbarColorCount).forEachIndexed { i, color ->
            Box {
                Swatch(
                    color = color.toComposeColor(),
                    active = i == editor.activeColorIndex,
                    drag = editor,
                    ink = color,
                    onClick = { if (i == editor.activeColorIndex) setSwitcherIndex(i) else editor.pickColor(i) },
                )
                if (switcherIndex == i) ColorSwitcherPopup(editor, i) { setSwitcherIndex(null) }
            }
        }
    }
}

/** A stroke/edit tool button: arms the tool, and re-clicking an armed config tool opens its popup. */
@Composable
private fun ToolButton(
    editor: Editor,
    tool: Tool,
    icon: ImageVector?,
    configForTool: Tool?,
    setConfigForTool: (Tool?) -> Unit,
) {
    if (icon == null) return
    val armed = editor.tool == tool
    val configurable = tool.isStroke || tool == Tool.SHAPE || tool == Tool.ERASER || tool == Tool.SELECT || tool == Tool.TEXT || tool == Tool.MARKUP || tool == Tool.TAPE
    val name = if (tool == Tool.ERASER) eraserToolbarDescription(editor) else stringResource(tool.labelRes)
    val description = if (armed && tool.isStroke) strokeToolAnnouncement(editor, tool, name) else name
    Box {
        ToolbarIcon(
            icon,
            description,
            active = armed,
            glideKey = tool,
            hint = if (armed && configurable) stringResource(R.string.tip_tap_for_settings) else null,
            shortcut = PAGED_TOOL_KEYS[tool],
        ) {
            if (armed && configurable) {
                setConfigForTool(tool)
            } else {
                editor.selectTool(tool)
                setConfigForTool(null)
            }
        }
        if (configForTool == tool) {
            when {
                tool == Tool.SHAPE -> ShapeConfigPopup(editor) { setConfigForTool(null) }
                tool == Tool.ERASER -> EraserConfigPopup(editor) { setConfigForTool(null) }
                tool == Tool.SELECT -> SelectConfigPopup(editor) { setConfigForTool(null) }
                tool == Tool.TEXT -> TextToolConfigPopup(editor) { setConfigForTool(null) }
                tool == Tool.MARKUP -> MarkupToolPopup(editor) { setConfigForTool(null) }
                tool == Tool.TAPE -> TapeConfigPopup(editor) { setConfigForTool(null) }
                else -> ToolConfigPopup(editor, tool) { setConfigForTool(null) }
            }
        }
    }
}

/** The single keys that arm a tool in a note (see [Editor.handleKeyDown]). */
private val PAGED_TOOL_KEYS = mapOf(
    Tool.PEN to "P",
    Tool.CALLIGRAPHY to "C",
    Tool.HIGHLIGHTER to "H",
    Tool.ERASER to "E",
    Tool.SELECT to "V",
    Tool.LASSO to "L",
    Tool.SHAPE to "S",
    Tool.TEXT to "T",
)

/** Renames the open note: a small prefilled text field; the ".xnote" suffix is implicit. */
@Composable
private fun RenameDialog(initial: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val confirm = { if (text.isNotBlank()) onConfirm(text) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_note)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                label = { Text(stringResource(R.string.toolbar_title)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { confirm() }),
                modifier = Modifier.focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = confirm, enabled = text.isNotBlank()) { Text(stringResource(R.string.rename)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Opens the page-styles popup (paper colour + ruling) for the document and the current page. */
@Composable
private fun StylesButton(editor: Editor, onImportTemplate: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    PrewarmTemplateThumbs(editor, open)
    Box {
        ToolbarIcon(NotesTakingIcons.sliders, stringResource(R.string.toolbar_styles)) { open = true }
        if (open) StylesPopup(editor, onImportTemplate) { open = false }
    }
}

/** Opens the page-margins popup (extra paper on any edge, for the document or the current page). */
@Composable
private fun MarginsButton(editor: Editor) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolbarIcon(NotesTakingIcons.margins, stringResource(R.string.toolbar_margins)) { open = true }
        if (open) MarginsPopup(editor) { open = false }
    }
}

/** Opens the view menu (viewing mode, scroll direction, free movement, PDF filters, rotation, scrollbar). */
@Composable
private fun ViewButton(editor: Editor) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolbarIcon(NotesTakingIcons.view, stringResource(R.string.toolbar_view)) { open = true }
        if (open) ViewMenuPopup(editor) { open = false }
    }
}

private const val SELECT_FADE_MS = 150

/**
 * The armed-tool circle of one bar, drawn once behind the row so it can glide from the old tool to
 * the new one. Tool buttons report their centres here and the row paints the circle.
 */
internal class ToolGlide {
    val centers = mutableStateMapOf<Any, Offset>()
    var row: LayoutCoordinates? = null
}

internal val LocalToolGlide = staticCompositionLocalOf<ToolGlide?> { null }

/** One hop of the glide along the bar: where it set out from and is headed, and how far it may stretch. */
internal class GlideTrip {
    var from = 0f
    var to = 0f
    /** Where the circle sits across the bar. */
    var across = 0f
    var stretch = 0f
    /** Stretch left over from a hop cut short, let go of over the new one. */
    var carry = 0f

    /** A disabled animator must settle an interrupted hop without any leftover stretch. */
    fun settle(along: Float, across: Float) {
        from = along
        to = along
        this.across = across
        stretch = 0f
        carry = 0f
    }

    /** Where the circle's centre is at [t] of the way: eased in and out along a half cosine. */
    fun x(t: Float) = from + (to - from) * (1 - cos(PI * t).toFloat()) / 2

    /** How drawn out it is at [t]: in step with its speed, so it swells and settles smoothly. */
    fun drawnOut(t: Float) = stretch * sin(PI * t).toFloat() + carry * (1 + cos(PI * t).toFloat()) / 2
}

/**
 * Paints [glide]'s circle under the button keyed [armed]. On a change it eases across to the new
 * tool, drawn out in proportion to its speed: the stretch builds slowly, peaks midway and gathers
 * back into a circle as it lands.
 */
@Composable
internal fun Modifier.toolGlide(glide: ToolGlide, armed: Any?): Modifier {
    val target = glide.centers[armed]
    val density = LocalDensity.current
    val bar = LocalBar.current
    val r = with(density) { bar.circle.toPx() / 2 }
    val trip = remember { GlideTrip() }
    val progress = remember { Animatable(1f) }
    val shown = remember { Animatable(0f) }
    LaunchedEffect(target) {
        val animationsEnabled = ValueAnimator.areAnimatorsEnabled()
        if (target == null) {
            if (animationsEnabled) shown.animateTo(0f, tween(SELECT_FADE_MS)) else shown.snapTo(0f)
            return@LaunchedEffect
        }
        val t = progress.value
        val along = if (bar.vertical) target.y else target.x
        if (!animationsEnabled) {
            trip.settle(along, if (bar.vertical) target.x else target.y)
            progress.snapTo(1f)
            shown.snapTo(1f)
            return@LaunchedEffect
        }
        trip.carry = if (shown.value == 0f) 0f else trip.drawnOut(t)
        trip.from = if (shown.value == 0f) along else trip.x(t)
        trip.to = along
        trip.across = if (bar.vertical) target.x else target.y
        val hopDp = abs(trip.to - trip.from) / density.density
        // Longer hops stretch further, levelling off towards the cap rather than hitting it.
        trip.stretch = with(density) { GLIDE_MAX_STRETCH.toPx() } * (1 - exp(-hopDp / GLIDE_REACH_DP))
        launch { shown.animateTo(1f, tween(SELECT_FADE_MS)) }
        progress.snapTo(0f)
        progress.animateTo(1f, tween((GLIDE_BASE_MS + hopDp * GLIDE_MS_PER_DP).toInt().coerceAtMost(GLIDE_MAX_MS), easing = LinearEasing))
    }
    val fill = LocalPalette.current.selectionBackground.toComposeColor()
    return onPlaced { glide.row = it }.drawBehind {
        if (shown.value == 0f) return@drawBehind
        val t = progress.value
        val x = trip.x(t)
        val s = trip.drawnOut(t)
        // The leading side takes most of the stretch, so the tail seems to trail behind.
        val ahead = if (trip.to >= trip.from) GLIDE_LEAD else 1 - GLIDE_LEAD
        val start = x - r - s * (1 - ahead)
        drawRoundRect(
            fill.copy(alpha = fill.alpha * shown.value),
            topLeft = if (bar.vertical) Offset(trip.across - r, start) else Offset(start, trip.across - r),
            size = if (bar.vertical) Size(2 * r, 2 * r + s) else Size(2 * r + s, 2 * r),
            cornerRadius = CornerRadius(r),
        )
    }
}

private val GLIDE_MAX_STRETCH = 48.dp
private const val GLIDE_REACH_DP = 120f
private const val GLIDE_LEAD = 0.65f
private const val GLIDE_MS_PER_DP = 0.6f
private const val GLIDE_BASE_MS = 80f
private const val GLIDE_MAX_MS = 300

/** Keyboard focus must be visible even when a toolbar control suppresses ripple feedback. */
@Composable
internal fun Modifier.toolbarFocusOutline(shape: Shape): Modifier {
    var focused by remember { mutableStateOf(false) }
    val accent = LocalPalette.current.accent.toComposeColor()
    return this
        .onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(2.dp, accent, shape) else Modifier)
}

/** Named toggle actions work in both states; re-tap settings hints only work when armed. */
internal fun toolbarActionLabel(active: Boolean, hint: String?, explicitLabel: String?): String? =
    explicitLabel ?: hint.takeIf { active }

/** Keep the live eraser mode and brush size audible in both editor toolbars. */
internal fun eraserModeLabelRes(mode: EraseMode): Int = when (mode) {
    EraseMode.STROKE -> R.string.eraser_stroke
    EraseMode.AREA -> R.string.eraser_area
    EraseMode.MARKER -> R.string.eraser_marker
    EraseMode.TAPE -> R.string.eraser_tape
    EraseMode.SHAPE -> R.string.eraser_shape
    EraseMode.CONNECTOR -> R.string.eraser_connector
}

internal fun eraserAccessibilityText(name: String, mode: String, sizeLabel: String, size: Double): String =
    "$name: $mode, $sizeLabel: $size"

@Composable
internal fun eraserToolbarDescription(host: ToolPopupHost): String {
    val config = host.toolConfig(Tool.ERASER)
    return eraserAccessibilityText(
        stringResource(R.string.tool_eraser),
        stringResource(eraserModeLabelRes(config.eraseMode)),
        stringResource(R.string.caption_size),
        config.baseWidth,
    )
}

/** Tools and persistent toggles announce selection; one-shot actions do not. */
internal fun toolbarSelectionState(active: Boolean, glideKey: Any?, reportSelection: Boolean): Boolean? =
    if (glideKey != null || reportSelection) active else null

/**
 * A toolbar button, named by a tooltip when the pen hovers it. With a [glideKey] it is one of the
 * bar's tools and its selection is the bar's gliding circle; otherwise [active] fades in a circle
 * of its own.
 */
@Composable
internal fun ToolbarIcon(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean = false,
    enabled: Boolean = true,
    glideKey: Any? = null,
    reportSelection: Boolean = false,
    hint: String? = null,
    actionLabel: String? = null,
    shortcut: String? = null,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val bar = LocalBar.current
    val glide = if (glideKey != null) LocalToolGlide.current else null
    val selectionState = toolbarSelectionState(active, glideKey, reportSelection)
    val tint by animateColorAsState(
        when {
            !enabled -> palette.disabled.toComposeColor()
            active -> palette.selectionForeground.toComposeColor()
            else -> palette.textDim.toComposeColor()
        },
        // A gliding circle takes a moment to arrive, so the icon turns with it rather than ahead of it.
        tween(if (glide != null) 2 * SELECT_FADE_MS else SELECT_FADE_MS), label = "toolTint",
    )
    val fill by animateFloatAsState(if (active && glide == null) 1f else 0f, tween(SELECT_FADE_MS), label = "toolFill")
    if (glide != null) DisposableEffect(glide, glideKey) { onDispose { glide.centers.remove(glideKey) } }
    val circle = palette.selectionBackground.toComposeColor()
    // No ripple: the circle is the feedback, and a white flash over it reads as a glitch.
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) 0.85f else 1f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium), label = "toolPress")
    Tooltip(contentDescription, hint = hint, shortcut = shortcut) {
        Box(
            Modifier
                .padding(if (bar.vertical) PaddingValues(vertical = 4.dp) else PaddingValues(horizontal = 4.dp))
                .size(bar.button)
                .toolbarFocusOutline(CircleShape)
                .then(if (selectionState != null) Modifier.semantics { selected = selectionState } else Modifier)
                .clickable(interaction, indication = null, enabled = enabled, onClickLabel = toolbarActionLabel(active, hint, actionLabel), role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(bar.circle)
                    .then(
                        if (glide == null || glideKey == null) Modifier
                        else Modifier.onGloballyPositioned { c ->
                            glide.row?.let { glide.centers[glideKey] = it.localPositionOf(c, Offset(c.size.width / 2f, c.size.height / 2f)) }
                        },
                    )
                    .drawBehind { if (fill > 0f) drawCircle(circle.copy(alpha = circle.alpha * fill)) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(bar.icon).graphicsLayer { scaleX = press; scaleY = press })
            }
        }
    }
}

/** Closes this pane of a split, leaving the other one to fill the window. Shown on both toolbars. */
@Composable
internal fun ClosePaneButton(onClose: () -> Unit) {
    Rule()
    ToolbarIcon(NotesTakingIcons.close, stringResource(R.string.close_pane), onClick = onClose)
}

/** A toolbar ink swatch; given a [drag] host and its [ink], it can also be pulled off the bar onto the page to fill. */
@Composable
internal fun Swatch(
    color: androidx.compose.ui.graphics.Color,
    active: Boolean,
    drag: ColorDropHost? = null,
    ink: Rgba? = null,
    onClick: () -> Unit,
) {
    val bar = LocalBar.current
    val colourLabel = stringResource(R.string.colour)
    val accessibleLabel = if (ink != null) "$colourLabel ${Rgba.toHex(ink)}" else colourLabel
    Tooltip(accessibleLabel, hint = if (active) stringResource(R.string.material_custom_colour) else null) {
        Box(
            modifier = Modifier
                .padding(if (bar.vertical) PaddingValues(vertical = 4.dp) else PaddingValues(horizontal = 4.dp))
                .size(bar.button)
                .toolbarFocusOutline(CircleShape)
                .then(if (drag != null && ink != null) Modifier.colorDragSource(drag, ink, bar.vertical) else Modifier)
                .semantics { contentDescription = accessibleLabel; selected = active }
                .clickable(onClickLabel = if (active) stringResource(R.string.material_custom_colour) else null, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(bar.swatch)
                    // Use a themed contrast ring so black or white ink remains selected on matching chrome.
                    .then(if (active) Modifier.border(2.dp, LocalPalette.current.text.toComposeColor(), CircleShape) else Modifier)
                    .padding(4.dp)
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

/** Match icon button touch bounds for the three clickable labels in the paged toolbar. */
@Composable
private fun Modifier.toolbarTextAction(actionLabel: String, onClick: () -> Unit): Modifier {
    val bar = LocalBar.current
    return this
        .padding(if (bar.vertical) PaddingValues(vertical = 4.dp) else PaddingValues(horizontal = 4.dp))
        .sizeIn(minWidth = bar.button, minHeight = bar.button)
        .toolbarFocusOutline(MaterialTheme.shapes.extraSmall)
        .clip(MaterialTheme.shapes.extraSmall)
        .clickable(onClickLabel = actionLabel, role = Role.Button, onClick = onClick)
        .wrapContentSize(Alignment.Center)
}

@Composable
internal fun Label(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = LocalPalette.current.textDim.toComposeColor(),
        fontSize = LocalBar.current.label,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(horizontal = 4.dp),
    )
}

@Composable
internal fun Separator() {
    Box(Modifier.padding(if (LocalBar.current.vertical) PaddingValues(vertical = 4.dp) else PaddingValues(horizontal = 4.dp))) { Rule() }
}

/** A hairline across the bar. */
@Composable
private fun Rule() {
    val bar = LocalBar.current
    Box(
        Modifier
            .then(if (bar.vertical) Modifier.height(1.dp).width(bar.rule) else Modifier.width(1.dp).height(bar.rule))
            .background(LocalPalette.current.border.toComposeColor()),
    )
}

/** "3 / 12" along the bar; down a side rail, where that is too wide, the two numbers stack. */
@Composable
private fun PageCounter(current: Int, count: Int, modifier: Modifier) {
    if (!LocalBar.current.vertical) {
        Label("$current / $count", modifier)
        return
    }
    Column(modifier.padding(vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Label("$current")
        Rule()
        Label("$count")
    }
}

@Composable
private fun NoteInsertMenu(editor: Editor, onInsertImage: () -> Unit, onTakePhoto: () -> Unit, onAddStickers: () -> Unit, onInsertAudio: () -> Unit, onRecordAudio: () -> Unit) {
    var stickersOpen by remember { mutableStateOf(false) }
    InsertButton(
        owner = editor,
        imageRows = listOf(
            InsertRow(NotesTakingIcons.image, stringResource(R.string.insert_image_ellipsis)) { onInsertImage() },
            InsertRow(NotesTakingIcons.camera, stringResource(R.string.take_photo)) { onTakePhoto() },
            InsertRow(NotesTakingIcons.paste, stringResource(R.string.paste_image)) { editor.pasteImage() },
            InsertRow(NotesTakingIcons.sticker, stringResource(R.string.stickers), more = true) { stickersOpen = true },
        ),
        onAudioFromFile = onInsertAudio,
        onRecord = onRecordAudio,
    ) {
        if (stickersOpen) StickersMenu(editor, onAddStickers) { stickersOpen = false }
    }
}

/** Leave 16dp menu clearance and 10dp grid padding on each side of the window. */
internal fun stickerGridColumns(windowWidthDp: Int): Int =
    ((windowWidthDp - 32 - 20 + 6) / (72 + 6)).coerceIn(1, 3)

/**
 * The sticker library popup: a grid of saved images that insert with one tap, so a
 * recurring image never needs the gallery round trip. Stickers live on disk (see
 * [Editor.stickers]); each tile decodes its own small preview off the main thread.
 */

@Composable
private fun StickersMenu(editor: Editor, onAddStickers: () -> Unit, onDismiss: () -> Unit) {
    val palette = LocalPalette.current
    DropdownMenu(expanded = true, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.add_stickers)) },
            leadingIcon = { Icon(NotesTakingIcons.plus, contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = { onDismiss(); onAddStickers() },
        )
        if (editor.stickers.isEmpty()) {
            Text(
                stringResource(R.string.no_stickers),
                color = palette.textDim.toComposeColor(),
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        } else {
            // Both dimensions must be fixed: the menu measures its content by intrinsics, which a
            // lazy grid cannot answer (it crashes) — a fixed size short-circuits the query.
            val columns = stickerGridColumns(LocalConfiguration.current.screenWidthDp)
            val rows = ((editor.stickers.size + columns - 1) / columns).coerceAtMost(3)
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .width(72.dp * columns + 6.dp * (columns - 1))
                    .height(72.dp * rows + 6.dp * (rows - 1)),
            ) {
                itemsIndexed(editor.stickers, key = { _, file -> file.name }) { index, file ->
                    StickerTile(
                        file = file,
                        label = "${stringResource(R.string.sticker)} ${index + 1}",
                        onInsert = { editor.insertSticker(file); onDismiss() },
                        onRemove = { editor.removeSticker(file) },
                    )
                }
            }
            Text(
                stringResource(R.string.stickers_hint),
                color = palette.textDim.toComposeColor(),
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StickerTile(file: java.io.File, label: String, onInsert: () -> Unit, onRemove: () -> Unit) {
    val palette = LocalPalette.current
    val thumbPx = with(LocalDensity.current) { 72.dp.roundToPx() }
    val thumb by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) {
            ImageDecoder.decodeSampledFile(file.path, thumbPx, thumbPx)?.asImageBitmap()
        }
    }
    Box(
        modifier = Modifier
            .size(72.dp)
            .toolbarFocusOutline(MaterialTheme.shapes.small)
            .clip(MaterialTheme.shapes.small)
            .border(1.dp, palette.border.toComposeColor(), MaterialTheme.shapes.small)
            .semantics { contentDescription = label }
            .combinedClickable(
                onClickLabel = stringResource(R.string.insert),
                onLongClickLabel = stringResource(R.string.remove),
                onClick = onInsert,
                onLongClick = onRemove,
            ),
        contentAlignment = Alignment.Center,
    ) {
        thumb?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(3.dp),
            )
        }
    }
}

@Composable
private fun FitMenu(editor: Editor) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        ToolbarIcon(NotesTakingIcons.fit, stringResource(R.string.toolbar_fit), enabled = !editor.zoomLocked) { expanded = true }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.fit_page)) }, enabled = !editor.zoomLocked, onClick = { editor.fitPage(); expanded = false })
            DropdownMenuItem(text = { Text(stringResource(R.string.fit_width)) }, enabled = !editor.zoomLocked, onClick = { editor.fitWidth(); expanded = false })
            DropdownMenuItem(text = { Text(stringResource(R.string.fit_height)) }, enabled = !editor.zoomLocked, onClick = { editor.fitHeight(); expanded = false })
        }
    }
}

