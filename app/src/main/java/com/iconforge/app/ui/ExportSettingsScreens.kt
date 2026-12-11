package com.iconforge.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material.icons.outlined.Check
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.iconforge.app.app
import com.iconforge.app.core.IconShape
import com.iconforge.app.data.Settings
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExportScreen(nav: NavHostController, themeId: Long) {
    val ctx = LocalContext.current
    val vm: ExportViewModel = viewModel(key = "export-$themeId") { ExportViewModel(ctx.app, themeId) }
    val theme by vm.theme.collectAsState()
    val state by vm.state.collectAsState()
    val size by vm.settings.exportSize.collectAsState()
    val whole by vm.settings.includeWholePack.collectAsState()
    val t = theme ?: return
    val ready = (state as? ExportViewModel.State.ApkReady)?.file
    val installed by vm.installed.collectAsState()
    val themes by ctx.app.db.themes().observe().collectAsState(initial = emptyList())
    // Packs can be installed/removed outside the app: refresh on resume and after each step.
    androidx.lifecycle.compose.LifecycleResumeEffect(state) { vm.refreshInstalled(); onPauseOrDispose { } }

    // Without a fresh build, Save / Share use the pack already installed on the phone.
    val installedApk = remember(installed, ready, state) { if (vm.isInstalled(t)) vm.installedApk(t) else null }
    val saveApk = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { uri ->
        val apk = ready ?: installedApk
        if (uri != null && apk != null) vm.saveApk(apk, uri, mark = ready != null)
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val shareApk: (java.io.File) -> Unit = { f ->
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        val send = Intent(Intent.ACTION_SEND).setType("application/vnd.android.package-archive")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, "Share icon pack"))
    }
    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) vm.exportZip(uri)
    }
    val working = state is ExportViewModel.State.Working

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                title = { Text("Export ${t.name}") },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val isInstalled = vm.isInstalled(t)
            val mineInstalled = installed.firstOrNull { it.themeId == t.id }
            Text(
                "${t.themedApps}/${t.totalApps} apps have icons · ${(t.coverage * 100).toInt()}%",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // ---- APK
            val installOrRequest: (java.io.File) -> Unit = { apk ->
                if (!ctx.packageManager.canRequestPackageInstalls()) {
                    ctx.startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${ctx.packageName}")))
                } else vm.install(apk)
            }
            ElevatedCard(Modifier.fillMaxWidth(), colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Android, null); Gap(w = 8.dp)
                        Text("Icon pack", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Text(
                            if (isInstalled) "Installed" + (mineInstalled?.versionName?.let { " · v$it" } ?: "") else "Not installed",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isInstalled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        if (isInstalled) "Building and installing again updates it in place."
                        else "Install it, then pick “${t.name}” in your launcher's icon settings.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = { vm.buildApk(onReady = installOrRequest) },
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (ready != null) "Rebuild & install" else "Build & install")
                    }
                    if (ready != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { installOrRequest(ready) }, modifier = Modifier.weight(1f)) { Text("Install") }
                            OutlinedButton(onClick = { saveApk.launch(vm.fileName(t) + ".apk") }) { Text("Save") }
                            OutlinedButton(onClick = { shareApk(ready) }) { Text("Share") }
                        }
                        Text("${ready.length() / 1024} KB", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else if (installedApk != null) {
                        // Built earlier: save or share the installed pack as an APK file.
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Installed APK" + (mineInstalled?.versionName?.let { " · v$it" } ?: "") + " · ${installedApk.length() / 1024} KB",
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(onClick = { saveApk.launch(vm.fileName(t) + ".apk") }, enabled = !working) { Text("Save") }
                            OutlinedButton(onClick = {
                                scope.launch {
                                    val f = vm.shareableCopy(installedApk, t)
                                    if (f != null) shareApk(f) else vm.state.value = ExportViewModel.State.Failed("Couldn't copy the APK")
                                }
                            }, enabled = !working) { Text("Share") }
                        }
                    }
                    when (val s = state) {
                        is ExportViewModel.State.Working -> Column {
                            Text(s.text, style = MaterialTheme.typography.bodySmall)
                            LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                        }
                        is ExportViewModel.State.Done -> Text(s.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        is ExportViewModel.State.Failed -> Text(s.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        else -> {}
                    }
                }
            }

            // ---- installed packs (folded; opens by itself when a same-name copy needs attention)
            if (installed.isNotEmpty()) {
                val problems = installed.count { it.themeId != t.id && it.label == t.name }
                var open by remember(problems) { mutableStateOf(problems > 0) }
                ElevatedCard(Modifier.fillMaxWidth(), colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    Row(
                        Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Installed icon packs · ${installed.size}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        if (problems > 0) Text("$problems same name", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(end = 8.dp))
                        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (open) "Hide" else "Show")
                    }
                    if (open) Column(Modifier.padding(bottom = 8.dp)) {
                        installed.forEach { p ->
                            val mine = p.themeId == t.id
                            val sameName = !mine && p.label == t.name
                            val status = when {
                                mine -> "This theme's pack"
                                sameName && p.updatable -> "Same name — updated by this theme's next export"
                                sameName -> "Same name, old copy that can't be updated — remove it"
                                p.themeId != null -> "Theme \"${themes.firstOrNull { it.id == p.themeId }?.name ?: "?"}\""
                                !p.updatable -> "Old copy, can't be updated"
                                else -> "Not linked to a theme"
                            }
                            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(p.label + (p.versionName?.let { " · v$it" } ?: ""), style = MaterialTheme.typography.bodyMedium)
                                    Text(status, style = MaterialTheme.typography.labelSmall, color = when {
                                        mine -> MaterialTheme.colorScheme.primary
                                        sameName && !p.updatable -> MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    })
                                }
                                if (!mine) TextButton(onClick = { vm.uninstall(p.packageName) }) { Text("Remove") }
                            }
                        }
                    }
                }
            }

            // ---- options
            ElevatedCard(Modifier.fillMaxWidth(), colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Column(Modifier.padding(vertical = 12.dp)) {
                    Text("Options", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 16.dp))
                    val tile = com.iconforge.app.core.FlatTile.of(t)
                    OptionLabel(if (tile != null) "Icon shape · tiles" else "Icon shape · adaptive icons")
                    ShapeSelector(IconShape.of(t.iconShape)) { vm.setIconShape(it.name) }
                    if (t.iconShape != "DEFAULT" || tile != null) InnerSizeSlider(t.iconScale) { vm.setIconScale(it) }
                    if (t.iconShape != "DEFAULT" && tile == null) {
                        val all by vm.settings.shapeAllIcons.collectAsState()
                        SwitchRow("Shape every icon", "Also icons that aren't adaptive", all) { vm.settings.setShapeAllIcons(it) }
                    }
                    // Flat tiles: every icon's symbol on a plain colour tile (e.g. a white icon pack
                    // on one colour, Windows-Phone style).
                    SwitchRow("Flat tiles", "Every icon on a plain colour tile · great with white icon packs", tile != null) { on ->
                        if (on) vm.setTile(t.tileColour ?: DEFAULT_TILE, t.tileGlyph ?: android.graphics.Color.WHITE)
                        else vm.setTile(null, null)
                    }
                    if (tile != null) TileOptions(tile) { plate, glyph -> vm.setTile(plate, glyph) }
                    val live by vm.settings.liveColours.collectAsState()
                    val recolourLive = live && android.os.Build.VERSION.SDK_INT >= 31 && tile == null
                    if ((t.iconShape != "DEFAULT" || tile != null) && !recolourLive) {
                        IconColourPreview(t.id, IconShape.of(t.iconShape), t.iconScale, colour = null, recolour = false, tile = tile)
                    }
                    OptionLabel("Icon size")
                    SizePicker(t.id, IconShape.of(t.iconShape), size, tile) { vm.settings.setExportSize(it) }
                    Gap(h = 4.dp)
                    SwitchRow(
                        "Live Material You colours",
                        when {
                            tile != null -> "Not used with flat tiles (tiles are pictures)"
                            t.iconShape != "DEFAULT" -> "Experimental · follow your wallpaper, in your shape"
                            else -> "Experimental · icons follow your wallpaper colours"
                        },
                        live,
                        enabled = tile == null,
                    ) { vm.settings.setLiveColours(it) }
                    if (recolourLive) {
                        OptionLabel("Icon colours \u00b7 Material You icons")
                        ColourPicker(wallpaper = t.iconColour == null, seed = t.iconColour ?: 0, swatch = 34, oneRow = true,
                            onWallpaper = { vm.setIconColour(null) }, onColour = { vm.setIconColour(it) })
                        Text(
                            if (t.iconColour == null) "Following your wallpaper · swipe for more colours"
                            else "Your colour · rebuild the pack to apply",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 4.dp),
                        )
                        IconColourPreview(t.id, IconShape.of(t.iconShape), t.iconScale, t.iconColour, recolour = true)
                    }
                    SwitchRow("Include the whole base pack", "Themes apps you install later · bigger file", whole) {
                        vm.settings.setIncludeWholePack(it)
                    }
                }
            }

            // ---- ZIP
            ElevatedCard(Modifier.fillMaxWidth(), colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.FolderZip, null); Gap(w = 12.dp)
                    Column(Modifier.weight(1f)) {
                        Text("ZIP backup", style = MaterialTheme.typography.titleSmall)
                        Text("Icons + theme in one file, to import later", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { saveZip.launch(vm.fileName(t) + ".zip") }, enabled = !working) { Text("Save") }
                }
            }

            // ---- how to apply (folded)
            var howOpen by remember { mutableStateOf(false) }
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Row(Modifier.fillMaxWidth().clickable { howOpen = !howOpen }.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Info, null); Gap(w = 8.dp)
                    Text("How to apply it", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Icon(if (howOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                }
                if (howOpen) Text(
                    "• ColorOS / OxygenOS: long-press the home screen → Icons (or Wallpapers & style → Icons) → pick “${t.name}”.\n" +
                        "• Nova / Lawnchair / Smart / Niagara: launcher settings → Icons → Icon pack.\n" +
                        "• One UI: Good Lock → Theme Park → Icon.\n" +
                        "• No icon-pack option in your launcher? Use one of the launchers above.\n" +
                        "After changing icons here, build and install again.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                )
            }
        }
    }
}

