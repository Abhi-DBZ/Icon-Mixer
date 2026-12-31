package com.iconforge.app

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.UserHandle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.iconforge.app.core.AppScanner
import com.iconforge.app.core.IconLoader
import com.iconforge.app.core.IconPacks
import com.iconforge.app.core.ThemeRepository
import com.iconforge.app.data.AppDatabase
import com.iconforge.app.data.InstalledApp
import com.iconforge.app.data.Settings
import com.iconforge.app.export.PackBuilds
import com.iconforge.app.export.PackExporter
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class IconForgeApp : Application() {
    lateinit var db: AppDatabase; private set
    lateinit var settings: Settings; private set
    lateinit var packs: IconPacks; private set
    lateinit var scanner: AppScanner; private set
    lateinit var icons: IconLoader; private set
    lateinit var repo: ThemeRepository; private set
    lateinit var exporter: PackExporter; private set

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pendingSync: Job? = null

    override fun onCreate() {
        super.onCreate()
        db = AppDatabase.create(this)
        settings = Settings(this)
        packs = IconPacks(this)
        scanner = AppScanner(this)
        icons = IconLoader(this, packs)
        repo = ThemeRepository(this, db, packs, scanner, settings)
        exporter = PackExporter(this, db, packs, icons, repo)

        Notifications.createChannel(this)
        NewAppWorker.schedule(this)
        UpdateCheckWorker.schedule(this)
        scope.launch(Dispatchers.IO) { runCatching { icons.trimDiskCache() }; runCatching { repo.purgeUnusedImages() } }
        applyNightMode()
        scope.launch { settings.themeMode.collect { applyNightMode() } }

        // While the app process is alive, react to installs immediately.
        getSystemService(LauncherApps::class.java).registerCallback(object : LauncherApps.Callback() {
            override fun onPackageAdded(packageName: String, user: UserHandle) { icons.forget(packageName); changed(user) }
            override fun onPackageRemoved(packageName: String, user: UserHandle) { icons.forget(packageName); changed(user) }
            override fun onPackageChanged(packageName: String, user: UserHandle) { icons.forget(packageName); changed(user) }
            override fun onPackagesAvailable(names: Array<out String>, user: UserHandle, replacing: Boolean) = changed(user)
            override fun onPackagesUnavailable(names: Array<out String>, user: UserHandle, replacing: Boolean) = changed(user)
        })
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        icons.lookChanged()          // dark mode or wallpaper colours: icons are drawn again
    }

    /** Tells Android the app's own Light / Dark choice, so the start screen has the right colour too (Android 12+). */
    private fun applyNightMode() {
        val mode = settings.themeMode.value
        if (Build.VERSION.SDK_INT < 31 || settings.systemNightMode == mode) return
        // Nothing was ever chosen: the app follows the phone already.
        if (settings.systemNightMode != -1 || mode != Settings.MODE_SYSTEM) {
            getSystemService(android.app.UiModeManager::class.java).setApplicationNightMode(when (mode) {
                Settings.MODE_LIGHT -> android.app.UiModeManager.MODE_NIGHT_NO
                Settings.MODE_DARK -> android.app.UiModeManager.MODE_NIGHT_YES
                else -> android.app.UiModeManager.MODE_NIGHT_AUTO
            })
        }
        settings.systemNightMode = mode
    }

    private fun changed(user: UserHandle) {
        if (user != Process.myUserHandle()) return
        pendingSync?.cancel()
        pendingSync = scope.launch {
            delay(1500) // installs fire several callbacks; sync once
            syncNow(notify = true)
        }
    }

    /**
     * Re-scan apps and icon packs; notify about new unthemed apps. Every check goes through here,
     * so whoever finds a new app first, the installed pack is updated.
     */
    suspend fun syncNow(notify: Boolean): com.iconforge.app.core.SyncResult {
        runCatching { repo.syncPacks() }
        val r = repo.syncApps()
        if (notify && settings.notifyNewApps.value && r.stillMissing.isNotEmpty()) {
            Notifications.newApps(this, r.stillMissing, settings.activeTheme.value)
        }
        // New apps got icons: refresh the pack that's on the home screen.
        if (r.activeThemedNew > 0 && settings.autoUpdatePack.value) {
            val theme = db.themes().get(settings.activeTheme.value)
            if (theme != null && exporter.isInstalled(theme)) {
                val gone = repo.goneKeys(theme.id).size
                // Never take icons off the home screen without asking.
                if (gone > 0) Notifications.packUpdate(this, "Your icon pack was not updated",
                    "$gone icons came from an icon pack you removed. Open Icon Mixer to decide.", null)
                else PackUpdateWorker.enqueue(this, theme.id, auto = true)
            }
        }
        return r
    }
}

