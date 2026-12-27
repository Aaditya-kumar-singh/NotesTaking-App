package com.notestaking.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.notestaking.app.R
import com.notestaking.app.core.tools.Tool
import com.notestaking.app.ui.icons.NotesTakingIcons

/**
 * A stable home for essential canvas actions outside ToolbarFrame's scrolling strip.
 * Keeps the existing user-customised toolbar untouched; the menu still reaches tools that
 * a user hid in Preferences. Actions always delegate to the real editor.
 */
@Composable
internal fun PagedCanvasQuickAccess(
    editor: Editor,
    onInsertImage: () -> Unit,
    onImportTemplate: () -> Unit,
    onClosePane: (() -> Unit)?,
    showPageActions: Boolean = true,
) {
    if (LocalBar.current.vertical) {
        Column {
            PagedQuickButtons(editor, onInsertImage, onImportTemplate, showPageActions)
            onClosePane?.let { ClosePaneButton(it) }
        }
    } else {
        Row {
            PagedQuickButtons(editor, onInsertImage, onImportTemplate, showPageActions)
            onClosePane?.let { ClosePaneButton(it) }
        }
    }
}

/** Paged canvas: direct eraser and + Page; the overflow always stays on-screen. */
@Composable
private fun PagedQuickButtons(editor: Editor, onInsertImage: () -> Unit, onImportTemplate: () -> Unit, showPageActions: Boolean) {
    var viewOpen by remember { mutableStateOf(false) }
    var stylesOpen by remember { mutableStateOf(false) }
    var pageJumpOpen by remember { mutableStateOf(false) }
    if (!pdfReadingToolbarActive(editor.hasPdf, editor.tool)) {
        PinnedEraser(editor, editor.tool == Tool.ERASER) { editor.selectTool(Tool.ERASER) }
        if (editor.hasPdf) PinnedFingerDrawing(editor)
        if (showPageActions) PinnedPageInsertion(editor)
    }
    CanvasAllTools(
        host = editor,
        selected = editor.tool,
        tools = Tool.entries.filter { it != Tool.IMAGE && (it != Tool.MARKUP || editor.hasPdf) },
        select = editor::selectTool,
        canUndo = editor.canUndo,
        canRedo = editor.canRedo,
        undo = editor::undo,
        redo = editor::redo,
        extras = { dismiss ->
            if (editor.hasPdf) {
                HorizontalDivider()
                Text(stringResource(R.string.pdf_reader_tools), style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                QuickActionRow(stringResource(R.string.pdf_read_mode), enabled = editor.tool != Tool.PAN, isSelected = editor.tool == Tool.PAN) {
                    dismiss(); editor.setPdfReadingMode(true)
                }
                QuickActionRow(stringResource(R.string.pdf_annotate_mode), enabled = editor.tool == Tool.PAN, isSelected = editor.tool != Tool.PAN) {
                    dismiss(); editor.setPdfReadingMode(false)
                }
                QuickActionRow(stringResource(if (editor.preferences.fingerDraws)
                    R.string.pdf_finger_inking_disable else R.string.pdf_finger_inking_enable), isSelected = editor.preferences.fingerDraws) {
                    dismiss(); editor.toggleFingerDrawing()
                }
                QuickActionRow(stringResource(R.string.tool_markup), isSelected = editor.tool == Tool.MARKUP) { dismiss(); editor.selectTool(Tool.MARKUP) }
                QuickActionRow(stringResource(R.string.pdf_search_text)) { dismiss(); editor.openSearch() }
                QuickActionRow(stringResource(R.string.title_go_to_page)) { dismiss(); pageJumpOpen = true }
                QuickActionRow(stringResource(R.string.fit_width), enabled = !editor.zoomLocked) { dismiss(); editor.fitWidth() }
                QuickActionRow(stringResource(R.string.fit_page), enabled = !editor.zoomLocked) { dismiss(); editor.fitPage() }
            }
            HorizontalDivider()
            QuickActionRow(stringResource(R.string.pages)) {
                dismiss()
                editor.sidePanelTab = SidePanelTab.PAGES
                if (!editor.sidebarVisible) editor.toggleSidebar()
            }
            QuickActionRow(stringResource(R.string.tool_image)) { dismiss(); onInsertImage() }
            QuickActionRow(stringResource(R.string.tool_wand), isSelected = editor.wandEnabled) { dismiss(); editor.toggleWand() }
            QuickActionRow(stringResource(R.string.tool_ruler), isSelected = editor.rulerVisible) { dismiss(); editor.toggleRuler() }
            QuickActionRow(stringResource(R.string.toolbar_styles)) { dismiss(); stylesOpen = true }
            QuickActionRow(stringResource(R.string.toolbar_view)) { dismiss(); viewOpen = true }
        },
    )
    if (pageJumpOpen) Box { PageJumpPopup(editor) { pageJumpOpen = false } }
    if (viewOpen) Box { ViewMenuPopup(editor) { viewOpen = false } }
    if (stylesOpen) Box { StylesPopup(editor, onImportTemplate = onImportTemplate) { stylesOpen = false } }
}

/** One tap swaps PDF navigation and the last annotation tool, without changing the document. */
@Composable
internal fun PdfModeButton(editor: Editor) {
    val reading = editor.tool == Tool.PAN
    val toggleLabel = stringResource(if (reading) R.string.pdf_annotate_mode else R.string.pdf_read_mode)
    ToolbarIcon(
        if (reading) NotesTakingIcons.pan else NotesTakingIcons.edit,
        stringResource(if (reading) R.string.pdf_reading_active else R.string.pdf_annotating_active),
        active = reading,
        reportSelection = true,
        hint = toggleLabel,
        actionLabel = toggleLabel,
    ) { editor.setPdfReadingMode(!reading) }
}

/** Infinite canvas shares the same quick tool access, but page actions are never shown. */
@Composable
internal fun InfiniteCanvasQuickAccess(
    editor: InfiniteEditor,
    onInsertImage: () -> Unit,
    onClosePane: (() -> Unit)?,
) {
    if (LocalBar.current.vertical) {
        Column {
            InfiniteQuickButtons(editor, onInsertImage)
            onClosePane?.let { ClosePaneButton(it) }
        }
    } else {
        Row {
            InfiniteQuickButtons(editor, onInsertImage)
            onClosePane?.let { ClosePaneButton(it) }
        }
    }
}

@Composable
private fun InfiniteQuickButtons(editor: InfiniteEditor, onInsertImage: () -> Unit) {
    var stylesOpen by remember { mutableStateOf(false) }
    var waypointsOpen by remember { mutableStateOf(false) }
    PinnedEraser(editor, editor.tool == Tool.ERASER) { editor.armTool(Tool.ERASER) }
    CanvasAllTools(
        host = editor,
        selected = editor.tool,
        tools = listOf(
            Tool.PEN, Tool.HIGHLIGHTER, Tool.ERASER, Tool.LASSO, Tool.SELECT, Tool.PAN,
            Tool.DASHED, Tool.CALLIGRAPHY, Tool.SPEED, Tool.TAPER, Tool.SHAPE, Tool.TAPE,
        ),
        select = editor::armTool,
        canUndo = editor.canUndo,
        canRedo = editor.canRedo,
        undo = editor::undo,
        redo = editor::redo,
        extras = { dismiss ->
            HorizontalDivider()
            QuickActionRow(stringResource(R.string.tool_image)) { dismiss(); onInsertImage() }
            QuickActionRow(stringResource(R.string.tool_wand), isSelected = editor.wandEnabled) { dismiss(); editor.toggleWand() }
            QuickActionRow(stringResource(R.string.toolbar_fit), enabled = !editor.zoomLocked) { dismiss(); editor.zoomToFit() }
            QuickActionRow(stringResource(R.string.toolbar_minimap), isSelected = editor.minimapVisible) { dismiss(); editor.toggleMinimap() }
            QuickActionRow(stringResource(R.string.toolbar_waypoints)) { dismiss(); waypointsOpen = true }
            QuickActionRow(stringResource(R.string.toolbar_styles)) { dismiss(); stylesOpen = true }
        },
    )
    if (stylesOpen) Box { CanvasStylesPopup(editor) { stylesOpen = false } }
    if (waypointsOpen) Box { CanvasWaypointsPopup(editor) { waypointsOpen = false } }
}

/** Preserve the usual menu size while fitting Android's narrower multi-window bounds. */
internal fun quickAccessMenuWidth(windowWidthDp: Int, preferredWidth: Dp): Dp =
    minOf(preferredWidth, (windowWidthDp.dp - 16.dp).coerceAtLeast(1.dp))

/** PDF-only shortcut: a disabled finger draws no ink, while two fingers always navigate. */
@Composable
private fun PinnedFingerDrawing(editor: Editor) {
    val revision = editor.prefsVersion
    val enabled = remember(revision) { editor.preferences.fingerDraws }
    val toggleLabel = stringResource(if (enabled) R.string.pdf_finger_inking_disable else R.string.pdf_finger_inking_enable)
    ToolbarIcon(
        NotesTakingIcons.edit,
        stringResource(if (enabled) R.string.pdf_finger_inking_enabled else R.string.pdf_finger_inking_disabled),
        active = enabled,
        reportSelection = true,
        hint = toggleLabel,
        actionLabel = toggleLabel,
    ) { editor.toggleFingerDrawing() }
}

@Composable
private fun PinnedEraser(
    host: ToolPopupHost,
    active: Boolean,
    selectEraser: () -> Unit,
) {
    var settingsOpen by remember { mutableStateOf(false) }
    val description = eraserToolbarDescription(host)
    Box {
        ToolbarIcon(
            NotesTakingIcons.eraser,
            description,
            active = active,
            reportSelection = true,
            hint = stringResource(R.string.canvas_eraser_tool_hint),
        ) {
            if (active) settingsOpen = true else selectEraser()
        }
        if (settingsOpen) EraserConfigPopup(host) { settingsOpen = false }
    }
}

@Composable
internal fun PinnedPageInsertion(editor: Editor) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolbarIcon(
            NotesTakingIcons.plus,
            stringResource(R.string.add_page),
            active = open,
        ) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.width(quickAccessMenuWidth(LocalConfiguration.current.screenWidthDp, 224.dp))) {
            Text(
                stringResource(R.string.add_page),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            HorizontalDivider()
            QuickActionRow(stringResource(R.string.canvas_page_after)) {
                open = false
                editor.addPage()
            }
            QuickActionRow(stringResource(R.string.canvas_page_before), enabled = !editor.currentPageIsCover) {
                open = false
                editor.addPageBeforeCurrent()
            }
            QuickActionRow(stringResource(R.string.canvas_page_end)) {
                open = false
                editor.addPageAtEndAndOpen()
            }
        }
    }
}