/**
 * Export size: S / M / L, each with how much one icon takes in the pack (one of the theme's
 * icons, drawn at that size). The size on the home screen is the launcher's choice, not this.
 */
@Composable
private fun SizePicker(themeId: Long, shape: IconShape, selected: Int, tile: com.iconforge.app.core.FlatTile?, onPick: (Int) -> Unit) {
    val a = LocalContext.current.app
    val sizes = listOf(128 to "S", 192 to "M", 256 to "L")
    val bytes by androidx.compose.runtime.produceState<List<Int>?>(null, themeId, shape, tile) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val maps = a.db.mappings().forTheme(themeId)
            val m = maps.firstOrNull { it.source == com.iconforge.app.data.Source.PACK } ?: maps.firstOrNull()
            val app = m?.let { mm -> a.db.apps().all().firstOrNull { it.componentKey == mm.componentKey } }
            val src = com.iconforge.app.core.IconSrc.of(m, app) ?: com.iconforge.app.core.IconSrc.App(a.packageName, "")
            sizes.map { (px, _) ->
                val b = a.icons.renderForExport(src, px, shape, tile = tile) ?: return@withContext null
                java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.size()
            }
        }
    }
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        sizes.forEachIndexed { i, (px, letter) ->
            val on = selected == px
            val tile = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
            Column(
                Modifier.weight(1f).clip(tile)
                    .background(if (on) cs.primaryContainer else cs.surfaceContainerHighest)
                    .border(if (on) 2.dp else 1.dp, if (on) cs.primary else cs.outlineVariant, tile)
                    .clickable { onPick(px) }
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val fg = if (on) cs.onPrimaryContainer else cs.onSurface
                Text("$letter · $px", style = MaterialTheme.typography.titleSmall, color = fg,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 1)
                Text(bytes?.getOrNull(i)?.let { "≈ ${((it + 512) / 1024).coerceAtLeast(1)} KB" } ?: "…",
                    style = MaterialTheme.typography.labelSmall, maxLines = 1,
                    color = if (on) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant)
            }
        }
    }
}