/** Whether an activity is visible (installers may only start screens from the foreground). */
object AppState {
    @Volatile var foreground = false
}

/**
 * Builds a theme's pack and installs it, whichever screen is open, with the progress on Home and
 * in the notification shade. "auto" (new apps got icons) waits a moment; an update of a pack this
 * app installed goes through silently on Android 12+.
 */
class PackUpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app
        val id = inputData.getLong("theme", 0L)
        val silent = inputData.getBoolean("silent", true)
        val name = app.db.themes().get(id)?.name ?: return Result.failure()
        val title = if (silent) "Updating your icon pack" else "Building “$name”"
        PackBuilds.start(id, title)
        var shown = -1
        return try {
            val apk = app.exporter.buildApk(id) { p, text ->
                PackBuilds.progress(id, p, text)
                val pct = (p * 100).toInt()
                if (pct / 4 != shown / 4) { shown = pct; Notifications.buildProgress(app, title, text, pct) }
            }
            val canInstall = app.packageManager.canRequestPackageInstalls()
            PackBuilds.set(id) { it.copy(working = false, file = apk, message = if (canInstall) null else "The pack is ready to install") }
            if (canInstall) app.exporter.install(apk, silent = silent, themeId = id)
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            PackBuilds.set(id) { it.copy(working = false) }
            throw e
        } catch (e: Throwable) {          // also "out of memory" on very big packs
            val why = if (e is OutOfMemoryError) "not enough memory, try a smaller icon size" else e.message ?: e.javaClass.simpleName
            PackBuilds.say(id, "Couldn't build the pack: $why", failed = true)
            if (!AppState.foreground) Notifications.packUpdate(app, "Couldn't build “$name”", why, null)
            Result.failure()
        } finally { Notifications.buildDone(app) }
    }

    companion object {
        fun enqueue(ctx: Context, themeId: Long, auto: Boolean = false, silent: Boolean = true) {
            if (!auto) PackBuilds.start(themeId, "Starting")
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                "pack-update-$themeId", androidx.work.ExistingWorkPolicy.REPLACE,
                androidx.work.OneTimeWorkRequestBuilder<PackUpdateWorker>()
                    .setInitialDelay(if (auto) 5 else 0, TimeUnit.SECONDS)
                    .setInputData(androidx.work.workDataOf("theme" to themeId, "silent" to silent))
                    .build(),
            )
        }
    }
}

val Context.app: IconForgeApp get() = applicationContext as IconForgeApp

/**
 * Periodic fallback for detecting installs while the app isn't running (Android no
 * longer delivers PACKAGE_ADDED broadcasts to manifest receivers). Cheap when nothing changed.
 */
class NewAppWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app
        // Android starts this counter again at every restart, so an old number would hide new apps.
        val boot = android.provider.Settings.Global.getInt(applicationContext.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0)
        if (app.settings.changedPackagesBoot != boot) { app.settings.changedPackagesSeq = 0; app.settings.changedPackagesBoot = boot }
        val seq = app.settings.changedPackagesSeq
        val changes = applicationContext.packageManager.getChangedPackages(seq)
        if (changes == null && seq != 0) return Result.success()
        changes?.let { app.settings.changedPackagesSeq = it.sequenceNumber }
        app.syncNow(notify = true)
        return Result.success()
    }

    companion object {
        fun schedule(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                "new-apps",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<NewAppWorker>(30, TimeUnit.MINUTES).build(),
            )
        }
    }
}

