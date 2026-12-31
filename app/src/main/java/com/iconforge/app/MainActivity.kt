package com.iconforge.app

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.iconforge.app.export.InstallEvents
import kotlinx.coroutines.flow.collectLatest
import com.iconforge.app.ui.AppIcons
import com.iconforge.app.ui.IconsScreen
import com.iconforge.app.ui.EditorScreen
import com.iconforge.app.ui.ExportScreen
import com.iconforge.app.ui.HomeScreen
import com.iconforge.app.ui.IconForgeTheme
import com.iconforge.app.ui.MainViewModel
import com.iconforge.app.ui.PacksScreen
import com.iconforge.app.ui.PickerScreen
import com.iconforge.app.ui.SettingsScreen
import androidx.compose.material3.Scaffold

/** Routes. Component keys contain '/', so they are Uri-encoded. */
object Routes {
    const val HOME = "home"
    const val ICONS = "icons"
    const val PACKS = "packs"
    const val SETTINGS = "settings"
    fun editor(themeId: Long, filter: String = "ALL") = "editor/$themeId?filter=$filter"
    fun picker(themeId: Long, keys: Collection<String>) = "picker/$themeId?keys=" + Uri.encode(keys.joinToString("|"))
    /** Every missing app of a theme, one after another. */
    fun fix(themeId: Long) = "fix/$themeId"
    fun export(themeId: Long) = "export/$themeId"
    fun preview(themeId: Long) = "preview/$themeId"
}

class MainActivity : ComponentActivity() {
    private val pendingIntent = mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        app.icons.lookChanged()
        // Once only: not again when the screen is made anew (rotation, dark mode) or opened from Recents.
        val old = savedInstanceState != null || (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        pendingIntent.value = intent.takeUnless { old }
        setContent {
            IconForgeTheme(app.settings) {
                val tourDone by app.settings.tourDone.collectAsState()
                androidx.compose.foundation.layout.Box {
                    Root(pendingIntent.value) { pendingIntent.value = null }
                    if (!tourDone) com.iconforge.app.ui.TourScreen { app.settings.setTourDone(true) }
                }
            }
        }
    }

    override fun onStart() { super.onStart(); AppState.foreground = true }
    override fun onStop() { AppState.foreground = false; super.onStop() }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pendingIntent.value = intent
    }
}

private class Tab(val route: String, val label: String, val icon: ImageVector, val iconOn: ImageVector)

private val tabs = listOf(
    Tab(Routes.HOME, "Themes", AppIcons.Home, AppIcons.HomeOn),
    Tab(Routes.ICONS, "Icons", AppIcons.Category, AppIcons.CategoryOn),
    Tab(Routes.PACKS, "Icon packs", AppIcons.Palette, AppIcons.PaletteOn),
    Tab(Routes.SETTINGS, "Settings", AppIcons.Settings, AppIcons.SettingsOn),
)