/** A few of the theme's pack icons in light and dark mode, in the chosen shape and colour. */
@Composable
private fun IconColourPreview(themeId: Long, shape: IconShape, fgScale: Float, colour: Int?, recolour: Boolean = true,
                              tile: com.iconforge.app.core.FlatTile? = null) {
    val a = LocalContext.current.app
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { 40.dp.roundToPx() }
    val rows by androidx.compose.runtime.produceState<List<List<androidx.compose.ui.graphics.ImageBitmap>>?>(null, themeId, shape, fgScale, colour, recolour, tile) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val apps = a.db.apps().all().associateBy { it.componentKey }
            val srcs = a.db.mappings().forTheme(themeId)
                .filter { it.source == com.iconforge.app.data.Source.PACK && it.scale == 1f && it.bgColor == null }
                .sortedBy { apps[it.componentKey]?.label?.lowercase() ?: "~" }
                .mapNotNull { com.iconforge.app.core.IconSrc.of(it, apps[it.componentKey]) }
                .distinctBy { it.key }.take(6)
            val from = if (recolour) com.iconforge.app.export.IconPalette.current(a) else null
            val to = if (recolour) colour?.let { com.iconforge.app.export.IconPalette.forSeed(it) } else null
            listOf(false, true).map { night ->
                srcs.mapNotNull { s ->
                    a.icons.renderForExport(s, px, shape, night = night, fgScale = fgScale, tile = tile)
                        ?.let { b -> if (from != null && to != null) com.iconforge.app.export.IconPalette.recolour(b, from, to) else b }
                        ?.asImageBitmap()
                }
            }
        }
    }
    val r = rows ?: return
    if (r.all { it.isEmpty() }) return
    val labels = listOf("Light", "Dark")
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        r.forEachIndexed { i, icons ->
            val dark = i == 1
            Row(
                Modifier.fillMaxWidth().padding(vertical = 2.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
                    .background(if (dark) androidx.compose.ui.graphics.Color(0xFF1B1B1F) else androidx.compose.ui.graphics.Color(0xFFF4F3F8))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(labels[i], style = MaterialTheme.typography.labelSmall,
                    color = if (dark) androidx.compose.ui.graphics.Color(0xFFC8C6D0) else androidx.compose.ui.graphics.Color(0xFF47464F),
                    modifier = Modifier.width(34.dp))
                icons.forEach { androidx.compose.foundation.Image(it, null, Modifier.size(30.dp)) }
            }
        }
    }
}