/**
 * Looks for a new Icon Mixer release on GitHub every few hours (with a network) and posts one
 * notification per new version. Off with Settings → App updates → check automatically.
 */
class UpdateCheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app
        if (!app.settings.autoUpdateCheck.value) return Result.success()
        val r = runCatching { com.iconforge.app.core.Updater.latest() }.getOrNull() ?: return Result.success()
        val local = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: return Result.success()
        if (com.iconforge.app.core.Updater.isNewer(r.version, local) && app.settings.notifiedUpdate != r.version) {
            Notifications.appUpdate(app, r.version)
            app.settings.notifiedUpdate = r.version
        }
        return Result.success()
    }

    companion object {
        fun schedule(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                "update-check",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<UpdateCheckWorker>(6, TimeUnit.HOURS)
                    .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build())
                    .build(),
            )
        }
    }
}

object Notifications {
    private const val CHANNEL = "new_apps"
    private const val CHANNEL_PACK = "pack_updates"
    private const val CHANNEL_APP = "app_updates"

    /** A new Icon Mixer version is on GitHub; tapping opens the app, where Home offers Update. */
    fun appUpdate(ctx: Context, version: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val tap = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN, "update")
        }
        val pi = PendingIntent.getActivity(ctx, 9, tap, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL_APP)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Icon Mixer $version is available")
            .setContentText("Tap to open Icon Mixer and update")
            .setContentIntent(pi).setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(1003, n) }
    }
    const val EXTRA_OPEN = "open"
    const val EXTRA_THEME = "theme"
    const val EXTRA_COMPONENT = "component"

    fun createChannel(ctx: Context) {
        val ch = NotificationChannel(CHANNEL, "New apps needing icons", NotificationManager.IMPORTANCE_DEFAULT)
            .apply { description = "When you install an app your theme has no icon for" }
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_PACK, "Icon pack updates", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "When your installed icon pack is updated with new icons" },
        )
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_APP, "App updates", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "When a new version of Icon Mixer is available" },
        )
    }

    private fun allowed(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Quiet progress line while a pack is being built. */
    fun buildProgress(ctx: Context, title: String, text: String, percent: Int) {
        if (!allowed(ctx)) return
        val pi = PendingIntent.getActivity(ctx, 6, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL_PACK)
            .setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText(text)
            .setProgress(100, percent, percent <= 0).setOngoing(true).setOnlyAlertOnce(true).setSilent(true).setContentIntent(pi)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(1004, n) }
    }

    fun buildDone(ctx: Context) { NotificationManagerCompat.from(ctx).cancel(1004) }

    /** [action] (optional) runs when tapped, e.g. the installer's confirm screen. */
    fun packUpdate(ctx: Context, title: String, text: String, action: Intent?) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val tap = action ?: Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(ctx, 8, tap, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL_PACK)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title).setContentText(text)
            .setContentIntent(pi).setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(1002, n) }
    }

    fun newApps(ctx: Context, apps: List<InstalledApp>, themeId: Long) {
        if (themeId == 0L) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val single = apps.size == 1
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_THEME, themeId)
            if (single) { putExtra(EXTRA_OPEN, "picker"); putExtra(EXTRA_COMPONENT, apps[0].componentKey) }
            else putExtra(EXTRA_OPEN, "new")
        }
        val pi = PendingIntent.getActivity(ctx, 7, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val title = if (single) "${apps[0].label} needs an icon" else "${apps.size} new apps need icons"
        val text = if (single) "Your icon pack has no icon for it. Tap to pick one."
        else apps.take(4).joinToString(", ") { it.label } + if (apps.size > 4) "…" else ""
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(1001, n) }
    }
}
