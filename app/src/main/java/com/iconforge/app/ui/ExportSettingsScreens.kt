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
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.iconforge.app.app
import com.iconforge.app.Routes
import com.iconforge.app.core.IconLook
import com.iconforge.app.core.IconShape
import com.iconforge.app.core.LauncherHelp
import com.iconforge.app.export.InstallEvents
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExportScreen(nav: NavHostController, themeId: Long) {
    val ctx = LocalContext.current
    val vm: ExportViewModel = viewModel(key = "export-$themeId") { ExportViewModel(ctx.app, themeId) }
    val theme by vm.theme.collectAsState()
    val build by vm.build.collectAsState()
    val gone by vm.gone.collectAsState()
    val installs by InstallEvents.count.collectAsState()
    val steps by InstallEvents.steps.collectAsState()
    val t = theme ?: return
    val working = build.working
    val ready = remember(build) { build.file?.takeIf { it.exists() } }
    val installed by vm.installed.collectAsState()
    val themes by ctx.app.db.themes().observe().collectAsState(initial = emptyList())
    // Packs can be installed/removed outside the app: refresh on resume and after each step.
    androidx.lifecycle.compose.LifecycleResumeEffect(working, installs) { vm.refreshInstalled(); onPauseOrDispose { } }

    // Without a fresh build, Save / Share use the pack already installed on the phone.
    val isInstalled = remember(installed, installs, t.packSuffix) { vm.isInstalled(t) }
    val installedApk = remember(installed, installs, t.packSuffix) { if (vm.isInstalled(t)) vm.installedApk(t) else null }
    val saveApk = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { uri ->
        val apk = ready ?: installedApk
        if (uri != null && apk != null) vm.saveApk(apk, uri, fresh = ready != null)
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val shareApk: (java.io.File) -> Unit = { shareFile(ctx, it, "application/vnd.android.package-archive", "Share icon pack") }
    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) vm.exportZip(uri)
    }
    // Android asks once whether Icon Mixer may install apps; the tapped action goes on after that.
    var waiting by remember { mutableStateOf<(() -> Unit)?>(null) }
    val allow = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val next = waiting; waiting = null
        if (ctx.packageManager.canRequestPackageInstalls()) next?.invoke()
        else vm.fail("Allow Icon Mixer to install apps, then try again")
    }
    fun whenAllowed(action: () -> Unit) {
        if (ctx.packageManager.canRequestPackageInstalls()) action()
        else {
            waiting = action
            allow.launch(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")))
        }
    }
    val help = remember(t.name, steps) { LauncherHelp.of(LauncherHelp.current(ctx), t.name) }
    val scroll = rememberScrollState()
    androidx.compose.runtime.LaunchedEffect(steps) { if (steps == themeId) scroll.animateScrollTo(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(AppIcons.ArrowBack, "Back") } },
                title = { Text("Export ${t.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(scroll).navigationBarsPadding()
                .padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val mineInstalled = installed.firstOrNull { it.themeId == t.id }

            // ---- just installed: how to switch it on
            if (steps == themeId) Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(AppIcons.CheckCircle, null); Gap(w = 8.dp)
                        Text("Installed. Now switch it on", style = MaterialTheme.typography.titleMedium)
                    }
                    Gap(h = 6.dp)
                    HelpSteps(help)
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { InstallEvents.stepsDone() }) { Text("Close") }
                        if (help.canUse) TextButton(onClick = {
                            ctx.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }) { Text("Go to home screen") }
                    }
                }
            }

            Text(
                "${t.themedApps}/${t.totalApps} apps have icons · ${(t.coverage * 100).toInt()}%",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // ---- APK
            ElevatedCard(Modifier.fillMaxWidth(), colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(AppIcons.Android, null); Gap(w = 8.dp)
                        Text("Icon pack", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Text(
                            if (isInstalled) "Installed" + (mineInstalled?.versionName?.let { " · v$it" } ?: "") else "Not installed",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isInstalled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (gone > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (gone == 1) "1 icon will be left out: its icon pack was uninstalled" else "$gone icons will be left out: their icon pack was uninstalled",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { nav.navigate(Routes.fix(t.id)) }) { Text("Fix") }
                    }
                    Button(onClick = { whenAllowed { vm.buildAndInstall() } }, enabled = !working, modifier = Modifier.fillMaxWidth()) {
                        Text(if (isInstalled || ready != null) "Build again & install" else "Build & install")
                    }
                    if (working) Column {
                        Text(build.text, style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(progress = { build.progress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                        Text("You can leave this page, the work goes on.", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    }
                    // The finished pack, or else the installed one: always the same three buttons.
                    val apk = ready ?: installedApk
                    if (apk != null && !working) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (ready != null) FilledTonalButton(onClick = { whenAllowed { vm.install(ready) } }, modifier = Modifier.weight(1f)) { Text("Install", maxLines = 1) }
                            OutlinedButton(onClick = { saveApk.launch(vm.fileName(t) + ".apk") }, modifier = Modifier.weight(1f)) { Text("Save", maxLines = 1) }
                            OutlinedButton(onClick = {
                                scope.launch {
                                    val f = vm.shareableCopy(apk, t)
                                    if (f != null) shareApk(f) else vm.fail("Couldn't copy the APK")
                                }
                            }, modifier = Modifier.weight(1f)) { Text("Share", maxLines = 1) }
                        }
                        Text((if (ready != null) "Built pack" else "Installed pack") + " · ${apk.length() / 1024} KB",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    build.message?.takeIf { !working }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall,
                            color = if (build.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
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
                        Icon(if (open) AppIcons.ExpandLess else AppIcons.ExpandMore, if (open) "Hide" else "Show")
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
                    val look = IconLook.of(t)
                    OptionLabel(if (tile != null) "Icon shape · tiles" else "Icon shape · adaptive icons")
                    ShapeSelector(IconShape.of(t.iconShape)) { s -> vm.set { it.copy(iconShape = s.name) } }
                    if (t.iconShape != "DEFAULT" || tile != null) InnerSizeSlider(t.iconScale) { v -> vm.set { it.copy(iconScale = v) } }
                    if (t.iconShape != "DEFAULT" && tile == null) {
                        SwitchRow("Shape every icon", "Also icons that aren't adaptive", t.shapeAll) { on -> vm.set { it.copy(shapeAll = on) } }
                    }
                    // Flat tiles: every icon's symbol on a plain colour tile (e.g. a white icon pack on black).
                    SwitchRow("Flat tiles", "Every icon on a plain colour tile · great with white icon packs", tile != null) { on ->
                        vm.set { if (on) it.copy(tileColour = DEFAULT_TILE, tileGlyph = android.graphics.Color.WHITE) else it.copy(tileColour = null, tileGlyph = null) }
                    }
                    if (tile != null) TileOptions(tile) { plate, glyph -> vm.set { it.copy(tileColour = plate, tileGlyph = glyph) } }
                    val recolourLive = t.liveColours && android.os.Build.VERSION.SDK_INT >= 31 && tile == null
                    if ((t.iconShape != "DEFAULT" || tile != null) && !recolourLive) {
                        IconColourPreview(t.id, look, colour = null, recolour = false)
                    }
                    OptionLabel("Icon size")
                    SizePicker(t.id, look, t.iconSize) { px -> vm.set { it.copy(iconSize = px) } }
                    Gap(h = 4.dp)
                    SwitchRow(
                        "Live Material You colours",
                        when {
                            tile != null -> "Not used with flat tiles (tiles are pictures)"
                            t.iconShape != "DEFAULT" -> "Experimental · follow your wallpaper, in your shape"
                            else -> "Experimental · icons follow your wallpaper colours"
                        },
                        t.liveColours,
                        enabled = tile == null,
                    ) { on -> vm.set { it.copy(liveColours = on) } }
                    if (recolourLive) {
                        OptionLabel("Icon colours \u00b7 Material You icons")
                        ColourPicker(wallpaper = t.iconColour == null, seed = t.iconColour ?: 0, swatch = 34, oneRow = true,
                            onWallpaper = { vm.set { it.copy(iconColour = null) } }, onColour = { c -> vm.set { it.copy(iconColour = c) } })
                        Text(
                            if (t.iconColour == null) "Following your wallpaper · swipe for more colours"
                            else "Your colour · rebuild the pack to apply",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 4.dp),
                        )
                        IconColourPreview(t.id, look, t.iconColour, recolour = true)
                    }
                    SwitchRow("Include the whole base pack", "Themes apps you install later · bigger file", t.wholePack) { on ->
                        vm.set { it.copy(wholePack = on) }
                    }
                    Text("These options belong to this theme only.", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
                }
            }

            // ---- ZIP
            ElevatedCard(Modifier.fillMaxWidth(), colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.FolderZip, null); Gap(w = 12.dp)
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
                    Icon(AppIcons.Info, null); Gap(w = 8.dp)
                    Text("How to apply it", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Icon(if (howOpen) AppIcons.ExpandLess else AppIcons.ExpandMore, null)
                }
                if (howOpen) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                    HelpSteps(help)
                    Gap(h = 8.dp)
                    Text("After changing icons here, build and install again.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** Numbered steps to switch the pack on in the launcher of this phone. */
@Composable
private fun HelpSteps(help: LauncherHelp.Help) {
    Text("On ${help.launcher}:", style = MaterialTheme.typography.labelLarge)
    help.steps.forEachIndexed { i, step ->
        Row(Modifier.padding(top = 4.dp)) {
            Text("${i + 1}.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(20.dp))
            Text(step, style = MaterialTheme.typography.bodyMedium)
        }
    }
    help.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }
}

/**
 * Export size: S / M / L, each with how much one icon takes in the pack (one of the theme's
 * icons, drawn at that size). The size on the home screen is the launcher's choice, not this.
 */
@Composable
private fun SizePicker(themeId: Long, look: IconLook, selected: Int, onPick: (Int) -> Unit) {
    val a = LocalContext.current.app
    val sizes = listOf(128 to "S", 192 to "M", 256 to "L")
    val bytes by androidx.compose.runtime.produceState<List<Int>?>(null, themeId, look) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val maps = a.db.mappings().forTheme(themeId)
            val m = maps.firstOrNull { it.source == com.iconforge.app.data.Source.PACK } ?: maps.firstOrNull()
            val app = m?.let { mm -> a.db.apps().all().firstOrNull { it.componentKey == mm.componentKey } }
            val src = com.iconforge.app.core.IconSrc.of(m, app) ?: com.iconforge.app.core.IconSrc.App(a.packageName, "")
            sizes.map { (px, _) ->
                val b = a.icons.renderForExport(src, px, look) ?: return@withContext null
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
private fun IconColourPreview(themeId: Long, look: IconLook, colour: Int?, recolour: Boolean) {
    val a = LocalContext.current.app
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { 40.dp.roundToPx() }
    val rows by androidx.compose.runtime.produceState<List<List<androidx.compose.ui.graphics.ImageBitmap>>?>(null, themeId, look, colour, recolour) {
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
                    a.icons.renderForExport(s, px, look, night = night)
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

/** Tile colour of a newly switched-on flat-tile theme: black. */
private const val DEFAULT_TILE = 0xFF000000.toInt()

/** Colours offered for tiles: a real black first ("Black & white" of the app colours is a grey here). */
private val TILE_COLOURS = listOf("Black" to DEFAULT_TILE, "Grey" to MONO_SEED) + APP_COLOURS.filter { it.second != MONO_SEED }

/** Flat tiles: the tile colour (one sideways row) and what colour the symbols are painted. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TileOptions(tile: com.iconforge.app.core.FlatTile, onChange: (Int, Int?) -> Unit) {
    val ctx = LocalContext.current
    // "Wallpaper" takes the wallpaper's main colour now; the tile keeps it after that.
    val wallColour = remember { if (android.os.Build.VERSION.SDK_INT >= 31) ctx.getColor(android.R.color.system_accent1_600) else null }
    OptionLabel("Tile colour")
    ColourPicker(wallpaper = wallColour != null && tile.plate == wallColour, seed = tile.plate, swatch = 34, oneRow = true, colours = TILE_COLOURS,
        onWallpaper = { wallColour?.let { onChange(it, tile.glyph) } }, onColour = { onChange(it, tile.glyph) })
    OptionLabel("Symbol colour")
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
internal fun ColourPicker(wallpaper: Boolean, seed: Int, swatch: Int = 48, oneRow: Boolean = false, colours: List<Pair<String, Int>> = APP_COLOURS,
                          onWallpaper: () -> Unit, onColour: (Int) -> Unit) {
    if (oneRow) {
        // One line that scrolls sideways, opened at the chosen colour.
        val state = androidx.compose.foundation.rememberScrollState()
        val index = if (wallpaper) 0 else colours.indexOfFirst { it.second == seed }.coerceAtLeast(0) + 1
        val step = with(androidx.compose.ui.platform.LocalDensity.current) { (swatch + 8).dp.roundToPx() }
        androidx.compose.runtime.LaunchedEffect(Unit) { state.scrollTo(((index - 2).coerceAtLeast(0)) * step) }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(state).padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) { ColourPickerItems(wallpaper, seed, swatch, colours, onWallpaper, onColour) }
        return
    }
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { ColourPickerItems(wallpaper, seed, swatch, colours, onWallpaper, onColour) }
}

@Composable
private fun ColourPickerItems(wallpaper: Boolean, seed: Int, swatch: Int, colours: List<Pair<String, Int>>, onWallpaper: () -> Unit, onColour: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    run {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            Swatch(selected = wallpaper, fill = cs.surfaceContainerHighest, label = "Wallpaper colours", size = swatch, onClick = onWallpaper) {
                Icon(AppIcons.Wallpaper, null, tint = if (wallpaper) cs.onPrimary else cs.onSurfaceVariant)
            }
        }
        colours.forEach { (name, c) ->
            val on = !wallpaper && seed == c
            val mono = c == MONO_SEED && colours === APP_COLOURS
            Swatch(selected = on, fill = androidx.compose.ui.graphics.Color(c), label = name, size = swatch, onClick = { onColour(c) },
                brush = if (mono) androidx.compose.ui.graphics.Brush.linearGradient(
                    0.5f to androidx.compose.ui.graphics.Color.White, 0.5f to androidx.compose.ui.graphics.Color.Black,
                ) else null) {
                val light = androidx.compose.ui.graphics.Color(c).luminance() > 0.6f
                if (on) Icon(AppIcons.Check, null,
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

/** The icon shapes as small drawings in two rows of five, each labelled underneath. */
@Composable
private fun ShapeSelector(current: IconShape, onPick: (IconShape) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      IconShape.entries.chunked(5).forEach { line ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          line.forEach { shape ->
            val on = shape == current
            val tileShape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
            Column(
                Modifier.weight(1f).clip(tileShape)
                    .background(if (on) cs.primaryContainer else androidx.compose.ui.graphics.Color.Transparent)
                    .border(if (on) 2.dp else 1.dp, if (on) cs.primary else cs.outlineVariant, tileShape)
                    .clickable(onClickLabel = shape.label) { onPick(shape) }
                    .semantics { contentDescription = shape.label }
                    .padding(vertical = 8.dp, horizontal = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                    if (shape == IconShape.DEFAULT) {
                        Icon(AppIcons.Default, null, tint = if (on) cs.onPrimaryContainer else cs.onSurfaceVariant)
                    } else {
                        val fill = if (on) cs.primary else cs.onSurfaceVariant
                        androidx.compose.foundation.Canvas(Modifier.size(22.dp)) {
                            drawPath(shape.path(size.minDimension).asComposePath(), fill)
                        }
                    }
                }
                Gap(h = 4.dp)
                Text(
                    when (shape) { IconShape.DEFAULT -> "Default"; IconShape.ROUNDED -> "Rounded"; else -> shape.label },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (on) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
          }
        }
      }
    }
}
