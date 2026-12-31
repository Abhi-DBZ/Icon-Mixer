package com.iconforge.app.ui

import android.app.WallpaperManager
import android.graphics.BitmapFactory
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.iconforge.app.Routes
import com.iconforge.app.app
import com.iconforge.app.core.IconLook
import com.iconforge.app.data.InstalledApp
import com.iconforge.app.data.isGone
import com.iconforge.app.core.IconSrc
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The theme as a home screen. Android doesn't let apps read the wallpaper image any more,
 * so the background is a gradient of the wallpaper's colours, or a photo you pick.
 */
@Composable
fun PreviewScreen(main: MainViewModel, nav: NavHostController, themeId: Long) {
    val ctx = LocalContext.current
    val a = ctx.app
    val apps by main.apps.collectAsState()
    val themes by main.themes.collectAsState()
    val theme = themes.firstOrNull { it.id == themeId }
    val maps by a.db.mappings().observe(themeId).collectAsState(initial = emptyList())
    val packs by main.packs.collectAsState()
    val byKey = remember(maps, packs) {
        val here = packs.map { it.packageName }.toSet()
        maps.filterNot { it.isGone(here) }.associateBy { it.componentKey }
    }
    var columns by rememberSaveable { mutableIntStateOf(4) }
    var highlight by rememberSaveable { mutableStateOf(false) }
    var bgVersion by remember { mutableIntStateOf(0) }
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    var dark by rememberSaveable { mutableStateOf(systemDark) }
    val scope = rememberCoroutineScope()
    val bgFile = remember { File(ctx.filesDir, "preview_background.jpg") }

    val photo by produceState<ImageBitmap?>(null, bgVersion) {
        value = withContext(Dispatchers.IO) {
            if (!bgFile.exists()) null else runCatching {
                val o = BitmapFactory.Options().apply { inSampleSize = 2 }
                BitmapFactory.decodeFile(bgFile.path, o)?.asImageBitmap()
            }.getOrNull()
        }
    }
    val wallColors = remember {
        if (Build.VERSION.SDK_INT >= 27) runCatching {
            WallpaperManager.getInstance(ctx).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.let { wc ->
                listOfNotNull(wc.primaryColor, wc.secondaryColor, wc.tertiaryColor).map { Color(it.toArgb()) }
            }
        }.getOrNull() else null
    }
    // Same wallpaper colours, lightened or darkened for the light/dark preview.
    val gradient = (wallColors?.takeIf { it.isNotEmpty() } ?: listOf(Color(0xFF8C9BF2), Color(0xFFFF9E80)))
        .let { if (it.size == 1) it + it else it }
        .map { c -> if (dark) androidx.compose.ui.graphics.lerp(c, Color.Black, 0.62f) else androidx.compose.ui.graphics.lerp(c, Color.White, 0.45f) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openInputStream(uri)?.use { i -> bgFile.outputStream().use { i.copyTo(it) } } }
            }
            bgVersion++
        }
    }

    val look = remember(theme) { IconLook.of(theme) }
    val sorted = remember(apps) { apps.sortedBy { it.label.lowercase() } }
    val chosen by a.settings.dockApps.collectAsState()
    val usual = remember(sorted) { usualDock(ctx, sorted) }
    val dock = remember(sorted, chosen, usual, columns) {
        val own = chosen.mapNotNull { k -> sorted.firstOrNull { it.componentKey == k } }
        own.ifEmpty { usual }.take(columns)
    }
    var dockDialog by remember { mutableStateOf(false) }
    val onPhoto = photo != null
    SystemBars(dark || onPhoto, after = LocalAppDark.current)
    val ink = if (dark || onPhoto) Color.White else Color(0xFF1B1B1F)
    val label = if (dark || onPhoto) TextStyle(color = Color.White, fontSize = 11.sp, shadow = Shadow(Color.Black.copy(alpha = 0.7f), Offset(0f, 1f), 4f))
        else TextStyle(color = ink, fontSize = 11.sp)

    CompositionLocalProvider(LocalIconLook provides look, LocalIconNight provides dark) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(gradient))) {
            photo?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { nav.popBackStack() }) { Icon(AppIcons.ArrowBack, "Back", tint = ink) }
                    Text(theme?.name ?: "", style = MaterialTheme.typography.titleMedium.merge(label.copy(fontSize = 18.sp)),
                        modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = { highlight = !highlight }) {
                        Icon(AppIcons.Warning, "Highlight missing", tint = if (highlight) Color(0xFFE53935) else ink)
                    }
                    IconButton(onClick = { dark = !dark }) {
                        Icon(if (dark) AppIcons.LightMode else AppIcons.DarkMode,
                            if (dark) "Show light mode" else "Show dark mode", tint = ink)
                    }
                    IconButton(onClick = { dockDialog = true }) { Icon(AppIcons.Dock, "Choose the dock apps", tint = ink) }
                    IconButton(onClick = { columns = if (columns == 4) 5 else 4 }) { Icon(AppIcons.Grid, "Columns", tint = ink) }
                    if (onPhoto) IconButton(onClick = { bgFile.delete(); bgVersion++ }) {
                        Icon(AppIcons.HideImage, "Use wallpaper colours", tint = ink)
                    } else IconButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                        Icon(AppIcons.Image, "Background photo", tint = ink)
                    }
                }
                if (highlight) {
                    Text(
                        "Red dots are missing icons · tap any icon to change it",
                        style = label,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    )
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    items(sorted, key = { it.componentKey }) { app ->
                        val m = byKey[app.componentKey]
                        Column(
                            Modifier.clip(RoundedCornerShape(14.dp))
                                .clickable { nav.navigate(Routes.picker(themeId, listOf(app.componentKey))) }
                                .padding(vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box {
                                // An app without an icon shows its normal icon, as on the real home screen.
                                IconImage(IconSrc.of(m, app) ?: IconSrc.original(app), if (columns == 4) 56.dp else 48.dp,
                                    look = if (m == null) IconLook.PLAIN else look)
                                if (highlight && m == null) Box(
                                    Modifier.align(Alignment.TopEnd).size(14.dp).clip(CircleShape).background(Color(0xFFE53935)),
                                )
                            }
                            Text(app.label, style = label, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp))
                        }
                    }
                }
                // Dock
                Row(
                    Modifier.fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(28.dp))
                        .background((if (dark || onPhoto) Color.White else Color.Black).copy(alpha = if (dark || onPhoto) 0.18f else 0.08f)).padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    dock.forEach { app ->
                        IconImage(
                            IconSrc.of(byKey[app.componentKey], app) ?: IconSrc.original(app), if (columns == 4) 52.dp else 48.dp,
                            look = if (app.componentKey in byKey) look else IconLook.PLAIN,
                            modifier = Modifier.clip(RoundedCornerShape(14.dp))
                                .clickable { nav.navigate(Routes.picker(themeId, listOf(app.componentKey))) },
                        )
                    }
                }
            }
        }
    }
    if (dockDialog) DockDialog(sorted, dock.map { it.componentKey }, columns, onDismiss = { dockDialog = false }) {
        a.settings.setDockApps(it); dockDialog = false
    }
}