@Composable
private fun Root(launchIntent: Intent?, consumed: () -> Unit) {
    val nav = rememberNavController()
    val vm: MainViewModel = viewModel()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        vm.messages.collect { m ->
            val r = snackbar.showSnackbar(
                m.text, actionLabel = m.action, withDismissAction = m.action != null,
                duration = if (m.action != null) androidx.compose.material3.SnackbarDuration.Long else androidx.compose.material3.SnackbarDuration.Short,
            )
            if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) m.onAction?.invoke()
        }
    }
    LaunchedEffect(Unit) { InstallEvents.events.collect { snackbar.showSnackbar(it) } }
    // Icon changed / removed: a short snackbar with Undo (a newer change replaces the old one).
    LaunchedEffect(Unit) {
        vm.undoable.collectLatest { change ->
            snackbar.currentSnackbarData?.dismiss()
            val r = snackbar.showSnackbar(change.text, actionLabel = "Undo", duration = androidx.compose.material3.SnackbarDuration.Short)
            if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) vm.undo(change.themeId)
        }
    }
    // Packs or apps may have been installed while we were away.
    var first by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        if (!first) { vm.refreshQuietly(); vm.checkOnOpen() }
        first = false
        onPauseOrDispose { }
    }

    // Deep links from the "new app" notification.
    LaunchedEffect(launchIntent) {
        val i = launchIntent ?: return@LaunchedEffect
        // A theme file shared from / opened in another app: import it.
        val shared: Uri? = when (i.action) {
            Intent.ACTION_SEND -> @Suppress("DEPRECATION") (if (Build.VERSION.SDK_INT >= 33)
                i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM))
            Intent.ACTION_VIEW -> i.data
            else -> null
        }
        if (shared != null) { vm.import(shared) { nav.switchTab(Routes.HOME) }; consumed(); return@LaunchedEffect }
        val theme = i.getLongExtra(Notifications.EXTRA_THEME, 0L)
        when (i.getStringExtra(Notifications.EXTRA_OPEN)) {
            "picker" -> i.getStringExtra(Notifications.EXTRA_COMPONENT)?.let { nav.navigate(Routes.picker(theme, listOf(it))) }
            "new" -> nav.navigate(Routes.editor(theme, "NEW"))
            "update" -> vm.checkOnOpen(force = true)        // the banner on Home has the Update button
        }
        consumed()
    }

    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val showBar = tabs.any { it.route == route }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar, if (showBar) Modifier else Modifier.navigationBarsPadding()) },
        bottomBar = {
            if (showBar) NavigationBar {
                tabs.forEach { t ->
                    NavigationBarItem(
                        selected = route == t.route,
                        onClick = { nav.switchTab(t.route) },
                        icon = { Icon(if (route == t.route) t.iconOn else t.icon, null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0),
    ) { pad ->
        NavHost(nav, startDestination = Routes.HOME, modifier = Modifier.padding(pad)) {
            composable(Routes.HOME) { HomeScreen(vm, nav) }
            composable(Routes.ICONS) { IconsScreen(vm) }
            composable(Routes.PACKS) { PacksScreen(vm, nav) }
            composable(Routes.SETTINGS) { SettingsScreen(vm) }
            composable("editor/{themeId}?filter={filter}") { e ->
                val id = e.arguments?.getString("themeId")?.toLongOrNull() ?: return@composable
                EditorScreen(vm, nav, id, e.arguments?.getString("filter") ?: "ALL")
            }
            composable("picker/{themeId}?keys={keys}") { e ->
                val id = e.arguments?.getString("themeId")?.toLongOrNull() ?: return@composable
                val keys = (e.arguments?.getString("keys") ?: "").split('|').filter { it.isNotBlank() }
                PickerScreen(vm, nav, id, keys)
            }
            composable("fix/{themeId}") { e ->
                val id = e.arguments?.getString("themeId")?.toLongOrNull() ?: return@composable
                com.iconforge.app.ui.FixScreen(vm, nav, id)
            }
            composable("preview/{themeId}") { e ->
                val id = e.arguments?.getString("themeId")?.toLongOrNull() ?: return@composable
                com.iconforge.app.ui.PreviewScreen(vm, nav, id)
            }
            composable("export/{themeId}") { e ->
                val id = e.arguments?.getString("themeId")?.toLongOrNull() ?: return@composable
                ExportScreen(nav, id)
            }
        }
    }
    com.iconforge.app.ui.UpdateSheet(vm)
    if (route == Routes.HOME) AskNotifications(vm)
}

/** Asks once, on Home after the first theme was made, whether new-app reminders may be shown. */
@Composable
private fun AskNotifications(vm: MainViewModel) {
    if (Build.VERSION.SDK_INT < 33) return
    val s = vm.a.settings
    val asked by s.notifAsked.collectAsState()
    val tourDone by s.tourDone.collectAsState()
    val themes by vm.themes.collectAsState()
    val updating by vm.showUpdateSheet.collectAsState()
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    if (asked || !tourDone || themes.isEmpty() || updating) return
    val granted = androidx.core.content.ContextCompat.checkSelfPermission(vm.a, Manifest.permission.POST_NOTIFICATIONS) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
    if (granted) { LaunchedEffect(Unit) { s.setNotifAsked() }; return }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { s.setNotifAsked() },
        icon = { Icon(AppIcons.Bell, null) },
        title = { Text("Tell you about new apps?") },
        text = { Text("When you install an app your theme has no icon for, Icon Mixer can let you know, so it doesn't stand out on your home screen.") },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = { s.setNotifAsked(); ask.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow") }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { s.setNotifAsked() }) { Text("Not now") } },
    )
}

fun NavHostController.switchTab(route: String) = navigate(route) {
    popUpTo(Routes.HOME) { saveState = true }
    launchSingleTop = true
    restoreState = true
}