/** Tile colour of a newly switched-on flat-tile theme (Windows-Phone cobalt). */
private const val DEFAULT_TILE = 0xFF1E88E5.toInt()

/** Flat tiles: the tile colour (one sideways row) and what colour the symbols are painted. */
@Composable
private fun TileOptions(tile: com.iconforge.app.core.FlatTile, onChange: (Int, Int?) -> Unit) {
    val ctx = LocalContext.current
    // "Wallpaper" takes the wallpaper's main colour now; the tile keeps it after that.
    val wallColour = remember { if (android.os.Build.VERSION.SDK_INT >= 31) ctx.getColor(android.R.color.system_accent1_600) else null }
    OptionLabel("Tile colour")
    ColourPicker(wallpaper = wallColour != null && tile.plate == wallColour, seed = tile.plate, swatch = 34, oneRow = true,
        onWallpaper = { wallColour?.let { onChange(it, tile.glyph) } }, onColour = { onChange(it, tile.glyph) })
    OptionLabel("Symbol colour")
    Row(
        Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf("White" to android.graphics.Color.WHITE, "Black" to android.graphics.Color.BLACK, "Own colours" to null).forEach { (label, c) ->
            FilterChip(selected = tile.glyph == c, onClick = { onChange(tile.plate, c) }, label = { Text(label) })
        }
    }
}

/** How big the icon sits inside the shape (60-120 %); saved when the finger lifts. */
@Composable
private fun InnerSizeSlider(saved: Float, onSave: (Float) -> Unit) {
    var v by remember(saved) { mutableStateOf(saved) }
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Icon size in shape", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text("${Math.round(v * 100)}%", style = MaterialTheme.typography.labelLarge, color = cs.primary)
        TextButton(onClick = { v = 1f; onSave(1f) }, enabled = v != 1f) { Text("Reset") }
    }
    androidx.compose.material3.Slider(
        value = v, onValueChange = { v = Math.round(it * 20) / 20f },
        onValueChangeFinished = { onSave(v) },
        valueRange = 0.6f..1.2f, steps = 11,
        modifier = Modifier.padding(horizontal = 16.dp).height(32.dp),
    )
}

@Composable
private fun OptionLabel(text: String) = Text(text, style = MaterialTheme.typography.labelLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))

/** One-line title + short hint + switch; the whole row toggles. */
@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Gap(w = 12.dp)
        Switch(checked, onChange, enabled = enabled)
    }
}