@Composable
private fun CanvasAllTools(
    host: ToolPopupHost,
    selected: Tool,
    tools: List<Tool>,
    select: (Tool) -> Unit,
    canUndo: Boolean,
    canRedo: Boolean,
    undo: () -> Unit,
    redo: () -> Unit,
    extras: @Composable ((() -> Unit) -> Unit),
) {
    var open by remember { mutableStateOf(false) }
    var eraserOpen by remember { mutableStateOf(false) }
    var penOpen by remember { mutableStateOf(false) }
    var guideOpen by remember { mutableStateOf(false) }
    val penForConfig = selected.takeIf { it.isStroke } ?: Tool.PEN
    Box {
        ToolbarIcon(
            NotesTakingIcons.more,
            stringResource(R.string.canvas_all_tools),
            active = open,
        ) { guideOpen = false; open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false; guideOpen = false }, modifier = Modifier.width(quickAccessMenuWidth(LocalConfiguration.current.screenWidthDp, 248.dp))) {
            Text(
                stringResource(R.string.canvas_all_tools),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            HorizontalDivider()
            // Guidance stays opt-in: opening an editor never places a tutorial over the page.
            QuickActionRow(stringResource(R.string.markup_note_hint)) { guideOpen = !guideOpen }
            if (guideOpen) {
                listOf(
                    R.string.tool_pen to R.string.markup_note_hint,
                    R.string.tool_eraser to R.string.canvas_eraser_tool_hint,
                    R.string.export_pdf to R.string.page_export_pdf_hint,
                ).forEach { (title, detail) ->
                    Text(
                        "${stringResource(title)}: ${stringResource(detail)}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                Text(
                    stringResource(R.string.pref_finger_draws),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                QuickActionRow(stringResource(R.string.done)) { guideOpen = false }
                HorizontalDivider()
            }
            tools.forEach { tool ->
                QuickActionRow(if (tool == Tool.ERASER) eraserToolbarDescription(host) else stringResource(tool.labelRes), isSelected = tool == selected) {
                    open = false
                    select(tool)
                }
            }
            HorizontalDivider()
            QuickActionRow(stringResource(R.string.canvas_eraser_settings)) {
                open = false
                select(Tool.ERASER)
                eraserOpen = true
            }
            QuickActionRow(stringResource(R.string.canvas_pen_settings)) {
                open = false
                select(penForConfig)
                penOpen = true
            }
            QuickActionRow(stringResource(R.string.undo), enabled = canUndo) { open = false; undo() }
            QuickActionRow(stringResource(R.string.redo), enabled = canRedo) { open = false; redo() }
            extras { open = false }
        }
        if (eraserOpen) EraserConfigPopup(host) { eraserOpen = false }
        if (penOpen) ToolConfigPopup(host, penForConfig) { penOpen = false }
    }
}

@Composable
private fun QuickActionRow(
    label: String,
    enabled: Boolean = true,
    isSelected: Boolean? = null,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label) },
        trailingIcon = if (isSelected == true) ({ Icon(NotesTakingIcons.check, contentDescription = null, modifier = Modifier.size(18.dp)) }) else null,
        modifier = if (isSelected == null) Modifier else Modifier.semantics { selected = isSelected == true },
        enabled = enabled,
        onClick = onClick,
    )
}
