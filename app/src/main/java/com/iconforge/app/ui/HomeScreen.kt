package com.iconforge.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.iconforge.app.Routes
import com.iconforge.app.core.Coverage
import com.iconforge.app.core.IconLook
import com.iconforge.app.core.IconSrc
import com.iconforge.app.data.IconPackEntity
import com.iconforge.app.data.ThemeEntity
import com.iconforge.app.data.isOwn
import com.iconforge.app.export.InstallEvents
import com.iconforge.app.switchTab
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: MainViewModel, nav: NavHostController) {
    val themes by vm.themes.collectAsState()
    val active by vm.activeTheme.collectAsState()
    val coverage by vm.activeCoverage.collectAsState()
    val apps by vm.apps.collectAsState()
    val packs by vm.packs.collectAsState()
    val busy by vm.busy.collectAsState()
    val scanned by vm.scanned.collectAsState()
    val update by vm.update.collectAsState()
    var showNew by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<ThemeEntity?>(null) }
    var deleting by remember { mutableStateOf<ThemeEntity?>(null) }
    var autoFillFor by remember { mutableStateOf<Long?>(null) }
    val activeMaps by vm.activeMappings.collectAsState()
    val reviewCount = activeMaps.values.count { it.isGuess }
    val ctx = LocalContext.current
    val askGone by vm.askGone.collectAsState()
    val offer by vm.packOffer.collectAsState()

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.import(uri)
    }
    val newApps = apps.filter { it.isNew }
    val previewIcons = remember(apps, activeMaps) {
        apps.mapNotNull { app -> activeMaps[app.componentKey]?.let { IconSrc.of(it, app) } }
            .distinctBy { it.key }.take(7)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Icon Mixer") },
                actions = {
                    IconButton(onClick = { importer.launch(arrayOf("application/zip", "application/vnd.android.package-archive", "application/octet-stream")) }) {
                        Icon(AppIcons.Folder, "Import theme")
                    }
                    IconButton(onClick = { vm.refresh() }) { Icon(AppIcons.Refresh, "Rescan") }
                },
            )
        },
        floatingActionButton = {
            if (packs.isNotEmpty()) ExtendedFloatingActionButton(
                onClick = { showNew = true },
                icon = { Icon(AppIcons.Add, "New theme") }, // the button hides its text from screen readers
                text = { Text("New theme") },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(bottom = 96.dp)) {
            // New app version: stays until it's installed.
            val upd = update
            if (upd is MainViewModel.Update.Available || upd is MainViewModel.Update.Downloading) item {
                androidx.compose.material3.Card(
                    onClick = { vm.openUpdateSheet() },
                    colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Row(Modifier.padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(AppIcons.SystemUpdate, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        Gap(w = 12.dp)
                        Column(Modifier.weight(1f)) {
                            if (upd is MainViewModel.Update.Available) {
                                Text("Icon Mixer ${upd.release.version} is available", style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer)
                                Text("Tap to see what's new and update", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer)
                            } else if (upd is MainViewModel.Update.Downloading) {
                                Text("Downloading update… ${(upd.progress * 100).toInt()}%", style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer)
                                LinearProgressIndicator(progress = { upd.progress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                            }
                        }
                        if (upd is MainViewModel.Update.Available) {
                            Gap(w = 8.dp)
                            Button(onClick = { vm.openUpdateSheet() }) { Text("Update") }
                        }
                    }
                }
            }
            busy?.let { msg ->
                item {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(msg, style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                }
            }

            val t = active
            if (t == null) {
                item {
                    if (!scanned) Box(Modifier.fillMaxWidth().padding(48.dp)) {}
                    else if (packs.isEmpty()) EmptyState(
                        AppIcons.Palette, "No icon packs found",
                        "Install any icon pack from the Play Store (one that works with Nova or Lawnchair), then come back. Icon Mixer reads its icons and fills the gaps.",
                    ) { Button(onClick = { vm.refresh() }) { Text("Scan again") } }
                    else EmptyState(
                        AppIcons.AutoFix, "Create your first theme",
                        "Pick one of your ${packs.size} icon packs. Icon Mixer applies every icon it has for your ${apps.size} apps, then helps you fill in the rest.",
                    ) { Button(onClick = { showNew = true }) { Text("Choose an icon pack") } }
                }
            } else {
                item {
                    ActiveThemeCard(
                        t, coverage, packs, reviewCount, previewIcons, nav, vm,
                        onAutoFill = { autoFillFor = t.id },
                        onRename = { renaming = t },
                        onDuplicate = { vm.duplicate(t.id) },
                        onShare = { vm.shareTheme(t.id) { f -> shareFile(ctx, f, "application/zip", "Share theme") } },
                        onDelete = { deleting = t },
                    )
                }
                if (offer > 0) item {
                    val pack = packs.firstOrNull { it.packageName == t.basePack }?.label ?: "The icon pack"
                    QuietRow("$pack was updated: icons for $offer more ${if (offer == 1) "app" else "apps"}", "Add",
                        onAction = { vm.takeOffer(t) }, onClose = { vm.dismissOffer(t) })
                }
                if (newApps.isNotEmpty()) item {
                    // One quiet row: new apps' icons, Review, and a clear close button.
                    Card(
                        onClick = { nav.navigate(Routes.editor(t.id, "NEW")) },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            newApps.take(3).forEach { IconImage(IconSrc.original(it), 28.dp, Modifier.padding(end = 4.dp)) }
                            Gap(w = 6.dp)
                            Text(
                                if (newApps.size == 1) "${newApps[0].label} is new" else "${newApps.size} new apps",
                                style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { nav.navigate(Routes.editor(t.id, "NEW")) }) { Text("Review") }
                            IconButton(onClick = { vm.markAllSeen() }) {
                                Icon(AppIcons.Close, "Dismiss", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            if (themes.size > 1) {
                item { SectionTitle("Your themes") }
                items(themes, key = { it.id }) { th ->
                    ThemeRow(
                        theme = th, active = th.id == active?.id,
                        onClick = { vm.setActive(th.id) },
                        onEdit = { nav.navigate(Routes.editor(th.id)) },
                        onRename = { renaming = th },
                        onDuplicate = { vm.duplicate(th.id) },
                        onExport = { nav.navigate(Routes.export(th.id)) },
                        onDelete = { deleting = th },
                        onPreview = { nav.navigate(Routes.preview(th.id)) },
                        onShare = { vm.shareTheme(th.id) { f -> shareFile(ctx, f, "application/zip", "Share theme") } },
                    )
                }
            }
        }
    }

    if (showNew) NewThemeDialog(packs, onDismiss = { showNew = false }) { name, pack ->
        showNew = false
        vm.createTheme(name, pack) { id -> nav.navigate(Routes.editor(id, "MISSING")) }
    }
    autoFillFor?.let { id ->
        val packLabel = themes.firstOrNull { it.id == id }?.basePack?.let { b -> packs.firstOrNull { it.packageName == b }?.label }
        AutoFillDialog(packLabel, onDismiss = { autoFillFor = null }) { g, gen, others ->
            autoFillFor = null
            vm.smartFill(id, g, gen, others) { toReview -> if (toReview > 0) nav.navigate(Routes.editor(id, "REVIEW")) }
        }
    }
    askGone?.let { (id, n) ->
        AlertDialog(
            onDismissRequest = { vm.askGone.value = null },
            title = { Text("Update without $n ${if (n == 1) "icon" else "icons"}?") },
            text = { Text("Their icon pack was uninstalled, so they can't be drawn again. Your home screen still has them; after this update those apps show their normal icons.") },
            confirmButton = { TextButton(onClick = { vm.askGone.value = null; nav.navigate(Routes.fix(id)) }) { Text("Choose new icons") } },
            dismissButton = { TextButton(onClick = { vm.askGone.value = null; vm.updatePackNow(id, evenIfGone = true) }) { Text("Update anyway") } },
        )
    }
    renaming?.let { th ->
        TextDialog("Rename theme", th.name, onDismiss = { renaming = null }) { vm.rename(th.id, it); renaming = null }
    }
    deleting?.let { th ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete \"${th.name}\"?") },
            text = { Text("Its icon assignments are removed from Icon Mixer (you can undo right after). An icon pack you already installed from it stays on the phone.") },
            confirmButton = { TextButton(onClick = { vm.delete(th.id); deleting = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

/** One line with one action and a close button. */
@Composable
private fun QuietRow(text: String, action: String, onAction: () -> Unit, onClose: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Card(
        colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerHigh),
        border = androidx.compose.foundation.BorderStroke(1.dp, cs.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onAction) { Text(action) }
            IconButton(onClick = onClose) { Icon(AppIcons.Close, "Dismiss", tint = cs.onSurfaceVariant) }
        }
    }
}

@Composable
private fun ThemeMenuButton(
    onEdit: () -> Unit, onRename: () -> Unit, onDuplicate: () -> Unit,
    onPreview: () -> Unit, onExport: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) { Icon(AppIcons.MoreVert, "Theme options") }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Edit icons") }, leadingIcon = { Icon(AppIcons.Edit, null) }, onClick = { menu = false; onEdit() })
            DropdownMenuItem(text = { Text("Preview") }, leadingIcon = { Icon(AppIcons.Visibility, null) }, onClick = { menu = false; onPreview() })
            DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(AppIcons.Rename, null) }, onClick = { menu = false; onRename() })
            DropdownMenuItem(text = { Text("Duplicate") }, leadingIcon = { Icon(AppIcons.Copy, null) }, onClick = { menu = false; onDuplicate() })
            DropdownMenuItem(text = { Text("Export") }, leadingIcon = { Icon(AppIcons.Download, null) }, onClick = { menu = false; onExport() })
            DropdownMenuItem(text = { Text("Share") }, leadingIcon = { Icon(AppIcons.Share, null) }, onClick = { menu = false; onShare() })
            androidx.compose.material3.HorizontalDivider()
            val red = MaterialTheme.colorScheme.error
            DropdownMenuItem(text = { Text("Delete", color = red) }, leadingIcon = { Icon(AppIcons.Delete, null, tint = red) }, onClick = { menu = false; onDelete() })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveThemeCard(
    t: ThemeEntity, coverage: Coverage, packs: List<IconPackEntity>, reviewCount: Int, previewIcons: List<IconSrc>,
    nav: NavHostController, vm: MainViewModel, onAutoFill: () -> Unit,
    onRename: () -> Unit, onDuplicate: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit,
) {
    val base = packs.firstOrNull { it.packageName == t.basePack }
    val cs = MaterialTheme.colorScheme
    val installs by InstallEvents.count.collectAsState()
    val builds by vm.builds.collectAsState()
    val build = builds[t.id]
    val gone by vm.activeGone.collectAsState()
    // Own packs are in [packs] too, so installing or removing one asks the phone again.
    val installed = remember(t.id, t.packSuffix, installs, packs) { vm.isPackInstalled(t) }
    val needsExport = remember(t, installs, packs) { vm.isWaiting(t) } && build?.working != true
    // Compact hero card: 2-line summary, inline status pills, and 1-tap primary actions.
    Card(
        onClick = { nav.navigate(Routes.editor(t.id)) },
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerHigh),
        border = androidx.compose.foundation.BorderStroke(1.dp, cs.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        buildAnnotatedString {
                            base?.let { append("${it.label} · ") }
                            append("${coverage.themed}/${coverage.total} apps · ")
                            withStyle(SpanStyle(color = if (coverage.missing > 0) cs.error else cs.primary, fontWeight = FontWeight.Medium)) {
                                append(if (coverage.missing > 0) "${coverage.missing} missing" else "all themed")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Gap(w = 8.dp)
                CoverageRing(coverage, size = 50.dp)
                ThemeMenuButton(
                    onEdit = { nav.navigate(Routes.editor(t.id)) },
                    onRename = onRename,
                    onDuplicate = onDuplicate,
                    onPreview = { nav.navigate(Routes.preview(t.id)) },
                    onExport = { nav.navigate(Routes.export(t.id)) },
                    onShare = onShare,
                    onDelete = onDelete,
                )
            }
            if (previewIcons.isNotEmpty()) {
                CompositionLocalProvider(LocalIconLook provides IconLook.of(t)) {
                    val plate = packPlate(t.basePack, IconLook.of(t))
                    val strip = Modifier.fillMaxWidth().padding(top = 8.dp, end = 6.dp)
                    Row(if (plate == null) strip else strip.clip(RoundedCornerShape(12.dp)).background(plate).padding(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        previewIcons.forEach { IconImage(it, 28.dp) }
                    }
                }
            }
            if (needsExport || reviewCount > 0) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, end = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (needsExport) {
                        StatusPill(
                            icon = AppIcons.Sync,
                            text = if (installed) "Update pack" else "Re-export needed",
                            bg = cs.tertiaryContainer,
                            fg = cs.onTertiaryContainer,
                            onClick = { if (installed) vm.updatePackNow(t.id) else nav.navigate(Routes.export(t.id)) },
                        )
                    }
                    if (reviewCount > 0) {
                        StatusPill(
                            icon = AppIcons.AutoFix,
                            text = "$reviewCount to review",
                            bg = cs.secondaryContainer,
                            fg = cs.onSecondaryContainer,
                            onClick = { nav.navigate(Routes.editor(t.id, "REVIEW")) },
                        )
                    }
                }
            }
            if (gone > 0) Text(
                "$gone ${if (gone == 1) "icon is" else "icons are"} missing because the icon pack was uninstalled",
                style = MaterialTheme.typography.bodySmall, color = cs.error, modifier = Modifier.padding(top = 8.dp, end = 6.dp),
            )
            if (build?.working == true) Column(Modifier.fillMaxWidth().padding(top = 8.dp, end = 6.dp)) {
                Text(build.text, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                LinearProgressIndicator(progress = { build.progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            } else if (build?.failed == true) Text(
                build.message ?: "The pack couldn't be built", style = MaterialTheme.typography.bodySmall, color = cs.error,
                modifier = Modifier.padding(top = 8.dp, end = 6.dp),
            )
            Gap(h = 10.dp)
            val compact = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
            val h = Modifier.height(34.dp)
            Row(Modifier.padding(end = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (coverage.missing > 0) {
                    Button(onClick = onAutoFill, modifier = h.weight(1.2f), contentPadding = compact) {
                        Icon(AppIcons.AutoFix, null, Modifier.size(16.dp)); Gap(w = 4.dp); Text("Auto-fill", maxLines = 1)
                    }
                    FilledTonalButton(onClick = { nav.navigate(Routes.fix(t.id)) }, modifier = h.weight(1f), contentPadding = compact) {
                        Text("Fix ${coverage.missing}", maxLines = 1)
                    }
                } else {
                    FilledTonalButton(onClick = { nav.navigate(Routes.preview(t.id)) }, modifier = h.weight(1f), contentPadding = compact) {
                        Text("Preview", maxLines = 1)
                    }
                    FilledTonalButton(onClick = { nav.navigate(Routes.editor(t.id)) }, modifier = h.weight(1f), contentPadding = compact) {
                        Text("Edit", maxLines = 1)
                    }
                }
                FilledTonalButton(onClick = { nav.navigate(Routes.export(t.id)) }, modifier = h.weight(1f), contentPadding = compact) { Text("Export", maxLines = 1) }
            }
            if (packs.isEmpty()) TextButton(onClick = { nav.switchTab(Routes.PACKS) }) { Text("No icon packs installed") }
        }
    }
}

@Composable
private fun StatusPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector, text: String,
    bg: androidx.compose.ui.graphics.Color, fg: androidx.compose.ui.graphics.Color, onClick: () -> Unit,
) {
    Surface(onClick = onClick, shape = CircleShape, color = bg) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(14.dp))
            Gap(w = 5.dp)
            Text(text, style = MaterialTheme.typography.labelMedium, color = fg, maxLines = 1)
        }
    }
}

@Composable
private fun ThemeRow(
    theme: ThemeEntity, active: Boolean, onClick: () -> Unit, onEdit: () -> Unit, onRename: () -> Unit,
    onDuplicate: () -> Unit, onExport: () -> Unit, onDelete: () -> Unit, onPreview: () -> Unit, onShare: () -> Unit,
) {
    // Short date ("26 Nov"); the year only when it isn't this year.
    val date = remember(theme.updatedAt) {
        val now = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val then = java.util.Calendar.getInstance().apply { timeInMillis = theme.updatedAt }.get(java.util.Calendar.YEAR)
        java.text.SimpleDateFormat(if (now == then) "d MMM" else "d MMM yyyy", java.util.Locale.getDefault()).format(Date(theme.updatedAt))
    }
    val cs = MaterialTheme.colorScheme
    val rowShape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp)
            .clip(rowShape)
            .background(if (active) cs.secondaryContainer else cs.surfaceContainerLow)
            .border(if (active) 1.5.dp else 1.dp, if (active) cs.primary else cs.outlineVariant, rowShape)
            .clickable(onClick = onClick)
            .padding(start = 4.dp, end = 0.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = active, onClick = onClick)
        Column(Modifier.weight(1f)) {
            Text(theme.name, style = MaterialTheme.typography.titleSmall,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${(theme.coverage * 100).toInt()}% · ${theme.themedApps}/${theme.totalApps} apps · $date",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (theme.exportCount > 0) {
                    Gap(w = 6.dp)
                    Icon(AppIcons.CheckCircle, "Exported", tint = cs.primary, modifier = Modifier.size(14.dp))
                }
            }
        }
        ThemeMenuButton(onEdit, onRename, onDuplicate, onPreview, onExport, onShare, onDelete)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewThemeDialog(packs: List<IconPackEntity>, preselect: String? = null, onDismiss: () -> Unit, onCreate: (String, String?) -> Unit) {
    var pack by remember { mutableStateOf(preselect ?: packs.filterNot { it.isOwn }.maxByOrNull { it.mappedComponents }?.packageName ?: packs.firstOrNull()?.packageName) }
    var name by remember { mutableStateOf("") }
    val cs = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp),
        ) {
            Text("New theme", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("Pick an icon pack to match your apps", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            Gap(h = 14.dp)
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                label = { Text("Theme name") },
                placeholder = { Text(packs.firstOrNull { it.packageName == pack }?.label ?: "My theme") },
                leadingIcon = { Icon(AppIcons.Palette, null) },
                trailingIcon = {
                    if (name.isNotEmpty()) IconButton(onClick = { name = "" }) { Icon(AppIcons.Close, "Clear") }
                },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                modifier = Modifier.fillMaxWidth(),
            )
            Gap(h = 14.dp)
            Text("Start from icon pack", style = MaterialTheme.typography.labelLarge, color = cs.primary)
            Gap(h = 8.dp)
            Column(
                Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                packs.forEach { p ->
                    val on = pack == p.packageName
                    Surface(
                        onClick = { pack = p.packageName },
                        shape = RoundedCornerShape(16.dp),
                        color = if (on) cs.secondaryContainer else cs.surfaceContainerLow,
                        border = androidx.compose.foundation.BorderStroke(if (on) 1.5.dp else 1.dp, if (on) cs.primary else cs.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconImage(IconSrc.App(p.packageName, ""), 40.dp)
                            Gap(w = 12.dp)
                            Column(Modifier.weight(1f)) {
                                Text(p.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${p.totalIcons} icons" + if (p.isOwn) " · made with Icon Mixer" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            RadioButton(selected = on, onClick = { pack = p.packageName })
                        }
                    }
                }
                val emptyOn = pack == null
                Surface(
                    onClick = { pack = null },
                    shape = RoundedCornerShape(16.dp),
                    color = if (emptyOn) cs.secondaryContainer else cs.surfaceContainerLow,
                    border = androidx.compose.foundation.BorderStroke(if (emptyOn) 1.5.dp else 1.dp, if (emptyOn) cs.primary else cs.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(cs.surfaceContainerHighest),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(AppIcons.Grid, null, tint = cs.onSurfaceVariant)
                        }
                        Gap(w = 12.dp)
                        Column(Modifier.weight(1f)) {
                            Text("Empty theme", style = MaterialTheme.typography.titleSmall)
                            Text("Assign every icon by hand", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                        RadioButton(selected = emptyOn, onClick = { pack = null })
                    }
                }
            }
            Gap(h = 16.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Cancel") }
                Button(
                    onClick = { onCreate(name.ifBlank { packs.firstOrNull { it.packageName == pack }?.label ?: "My theme" }, pack) },
                    modifier = Modifier.weight(1.6f),
                ) { Text("Create theme") }
            }
        }
    }
}

@Composable
fun TextDialog(title: String, initial: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = { onOk(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Choose what Auto-fill may use. Guesses and generated icons are marked "to review". */
@Composable
fun AutoFillDialog(packLabel: String?, onDismiss: () -> Unit, onRun: (guesses: Boolean, generate: Boolean, otherPacks: Boolean) -> Unit) {
    val pack = packLabel ?: "your theme's pack"
    var guesses by remember { mutableStateOf(true) }
    var generate by remember { mutableStateOf(true) }
    var others by remember { mutableStateOf(false) }
    @Composable
    fun option(checked: Boolean, onChange: (Boolean) -> Unit, title: String, body: String) {
        Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
            androidx.compose.material3.Checkbox(checked, onChange)
            Column(Modifier.padding(top = 10.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Auto-fill missing icons") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Uses only $pack, so the theme keeps one look.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Gap(h = 4.dp)
                option(guesses, { guesses = it }, "Best guesses by name", "Icons in $pack with the app's own name. You review these.")
                option(generate, { generate = it }, "Generate the rest", "The app's own icon redrawn in $pack's style. You review these.")
                option(others, { others = it }, "Also use my other icon packs", "Takes icons from your other packs too. Fills more apps, but mixes styles.")
            }
        },
        confirmButton = { TextButton(onClick = { onRun(guesses, generate, others) }) { Text("Fill") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Opens the share sheet for a file in the app's cache. */
fun shareFile(ctx: android.content.Context, f: java.io.File, mime: String, title: String) {
    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType(mime)
        .putExtra(android.content.Intent.EXTRA_STREAM, uri).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(android.content.Intent.createChooser(send, title))
}
