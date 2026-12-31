package com.iconforge.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.CompositionLocalProvider
import com.iconforge.app.core.IconShape
import com.iconforge.app.core.IconLook
import com.iconforge.app.data.isOwn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.iconforge.app.Routes
import com.iconforge.app.app
import com.iconforge.app.core.IconSrc
import com.iconforge.app.data.IconPackEntity
import com.iconforge.app.data.Source

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun EditorScreen(main: MainViewModel, nav: NavHostController, themeId: Long, initialFilter: String) {
    val ctx = LocalContext.current
    val vm: EditorViewModel = viewModel(key = "editor-$themeId") { EditorViewModel(ctx.app, themeId) }
    // Apply the requested filter once, not again when returning from the picker.
    var filterApplied by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(initialFilter) {
        if (!filterApplied) {
            vm.filter.value = runCatching { EditorViewModel.Filter.valueOf(initialFilter) }.getOrDefault(EditorViewModel.Filter.ALL)
            filterApplied = true
        }
    }
    val theme by vm.theme.collectAsState()
    val rows by vm.rows.collectAsState()
    val counts by vm.counts.collectAsState()
    val filter by vm.filter.collectAsState()
    val query by vm.query.collectAsState()
    val sel by vm.selection.collectAsState()
    val undos by main.undoLabels.collectAsState()
    val undo = undos[themeId]
    val hidden by vm.hiddenSelected.collectAsState()
    val guesses by vm.guessSelected.collectAsState()
    val packs by main.packs.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var packChooser by remember { mutableStateOf<PackAction?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    val selecting = sel.isNotEmpty()
    val listView by main.a.settings.editorList.collectAsState()
    val shape = IconShape.of(theme?.iconShape)
    var shapeDialog by remember { mutableStateOf(false) }
    var autoFill by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    androidx.activity.compose.BackHandler(enabled = selecting) { vm.clearSelection() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (selecting) IconButton(onClick = vm::clearSelection) { Icon(AppIcons.Close, "Clear selection") }
                    else IconButton(onClick = { nav.popBackStack() }) { Icon(AppIcons.ArrowBack, "Back") }
                },
                title = {
                    if (selecting) Column {
                        Text("${sel.size} selected", style = MaterialTheme.typography.titleLarge)
                        if (hidden > 0) Text(if (hidden == 1) "1 of them is not shown" else "$hidden of them are not shown",
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else Column {
                        Text(theme?.name ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleLarge)
                        theme?.let {
                            Text("${it.themedApps}/${it.totalApps} · ${(it.coverage * 100).toInt()}%", maxLines = 1,
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                actions = {
                    if (selecting) {
                        IconButton(onClick = vm::selectAllVisible) { Icon(AppIcons.SelectAll, "Select all") }
                    } else {
                        IconButton(onClick = { main.a.settings.setEditorList(!listView) }) {
                            Icon(if (listView) AppIcons.Grid else AppIcons.List,
                                if (listView) "Grid view" else "List view")
                        }
                        IconButton(onClick = { main.undo(themeId) }, enabled = undo != null) { Icon(AppIcons.Undo, "Undo ${undo ?: ""}") }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(AppIcons.MoreVert, "More") }
                            DropdownMenu(menu, { menu = false }) {
                                // Grouped: go somewhere · auto-fill · whole-theme packs and look · selection · reset.
                                @Composable
                                fun entry(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, red: Boolean = false, onClick: () -> Unit) {
                                    val tint = if (red) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                    DropdownMenuItem(
                                        text = { Text(text, color = if (red) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified) },
                                        leadingIcon = { Icon(icon, null, tint = tint) },
                                        onClick = { menu = false; onClick() },
                                    )
                                }
                                entry("Export…", AppIcons.Download) { nav.navigate(Routes.export(themeId)) }
                                entry("Preview on home screen", AppIcons.Visibility) { nav.navigate(Routes.preview(themeId)) }
                                androidx.compose.material3.HorizontalDivider()
                                entry("Auto-fill missing…", AppIcons.AutoFix) { autoFill = true }
                                if ((counts[EditorViewModel.Filter.REVIEW] ?: 0) > 0) entry("Keep all auto-filled", AppIcons.DoneAll) { main.acceptAll(themeId) }
                                entry("Remove auto-filled icons", AppIcons.RemoveDone) { main.removeAutoFilled(themeId) }
                                androidx.compose.material3.HorizontalDivider()
                                entry("Fill missing from a pack…", AppIcons.AddPhoto) { packChooser = PackAction.FILL }
                                entry("Apply a pack to all…", AppIcons.Layers) { packChooser = PackAction.APPLY }
                                entry("Change base pack…", AppIcons.Swap) { packChooser = PackAction.BASE }
                                entry("Icon shape: ${shape.label}…", AppIcons.Category) { shapeDialog = true }
                                androidx.compose.material3.HorizontalDivider()
                                entry("Select all shown", AppIcons.SelectAll) { vm.selectAllVisible() }
                                entry("Reset entire theme", AppIcons.Reset, red = true) { confirmReset = true }
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (selecting) {
                var selMenu by remember { mutableStateOf(false) }
                BottomAppBar {
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceEvenly) {
                        PickerAction(AppIcons.ImageSearch, "Pick icon") { nav.navigate(Routes.picker(themeId, sel)) }
                        PickerAction(AppIcons.Layers, "From pack") { packChooser = PackAction.SELECTED }
                        if (guesses) PickerAction(AppIcons.Check, "Keep") { vm.accept() }
                        else PickerAction(AppIcons.Original, "Original") { vm.keepOriginal() }
                        PickerAction(AppIcons.AutoFix, "Generate") {
                            scope.launch {
                                val p = stylePackFor(main, themeId)
                                if (p != null) vm.generate(p) else packChooser = PackAction.STYLE
                            }
                        }
                        Box {
                        PickerAction(AppIcons.MoreHoriz, "More") { selMenu = true }
                        DropdownMenu(selMenu, { selMenu = false }) {
                            if (guesses) DropdownMenuItem(text = { Text("Use the original icons") }, onClick = { selMenu = false; vm.keepOriginal() })
                            DropdownMenuItem(text = { Text("Reset to base pack") }, onClick = { selMenu = false; vm.reset() })
                            DropdownMenuItem(text = { Text("Remove icons") }, onClick = { selMenu = false; vm.clearIcons() })
                        }
                        }
                    }
                }
            }
        },
    ) { pad ->
      CompositionLocalProvider(LocalIconLook provides IconLook.of(theme)) {
        Column(Modifier.fillMaxSize().padding(pad)) {
            SearchField(query, { vm.query.value = it }, "Search apps", Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EditorViewModel.Filter.entries.forEach { f ->
                    val n = counts[f] ?: 0
                    if (f == EditorViewModel.Filter.NEW && n == 0 && filter != f) return@forEach
                    FilterChip(filter == f, { vm.filter.value = f }, { Text("${f.label} · $n") })
                }
            }
            if (filter == EditorViewModel.Filter.MISSING && rows.isNotEmpty() && !selecting) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Hold an icon to select several", maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = { nav.navigate(Routes.fix(themeId)) }) { Text("Fix one by one") }
                }
            }
            if (filter == EditorViewModel.Filter.REVIEW && rows.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Tap an icon to change it", maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = { main.removeAutoFilled(themeId) }) { Text("Remove all") }
                    TextButton(onClick = { main.acceptAll(themeId) }) { Text("Keep all") }
                }
            }
            if (rows.isEmpty()) {
                if (filter == EditorViewModel.Filter.MISSING && query.isBlank()) {
                    EmptyState(AppIcons.CheckCircle, "Every app has an icon",
                        "This theme covers all your apps. Export it to use it in your launcher.") {
                        TextButton(onClick = { nav.navigate(Routes.export(themeId)) }) { Text("Export") }
                    }
                } else Text("Nothing here", Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val bottomPad = 24.dp + if (selecting) 0.dp else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val open: (String) -> Unit = { key -> if (selecting) vm.toggle(key) else nav.navigate(Routes.picker(themeId, listOf(key))) }
            if (listView) {
                LazyColumn(contentPadding = PaddingValues(bottom = bottomPad)) {
                    items(rows, key = { it.app.componentKey }) { r -> EditorListRow(r, r.app.componentKey in sel, { open(r.app.componentKey) }, { vm.toggle(r.app.componentKey) }) }
                }
            } else LazyVerticalGrid(
                columns = GridCells.Adaptive(84.dp),
                contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = bottomPad),
            ) {
                items(rows, key = { it.app.componentKey }) { r -> EditorGridCell(r, r.app.componentKey in sel, { open(r.app.componentKey) }, { vm.toggle(r.app.componentKey) }) }
            }
        }
      }
    }

    if (autoFill) AutoFillDialog(packs.firstOrNull { it.packageName == theme?.basePack }?.label, onDismiss = { autoFill = false }) { g, gen, others ->
        autoFill = false
        main.smartFill(themeId, g, gen, others) { n -> if (n > 0) vm.filter.value = EditorViewModel.Filter.REVIEW }
    }

    if (shapeDialog) ShapeDialog(shape, rows.firstOrNull()?.app?.let { IconSrc.original(it) }, onDismiss = { shapeDialog = false }) {
        shapeDialog = false; main.setIconShape(themeId, it)
    }

    packChooser?.let { action ->
        PackChooserDialog(action, packs, onDismiss = { packChooser = null }) { pack ->
            packChooser = null
            when (action) {
                PackAction.FILL -> main.fillMissing(themeId, pack.packageName)
                PackAction.APPLY -> main.applyPack(themeId, pack.packageName)
                PackAction.BASE -> main.setBasePack(themeId, pack.packageName)
                PackAction.STYLE -> vm.generate(pack.packageName)
                PackAction.SELECTED -> vm.fromPack(pack.packageName) { n ->
                    main.say(if (n == 0) "${pack.label} has no icons for those apps" else "$n ${if (n == 1) "icon" else "icons"} from ${pack.label}")
                }
            }
        }
    }
    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text("Reset entire theme?") },
        text = { Text("All manual choices are dropped and icons are re-matched from the base pack. You can undo this.") },
        confirmButton = { TextButton(onClick = { confirmReset = false; main.resetTheme(themeId) }) { Text("Reset", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
    )
}

enum class PackAction(val title: String) {
    FILL("Fill missing icons from"), APPLY("Apply icons from"), BASE("Base pack"), SELECTED("Icons for selected apps from"),
    STYLE("Copy the style of")
}

@Composable
internal fun PackChooserDialog(action: PackAction, all: List<IconPackEntity>, onDismiss: () -> Unit, onPick: (IconPackEntity) -> Unit) {
    // A pack made here copies other packs, so it has no style of its own to offer.
    val packs = if (action == PackAction.STYLE || action == PackAction.BASE) all.filterNot { it.isOwn } else all
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(action.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (packs.isEmpty()) Text("No icon packs installed.")
                packs.forEach { p ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .clickable { onPick(p) }.padding(vertical = 10.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconImage(IconSrc.App(p.packageName, ""), 36.dp)
                        Gap(w = 12.dp)
                        Column {
                            Text(p.label)
                            Text("${p.totalIcons} icons" + if (p.isOwn) " · made with Icon Mixer" else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The theme's own pack: "Generate" never borrows another pack's style. */
suspend fun stylePackFor(main: MainViewModel, themeId: Long): String? = main.a.repo.themePack(themeId)

private fun statusOf(r: AppRow) = when {
    r.mapping == null -> "missing"
    r.mapping.source == Source.GENERATED -> if (r.mapping.isGuess) "generated ?" else "generated"
    r.mapping.isGuess -> "guess ?"
    r.mapping.source == Source.ORIGINAL -> "original"
    r.mapping.source == Source.CUSTOM -> "image"
    r.mapping.isManual -> "manual"
    else -> "auto"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EditorGridCell(r: AppRow, picked: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val cellBg = if (picked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
    val badgeStatus = statusOf(r).takeUnless { it == "auto" }
    Column(
        Modifier.padding(4.dp).clip(RoundedCornerShape(16.dp))
            .background(cellBg)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            if (r.mapping == null) MissingSlot(52.dp) else ThemedIcon(r, 52.dp)
            // Original icon as a small badge with a surface halo so it separates cleanly.
            Box(
                Modifier.align(Alignment.BottomEnd).offset(x = 2.dp, y = 2.dp)
                    .size(22.dp).clip(CircleShape).background(cellBg).padding(1.5.dp),
                contentAlignment = Alignment.Center,
            ) {
                IconImage(IconSrc.original(r.app), 19.dp, look = IconLook.PLAIN)
            }
            if (picked) SelectedTick(Modifier.align(Alignment.TopStart))
        }
        Gap(h = 6.dp)
        Text(r.app.label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center)
        if (badgeStatus != null) {
            Text(badgeStatus, style = MaterialTheme.typography.labelSmall,
                color = if (r.mapping == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EditorListRow(r: AppRow, picked: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(if (picked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            IconImage(IconSrc.original(r.app), 40.dp, look = IconLook.PLAIN)
            if (picked) SelectedTick(Modifier.align(Alignment.TopStart))
        }
        Icon(AppIcons.ArrowForward, null, Modifier.padding(horizontal = 8.dp).size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
        if (r.mapping == null) MissingSlot(40.dp) else ThemedIcon(r, 40.dp)
        Gap(w = 14.dp)
        Column(Modifier.weight(1f)) {
            Text(r.app.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(r.app.packageName, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(statusOf(r), style = MaterialTheme.typography.labelMedium,
            color = if (r.mapping == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The app's icon in the theme, on a plate when its pack is all white (or black) and would not be seen. */
@Composable
private fun ThemedIcon(r: AppRow, size: androidx.compose.ui.unit.Dp) {
    val m = r.mapping
    val plate = if (m?.source == Source.PACK && m.bgColor == null) packPlate(m.iconPack, LocalIconLook.current) else null
    OnPlate(plate, size) { IconImage(IconSrc.of(m, r.app), if (plate == null) size else size * 0.8f) }
}

@Composable
private fun SelectedTick(modifier: Modifier) = Icon(AppIcons.Check, null,
    modifier.size(20.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).padding(2.dp),
    tint = MaterialTheme.colorScheme.onPrimary)