/** Phone, messages, browser and camera: what most docks hold. */
private fun usualDock(ctx: android.content.Context, apps: List<InstalledApp>): List<InstalledApp> {
    val pm = ctx.packageManager
    fun pkgOf(i: android.content.Intent) = runCatching {
        pm.resolveActivity(i, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }.getOrNull()
    val pkgs = listOf(
        pkgOf(android.content.Intent(android.content.Intent.ACTION_DIAL)),
        runCatching { android.provider.Telephony.Sms.getDefaultSmsPackage(ctx) }.getOrNull(),
        pkgOf(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com"))),
        pkgOf(android.content.Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)),
    )
    val found = pkgs.mapNotNull { p -> apps.firstOrNull { it.packageName == p } }.distinct()
    return found.ifEmpty { apps.take(4) }
}

/** Tick the apps of the dock, in the order they should stand. */
@Composable
private fun DockDialog(apps: List<InstalledApp>, now: List<String>, max: Int, onDismiss: () -> Unit, onSave: (List<String>) -> Unit) {
    var picked by remember { mutableStateOf(now) }
    var query by remember { mutableStateOf("") }
    val shown = apps.filter { query.isBlank() || it.label.contains(query.trim(), ignoreCase = true) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Dock apps · ${picked.size} of $max") },
        text = {
            Column {
                SearchField(query, { query = it }, "Search apps")
                androidx.compose.foundation.lazy.LazyColumn(Modifier.padding(top = 8.dp).heightIn(max = 340.dp)) {
                    items(shown.size, key = { shown[it].componentKey }) { i ->
                        val app = shown[i]
                        val place = picked.indexOf(app.componentKey)
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = place >= 0 || picked.size < max) {
                                picked = if (place >= 0) picked - app.componentKey else picked + app.componentKey
                            }.padding(vertical = 6.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconImage(IconSrc.original(app), 32.dp, look = IconLook.PLAIN)
                            Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                            if (place >= 0) Text("${place + 1}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { onSave(picked) }) { Text("Save") } },
        dismissButton = {
            Row {
                androidx.compose.material3.TextButton(onClick = { onSave(emptyList()) }) { Text("Usual apps") }
                androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