/** Wallpaper colours (Android 12+) or one of the app colours; the chosen one shows a tick. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColourPicker(wallpaper: Boolean, seed: Int, swatch: Int = 48, oneRow: Boolean = false,
                          onWallpaper: () -> Unit, onColour: (Int) -> Unit) {
    if (oneRow) {
        // One line that scrolls sideways, opened at the chosen colour.
        val state = androidx.compose.foundation.rememberScrollState()
        val index = if (wallpaper) 0 else APP_COLOURS.indexOfFirst { it.second == seed }.coerceAtLeast(0) + 1
        val step = with(androidx.compose.ui.platform.LocalDensity.current) { (swatch + 8).dp.roundToPx() }
        androidx.compose.runtime.LaunchedEffect(Unit) { state.scrollTo(((index - 2).coerceAtLeast(0)) * step) }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(state).padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) { ColourPickerItems(wallpaper, seed, swatch, onWallpaper, onColour) }
        return
    }
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { ColourPickerItems(wallpaper, seed, swatch, onWallpaper, onColour) }
}

@Composable
private fun ColourPickerItems(wallpaper: Boolean, seed: Int, swatch: Int, onWallpaper: () -> Unit, onColour: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    run {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            Swatch(selected = wallpaper, fill = cs.surfaceContainerHighest, label = "Wallpaper colours", size = swatch, onClick = onWallpaper) {
                Icon(Icons.Outlined.Wallpaper, null, tint = if (wallpaper) cs.onPrimary else cs.onSurfaceVariant)
            }
        }
        APP_COLOURS.forEach { (name, c) ->
            val on = !wallpaper && seed == c
            val mono = c == MONO_SEED
            Swatch(selected = on, fill = androidx.compose.ui.graphics.Color(c), label = name, size = swatch, onClick = { onColour(c) },
                brush = if (mono) androidx.compose.ui.graphics.Brush.linearGradient(
                    0.5f to androidx.compose.ui.graphics.Color.White, 0.5f to androidx.compose.ui.graphics.Color.Black,
                ) else null) {
                val light = androidx.compose.ui.graphics.Color(c).luminance() > 0.6f
                if (on) Icon(Icons.Outlined.Check, null,
                    tint = if (mono) androidx.compose.ui.graphics.Color.Red else if (light) androidx.compose.ui.graphics.Color.Black else androidx.compose.ui.graphics.Color.White)
            }
        }
    }
}

@Composable
private fun Swatch(
    selected: Boolean, fill: androidx.compose.ui.graphics.Color, label: String, size: Int = 48, onClick: () -> Unit,
    brush: androidx.compose.ui.graphics.Brush? = null,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    androidx.compose.foundation.layout.Box(
        Modifier.size(size.dp)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .then(if (brush != null) Modifier.background(brush) else Modifier.background(if (selected && fill == cs.surfaceContainerHighest) cs.primary else fill))
            .then(if (selected) Modifier.border(3.dp, cs.outline, androidx.compose.foundation.shape.CircleShape)
                  else Modifier.border(1.dp, cs.outlineVariant, androidx.compose.foundation.shape.CircleShape))
            .clickable(onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** The icon shapes as small drawings in one row, each labelled underneath. */
@Composable
private fun ShapeSelector(current: IconShape, onPick: (IconShape) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconShape.entries.forEach { shape ->
            val on = shape == current
            val tileShape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
            Column(
                Modifier.width(62.dp).clip(tileShape)
                    .background(if (on) cs.primaryContainer else androidx.compose.ui.graphics.Color.Transparent)
                    .border(if (on) 2.dp else 1.dp, if (on) cs.primary else cs.outlineVariant, tileShape)
                    .clickable(onClickLabel = shape.label) { onPick(shape) }
                    .semantics { contentDescription = shape.label }
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                    if (shape == IconShape.DEFAULT) {
                        Icon(Icons.Outlined.AutoAwesome, null, tint = if (on) cs.onPrimaryContainer else cs.onSurfaceVariant)
                    } else {
                        val fill = if (on) cs.primary else cs.onSurfaceVariant
                        androidx.compose.foundation.Canvas(Modifier.size(22.dp)) {
                            drawPath(shape.path(size.minDimension).asComposePath(), fill)
                        }
                    }
                }
                Gap(h = 4.dp)
                Text(
                    if (shape == IconShape.DEFAULT) "Default" else shape.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (on) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
