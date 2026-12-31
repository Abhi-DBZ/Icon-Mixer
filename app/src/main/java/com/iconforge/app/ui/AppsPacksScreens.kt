package com.iconforge.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.iconforge.app.Routes
import com.iconforge.app.app
import com.iconforge.app.core.Coverage
import com.iconforge.app.core.IconSrc
import com.iconforge.app.core.PackTone
import com.iconforge.app.data.ThemeEntity
import com.iconforge.app.data.isOwn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.iconforge.app.data.IconPackEntity

@Composable
fun SearchField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    // Slim pill (44dp) instead of a 56dp outlined field: leaves more room for the list.
    val focus = LocalFocusManager.current
    val cs = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().height(44.dp)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(cs.surfaceContainerHigh)
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AppIcons.Search, null, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
        Gap(w = 10.dp)
        androidx.compose.foundation.text.BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            // The keyboard's search key closes the keyboard so all results are visible.
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(cs.primary),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
            },
        )
        if (value.isNotEmpty()) IconButton(onClick = { onChange("") }, modifier = Modifier.size(36.dp)) {
            Icon(AppIcons.Close, "Clear", Modifier.size(18.dp))
        }
    }
}

// ------------------------------------------------------------------ packs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PacksScreen(vm: MainViewModel, nav: NavHostController) {
    val packs by vm.packs.collectAsState()
    val theme by vm.activeTheme.collectAsState()
    val busy by vm.busy.collectAsState()
    val ctx = LocalContext.current
    var newFrom by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<Pair<IconPackEntity, List<Pair<ThemeEntity, Int>>>?>(null) }
    val scope = rememberCoroutineScope()

    Scaffold(topBar = { TopAppBar(title = { Text("Icon packs") }) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(bottom = 24.dp)) {
            busy?.let { item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) } }
            if (packs.isEmpty()) item {
                EmptyState(AppIcons.Palette, "No icon packs installed",
                    "Icon Mixer works with any icon pack made for Nova, Lawnchair or similar launchers. Install one from the Play Store and it shows up here.") {
                    Button(onClick = {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=icon%20pack&c=apps"))) }
                    }) { Text("Find icon packs") }
                }
            }
            items(packs, key = { it.packageName }) { p ->
                if (p.isOwn && packs.firstOrNull { it.isOwn } == p) SectionTitle("Made with Icon Mixer")
                PackCard(
                    p, hasTheme = theme != null, isBase = theme?.basePack == p.packageName,
                    onNewTheme = { newFrom = p.packageName },
                    onFill = { theme?.let { vm.fillMissing(it.id, p.packageName) } },
                    onApply = { theme?.let { vm.applyPack(it.id, p.packageName) } },
                    onMakeBase = { theme?.let { vm.setBasePack(it.id, p.packageName) } },
                    onUninstall = { scope.launch { val used = vm.packUsage(p.packageName); if (used.isEmpty()) vm.uninstall(p.packageName) else removing = p to used } },
                )
            }
        }
    }
    removing?.let { (p, used) ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Uninstall ${p.label}?") },
            text = {
                Text("Icons from it are used in " + used.joinToString { (t, n) -> "\"${t.name}\" ($n)" } +
                    ".\n\nKeep copies saves them as pictures, so your themes stay as they are. Without copies those apps lose their icon.")
            },
            confirmButton = { TextButton(onClick = { removing = null; vm.keepAndUninstall(p.packageName) }) { Text("Keep copies") } },
            dismissButton = {
                TextButton(onClick = { removing = null; vm.uninstall(p.packageName) }) { Text("Uninstall only", color = MaterialTheme.colorScheme.error) }
            },
        )
    }
    newFrom?.let { pkg ->
        NewThemeDialog(packs, preselect = pkg, onDismiss = { newFrom = null }) { name, pack ->
            newFrom = null
            vm.createTheme(name, pack) { id -> nav.navigate(Routes.editor(id, "MISSING")) }
        }
    }
}

@Composable
private fun PackCard(
    p: IconPackEntity, hasTheme: Boolean, isBase: Boolean,
    onNewTheme: () -> Unit, onFill: () -> Unit, onApply: () -> Unit, onMakeBase: () -> Unit,
    onUninstall: () -> Unit,
) {
    val ctx = LocalContext.current
    val a = ctx.app
    // Coverage over this phone's apps + a preview of icons it has for them.
    val info by produceState<Pair<Coverage, List<IconSrc>>?>(null, p.packageName, p.versionCode) {
        val pack = a.packs.load(p.packageName)
        val apps = a.db.apps().all()
        if (pack == null) { value = Coverage(apps.size, 0) to emptyList(); return@produceState }
        val matched = apps.mapNotNull { app -> pack.match(app.packageName, app.activityName)?.let { IconSrc.Pack(p.packageName, it) } }
        value = Coverage(apps.size, matched.size) to matched.distinctBy { it.drawable }.take(8)
    }
    var menu by remember { mutableStateOf(false) }
    ElevatedCard(onClick = { menu = true }, colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconImage(IconSrc.App(p.packageName, ""), 36.dp)
                Gap(w = 10.dp)
                Column(Modifier.weight(1f)) {
                    Text(p.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull("${p.totalIcons} icons", info?.first?.let { "${it.themed}/${it.total} apps" },
                            if (isBase) "active theme" else null).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                info?.first?.let { c ->
                    Text("${c.percent}%", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(AppIcons.MoreVert, "Actions for ${p.label}") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("New theme from this pack") }, onClick = { menu = false; onNewTheme() })
                        if (hasTheme) {
                            DropdownMenuItem(text = { Text("Fill missing icons") }, onClick = { menu = false; onFill() })
                            DropdownMenuItem(text = { Text("Apply to the whole theme") }, onClick = { menu = false; onApply() })
                            if (!isBase) DropdownMenuItem(text = { Text("Make it the theme's pack") }, onClick = { menu = false; onMakeBase() })
                        }
                        androidx.compose.material3.HorizontalDivider()
                        // Android shows its own "Uninstall?" confirmation; the list refreshes on return.
                        DropdownMenuItem(
                            text = { Text("Uninstall", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(AppIcons.Delete, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { menu = false; onUninstall() },
                        )
                    }
                }
            }
            val preview = info?.second
            // White icons get a dark strip in the light theme (and black ones a light strip in the dark).
            val tone by produceState(PackTone.MIXED, p.packageName, p.versionCode) { value = a.icons.packTone(p.packageName) }
            val plate = plateFor(tone)
            val strip = if (plate == null) Modifier.fillMaxWidth().padding(top = 8.dp, end = 8.dp)
                else Modifier.fillMaxWidth().padding(top = 8.dp, end = 8.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).background(plate).padding(8.dp)
            Row(strip, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (preview == null) repeat(8) { IconImage(null, 28.dp) }
                else preview.take(if (plate == null) 8 else 7).forEach { IconImage(it, 28.dp) }
            }
        }
    }
}
