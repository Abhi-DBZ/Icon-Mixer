package com.iconforge.app.export

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.iconforge.app.core.IconLoader
import com.iconforge.app.core.IconLook
import com.iconforge.app.core.IconPacks
import com.iconforge.app.core.IconSrc
import com.iconforge.app.core.ThemeRepository
import com.iconforge.app.data.AppDatabase
import com.iconforge.app.data.MappingEntity
import com.iconforge.app.data.Source
import com.iconforge.app.data.ThemeEntity
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.security.auth.x500.X500Principal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Everything an export needs, rendered once and shared by the APK and ZIP writers. */
class RenderedTheme(
    val theme: ThemeEntity,
    val packageName: String,
    val icons: List<PackIcon>,
    val mappings: List<PackMapping>,
    val json: JSONObject,
    val collage: PackIcon?,
    val calendars: List<PackCalendar> = emptyList(),
    val live: LiveBundle? = null,
    /** Your own pictures as you picked them (file name in the ZIP → file), so an import is not shaped twice. */
    val pictures: Map<String, File> = emptyMap(),
)

/** Turns a theme into an installable icon-pack APK or a ZIP backup, and imports them back. */
class PackExporter(
    private val context: Context,
    private val db: AppDatabase,
    private val packs: IconPacks,
    private val loader: IconLoader,
    private val repo: ThemeRepository,
) {
    /** Each theme builds in its own folder, so one build never removes another one's file. */
    private fun exportDir(themeId: Long) = File(context.cacheDir, "exports/$themeId").apply { mkdirs() }
    /** One build at a time: they are heavy, and two would fight over memory. */
    private val buildLock = Mutex()

    fun packageNameFor(theme: ThemeEntity) = "$PACK_PREFIX${theme.packSuffix}"

    /** An icon pack this app exported that is installed on the phone. */
    data class InstalledPack(
        val packageName: String, val label: String, val versionName: String?,
        /** Signed with this phone's export key, so a re-export can update it in place. */
        val updatable: Boolean,
        /** Theme that exports to this package, if any. */
        val themeId: Long?,
    )

    /** All installed packs made by Icon Mixer. */
    suspend fun installedPacks(): List<InstalledPack> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val mine = runCatching { PackSigner.keyAndCert().second.encoded }.getOrNull()
        val themes = db.themes().all()
        pm.queryIntentActivities(Intent("org.adw.launcher.THEMES"), 0)
            .mapNotNull { it.activityInfo?.packageName }.distinct()
            .filter { it.startsWith(PACK_PREFIX) }
            .mapNotNull { pkg ->
                val info = runCatching {
                    @Suppress("DEPRECATION")
                    if (Build.VERSION.SDK_INT >= 28) pm.getPackageInfo(pkg, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
                    else pm.getPackageInfo(pkg, android.content.pm.PackageManager.GET_SIGNATURES)
                }.getOrNull() ?: return@mapNotNull null
                @Suppress("DEPRECATION")
                val signers = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
                val updatable = mine != null && signers?.any { it.toByteArray().contentEquals(mine) } == true
                InstalledPack(
                    pkg, info.applicationInfo?.loadLabel(pm)?.toString() ?: pkg, info.versionName, updatable,
                    themes.firstOrNull { packageNameFor(it) == pkg }?.id,
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    /**
     * Keeps one installed pack per name: if this theme's own pack isn't installed but another
     * pack with the same name is (made by this phone's Icon Mixer, not used by another theme),
     * the theme takes over that package so installing updates it instead of adding a second app.
     */
    suspend fun adoptSameNamePack(themeId: Long) {
        val t = db.themes().get(themeId) ?: return
        if (isInstalled(t)) return
        val match = installedPacks().firstOrNull { it.updatable && it.themeId == null && it.label == t.name } ?: return
        repo.setPackSuffix(themeId, match.packageName.removePrefix(PACK_PREFIX))
    }

    /** Opens the system uninstall screen for an exported pack. */
    fun uninstall(packageName: String) {
        context.startActivity(
            Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    companion object {
        const val PACK_PREFIX = "com.iconforge.pack."
        /** A pack's versionCode is the time its build started, in seconds after this. */
        private const val VERSION_EPOCH = 1_700_000_000L
    }

    /** When the pack installed for this theme was built, or null when it isn't installed. */
    private fun installedBuildTime(t: ThemeEntity): Long? = runCatching {
        val pi = context.packageManager.getPackageInfo(packageNameFor(t), 0)
        (androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(pi) + VERSION_EPOCH) * 1000 + 999
    }.getOrNull()

    /** The theme has changes that the pack on the phone (or the saved file) doesn't have yet. */
    fun isWaiting(t: ThemeEntity): Boolean =
        installedBuildTime(t)?.let { t.updatedAt > it } ?: (t.exportCount > 0 && t.updatedAt > t.lastExportedAt)

    // ------------------------------------------------------------ render

    /**
     * Renders the theme. [forApk] adds calendar icons and, with [live], copies XML icons
     * (Material You) as resources instead of images; ZIP backups always use images.
     */
    suspend fun render(themeId: Long, progress: (Float, String) -> Unit, forApk: Boolean = false, live: Boolean = false): RenderedTheme = withContext(Dispatchers.Default) {
        val theme = db.themes().get(themeId) ?: error("Theme not found")
        val size = theme.iconSize
        val look = IconLook.of(theme)
        // Flat tiles: every icon on a plain colour tile (pictures only, so no live copies).
        val tile = look.tile
        // Own colour for live Material You icons: wallpaper colour references become fixed colours.
        val iconPalette = theme.iconColour?.let { IconPalette.forSeed(it) }
        val apps = db.apps().all().associateBy { it.componentKey }
        val maps = db.mappings().forTheme(themeId).sortedBy { apps[it.componentKey]?.label?.lowercase() ?: "~" + it.componentKey }

        val names = HashSet<String>()
        val bySource = HashMap<String, String>()   // icon source key → resource name
        val icons = ArrayList<PackIcon>()
        val outMaps = ArrayList<PackMapping>()
        val jsonMaps = JSONArray()
        val calendars = ArrayList<PackCalendar>()
        val bundle = LiveBundle()
        val liveBySource = HashMap<String, String>()
        val copiers = HashMap<String, LiveCopier?>()
        val sources = ArrayList<SourceRes>()
        val previews = ArrayList<IconSrc>()
        val pictures = LinkedHashMap<String, File>()

        fun copier(pack: String): LiveCopier? = copiers.getOrPut(pack) {
            runCatching {
                val ai = context.packageManager.getApplicationInfo(pack, 0)
                val apks = listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
                SourceRes(apks.map { File(it) }).also { sources += it }.let { LiveCopier(it, pack, iconPalette) }
            }.getOrNull()
        }

        fun unique(base: String): String {
            var n = base; var i = 2
            while (!names.add(n)) n = "${base}_${i++}"
            return n
        }

        /** Same picture under another name in the pack → one name, so it is copied once. */
        fun canon(src: IconSrc): IconSrc = when (src) {
            is IconSrc.Pack -> packs.cached(src.pack)?.let { IconSrc.Pack(src.pack, it.canonical(src.drawable)) } ?: src
            is IconSrc.Adjusted -> src.copy(base = canon(src.base))
            else -> src
        }

        fun addIcon(src0: IconSrc, base: String): String? {
            val src = canon(src0)
            bySource[src.key]?.let { return it }
            // Draw in light and dark mode; keep the dark picture only when it differs
            // (packs with day/night icons), so the launcher can switch with the phone's theme.
            val bmp = loader.renderForExport(src, size, look, night = false) ?: return null
            val dark = loader.renderForExport(src, size, look, night = true)?.takeIf { !it.sameAs(bmp) }
            val name = unique(base)
            icons += PackIcon(name, bmp.png(), dark?.png())
            bySource[src.key] = name
            return name
        }

        /** Live copy of a pack's XML icon; null = not XML / not copyable (use an image). */
        fun addLive(pack: String, drawable0: String, base: String): String? {
            val drawable = packs.cached(pack)?.canonical(drawable0) ?: drawable0
            val k = "$pack:$drawable"
            liveBySource[k]?.let { return it }
            val c = copier(pack) ?: return null
            val name = unique(base)
            // With a theme shape, adaptive icons are rewritten already cut to it (still live).
            val ok = c.collect(drawable, name, bundle, shape = ShapePaths.svg(look.shape.name), shapeAll = look.shapeAll, scale = look.scale)
            return if (ok) name.also { liveBySource[k] = it } else { names.remove(name); null }
        }

        // Packs parsed up front, so their duplicate names are known (see canon).
        (maps.mapNotNull { it.iconPack } + listOfNotNull(theme.basePack)).distinct().forEach { packs.load(it) }

        maps.forEachIndexed { i, m ->
            ensureActive()
            if (i % 5 == 0) progress(i.toFloat() / maps.size.coerceAtLeast(1) * 0.85f, "Drawing icons ${i + 1}/${maps.size}")
            val app = apps[m.componentKey]
            val src = IconSrc.of(m, app) ?: return@forEachIndexed
            if (m.source == Source.ORIGINAL && app == null) return@forEachIndexed
            fun remember(icon: String?) {
                jsonMaps.put(JSONObject().apply {
                    put("component", m.componentKey); put("package", m.packageName); put("source", m.source)
                    put("pack", m.iconPack ?: JSONObject.NULL); put("drawable", m.iconResource ?: JSONObject.NULL)
                    put("manual", m.isManual); icon?.let { put("icon", it) }
                    if (m.scale != 1f) put("scale", m.scale.toDouble())
                    m.bgColor?.let { put("plate", it) }
                    if (m.isGuess) put("review", true)
                    app?.let { put("label", it.label) }
                    if (!forApk && m.source == Source.CUSTOM && m.customPath != null) File(m.customPath).takeIf { it.exists() }?.let { f ->
                        val name = "t${theme.id}_${f.name}"
                        pictures[name] = f; put("picture", name)
                    }
                })
            }
            val base = when (m.source) {
                Source.PACK -> ApkBuilder.resName(m.iconResource ?: m.packageName)
                Source.CUSTOM -> "custom_" + ApkBuilder.resName(m.packageName)
                else -> "app_" + ApkBuilder.resName(m.packageName)
            }
            // Pack icons only; adjusted ones (size / plate) are pictures.
            val canLive = forApk && live && tile == null && m.source == Source.PACK && m.scale == 1f && m.bgColor == null
            val res = (if (canLive) addLive(m.iconPack!!, m.iconResource!!, base) else null) ?: addIcon(src, base)
            if (res == null) {
                // Its pack is not on the phone now; a backup still remembers the choice.
                if (m.source == Source.PACK) remember(null)
                return@forEachIndexed
            }
            if (previews.size < 4) previews += src
            val cls = m.componentKey.substringAfter('/')
            outMaps += PackMapping(m.packageName, cls, res)
            // Dynamic calendar icon (date on the icon), when the source pack has one for this app.
            if (forApk && m.source == Source.PACK && m.iconPack != null) {
                val pack = packs.load(m.iconPack)
                // The pack's calendar for this app, else any dated set the chosen icon belongs to
                // (so a calendar icon picked for another calendar app shows today's date too).
                val prefix = pack?.calendars?.get(m.componentKey) ?: pack?.dateSetOf(m.iconResource)
                if (prefix != null) {
                    val newPrefix = "cal_" + ApkBuilder.resName(m.packageName) + "_"
                    val ok = (1..31).all { d ->
                        val n = newPrefix + d
                        // Same size, plate and dark version as the app's normal icon.
                        val day = IconSrc.of(m.copy(iconResource = prefix + d), app)!!
                        val light = loader.renderForExport(day, size, look, night = false)
                        if (light == null || !names.add(n)) return@all false
                        val dark = loader.renderForExport(day, size, look, night = true)?.takeIf { !it.sameAs(light) }
                        icons += PackIcon(n, light.png(), dark?.png())
                        true
                    }
                    if (ok) calendars += PackCalendar(m.packageName, cls, newPrefix)
                }
            }
            remember(res)
        }

        // Optional: carry the whole base pack, so apps installed later are themed too.
        val base = repo.themePack(themeId)
        if (theme.wholePack && base != null) {
            val pack = packs.load(base)
            if (pack != null) {
                val done = outMaps.map { "${it.packageName}/${it.activityName}" }.toHashSet()
                // Every app the pack knows gets a mapping, but each picture is copied only once
                // (the same icon is often listed for several apps or under several names).
                val entries = pack.byComponent.entries.filter { it.key !in done }
                val pictures = entries.map { pack.canonical(it.value) }.distinct().size
                val copied = HashSet<String>()
                entries.forEach { (comp, drawable0) ->
                    ensureActive()
                    val drawable = pack.canonical(drawable0)
                    if (copied.add(drawable) && copied.size % 25 == 0)
                        progress(0.85f * (copied.size.toFloat() / pictures), "Copying ${pack.label} ${copied.size}/$pictures")
                    val name = ApkBuilder.resName(drawable)
                    val res = (if (forApk && live && tile == null) addLive(base, drawable, name) else null)
                        ?: addIcon(IconSrc.Pack(base, drawable), name) ?: return@forEach
                    outMaps += PackMapping(comp.substringBefore('/'), comp.substringAfter('/'), res)
                }
            }
        }

        progress(0.88f, "Packing")
        sources.forEach { it.close() }
        val previewPngs = previews.mapNotNull { loader.renderForExport(it, size, look, night = false)?.png() }
        val collage = previewPngs.takeIf { it.isNotEmpty() }?.let { PackIcon(unique("ic_pack_preview"), collage(it, size)) }
        val json = JSONObject().apply {
            put("format", "iconforge-theme"); put("version", 2)
            put("name", theme.name); put("createdAt", theme.createdAt); put("exportedAt", System.currentTimeMillis())
            put("basePack", theme.basePack ?: JSONObject.NULL); put("iconSize", size); put("iconShape", theme.iconShape); put("iconScale", theme.iconScale.toDouble())
            put("basePinned", theme.basePinned); put("liveColours", theme.liveColours)
            put("shapeAll", theme.shapeAll); put("wholePack", theme.wholePack)
            theme.iconColour?.let { put("iconColour", it) }
            theme.tileColour?.let { put("tileColour", it); put("tileGlyph", theme.tileGlyph ?: JSONObject.NULL) }
            put("packageName", packageNameFor(theme)); put("mappings", jsonMaps)
        }
        RenderedTheme(theme, packageNameFor(theme), icons, outMaps, json, collage, calendars, bundle.takeIf { !it.isEmpty }, pictures)
    }

    private fun Bitmap.png(): ByteArray = ByteArrayOutputStream().also { compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    private fun collage(icons: List<ByteArray>, size: Int): ByteArray {
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val half = size / 2; val pad = size / 16
        icons.forEachIndexed { i, icon ->
            val bmp = android.graphics.BitmapFactory.decodeByteArray(icon, 0, icon.size) ?: return@forEachIndexed
            val x = (i % 2) * half; val y = (i / 2) * half
            c.drawBitmap(bmp, null, Rect(x + pad, y + pad, x + half - pad, y + half - pad), null)
        }
        return out.png()
    }

    // ------------------------------------------------------------ APK

    /** Builds and signs the pack. Returns the APK in the app's cache. */
    suspend fun buildApk(themeId: Long, progress: (Float, String) -> Unit): File = buildLock.withLock {
        adoptSameNamePack(themeId)
        // Taken before drawing starts, so a change made during the build still counts as waiting.
        val vc = ((System.currentTimeMillis() / 1000) - VERSION_EPOCH).toInt().coerceAtLeast(1)
        val live = db.themes().get(themeId)?.liveColours == true
        val r = render(themeId, progress, forApk = true, live = live)
        withContext(Dispatchers.IO) {
            progress(0.92f, "Building APK")
            val icons = r.icons + listOfNotNull(r.collage)
            val spec = PackSpec(
                packageName = r.packageName,
                label = r.theme.name,
                versionCode = vc,
                versionName = "1.${r.theme.exportCount + 1}",
                icons = icons,
                mappings = r.mappings,
                appIconRes = r.collage?.resName,
                extraFiles = mapOf("assets/iconforge/theme.json" to r.json.toString(2).toByteArray()),
                calendars = r.calendars,
                live = r.live,
            )
            val dir = exportDir(themeId)
            dir.listFiles()?.forEach { it.delete() }
            val unsigned = File(dir, "unsigned.apk")
            val signed = File(dir, fileName(r.theme.name) + ".apk")
            ApkBuilder.buildUnsigned(spec, unsigned)
            progress(0.97f, "Signing")
            val (key, cert) = PackSigner.keyAndCert()
            ApkBuilder.sign(unsigned, signed, key, listOf(cert))
            unsigned.delete()
            repo.markBuilt(themeId)
            progress(1f, "Done")
            signed
        }
    }

    /**
     * Hands the APK to the system installer. With [silent] (Android 12+) an update of a pack
     * this app installed earlier goes through without the confirm screen.
     */
    fun install(apk: File, silent: Boolean = false, selfUpdate: Boolean = false, themeId: Long = 0L) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (silent && Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("pack.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val intent = Intent(context, InstallResultReceiver::class.java).putExtra(InstallResultReceiver.EXTRA_SILENT, silent)
                .putExtra(InstallResultReceiver.EXTRA_SELF, selfUpdate)
                .putExtra(InstallResultReceiver.EXTRA_THEME, themeId)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
        }
    }

    fun isInstalled(theme: ThemeEntity): Boolean =
        runCatching { context.packageManager.getPackageInfo(packageNameFor(theme), 0) }.isSuccess

    // ------------------------------------------------------------ ZIP

    suspend fun exportZip(themeId: Long, uri: Uri, progress: (Float, String) -> Unit) {
        val r = render(themeId, progress)
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(uri, "wt")!!.use { os ->
                ZipOutputStream(os.buffered()).use { zip ->
                    zip.putNextEntry(ZipEntry("theme.json")); zip.write(r.json.toString(2).toByteArray()); zip.closeEntry()
                    r.icons.forEach { zip.putNextEntry(ZipEntry("icons/${it.resName}.png")); zip.write(it.png); zip.closeEntry() }
                    r.pictures.forEach { (name, f) ->
                        zip.putNextEntry(ZipEntry("pictures/$name")); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
                    }
                }
            }
            progress(1f, "Done")
        }
    }

    /** ZIP backup in the cache, for sharing straight to another app. */
    suspend fun shareZip(themeId: Long): File {
        val theme = db.themes().get(themeId) ?: error("Theme not found")
        val dir = File(context.cacheDir, "share").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val f = File(dir, fileName(theme.name) + ".zip")
        exportZip(themeId, Uri.fromFile(f)) { _, _ -> }
        return f
    }

    fun fileName(name: String) = name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().replace(' ', '_').ifEmpty { "IconTheme" }

    // ------------------------------------------------------------ import

    /**
     * Imports an IconForge ZIP backup or exported APK (theme.json inside), or — best effort —
     * any icon-pack APK/ZIP with an appfilter.xml and PNG icons. Returns the new theme id.
     */
    suspend fun import(uri: Uri): Long = withContext(Dispatchers.IO) {
        // Copied to a file first, so its pictures are read one by one: a big backup never has to fit in memory.
        val copy = File.createTempFile("import", ".zip", context.cacheDir)
        try {
            (context.contentResolver.openInputStream(uri) ?: error("Couldn't open that file")).use { i -> copy.outputStream().use { i.copyTo(it) } }
            val zip = try { ZipFile(copy) } catch (e: java.io.IOException) { error("That file is not a theme ZIP or an icon pack") }
            ThemeZip(zip).use { files ->
                val json = (files.text("theme.json") ?: files.text("assets/iconforge/theme.json"))?.let { JSONObject(it) }
                if (json != null) importJson(json, files) else importAppfilter(files)
            }
        } finally { copy.delete() }
    }

    /** A backup or pack file opened for import. */
    private class ThemeZip(private val zip: ZipFile) : AutoCloseable {
        /** Resource name → its picture (the light one, when there are two). */
        private val res: Map<String, ZipEntry> by lazy {
            val out = HashMap<String, ZipEntry>()
            for (e in zip.entries()) {
                val n = e.name
                if (e.isDirectory || !n.startsWith("res/") || !(n.endsWith(".png") || n.endsWith(".webp"))) continue
                val key = n.substringAfterLast('/').substringBeforeLast('.')
                val cur = out[key]
                val night = "-night" in n
                if (cur == null || (!night && ("-night" in cur.name || e.size > cur.size))) out[key] = e
            }
            out
        }

        private fun read(e: ZipEntry?): ByteArray? = e?.let { zip.getInputStream(it).use { i -> i.readBytes() } }
        fun text(name: String): String? = read(zip.getEntry(name))?.let { String(it) }
        fun icon(name: String): ByteArray? = read(zip.getEntry("icons/$name.png") ?: res[name])
        fun picture(name: String): ByteArray? = read(zip.getEntry("pictures/$name"))
        override fun close() = zip.close()
    }

    private suspend fun uniqueName(base: String): String {
        val existing = db.themes().all().map { it.name }.toSet()
        if (base !in existing) return base
        var i = 2
        while ("$base ($i)" in existing) i++
        return "$base ($i)"
    }

    private suspend fun importJson(json: JSONObject, files: ThemeZip): Long {
        val base = json.optString("basePack").takeIf { it.isNotEmpty() && it != "null" && packs.load(it) != null }
        val id = repo.createTheme(uniqueName(json.optString("name", "Imported theme")), null)
        // Keep updating the pack this theme was exported as, when it's installed here.
        json.optString("packageName").takeIf { it.startsWith(PACK_PREFIX) }?.let { repo.setPackSuffix(id, it.removePrefix(PACK_PREFIX)) }
        if (base != null) repo.setBasePack(id, base, pinned = json.optBoolean("basePinned", false))
        repo.setOptions(id) { t ->
            t.copy(
                iconShape = json.optString("iconShape").ifEmpty { t.iconShape },
                iconColour = if (json.has("iconColour")) json.optInt("iconColour") else null,
                tileColour = if (json.has("tileColour")) json.optInt("tileColour") else null,
                tileGlyph = if (json.has("tileColour") && !json.isNull("tileGlyph")) json.optInt("tileGlyph") else null,
                iconScale = json.optDouble("iconScale", 1.0).toFloat().takeIf { it in 0.5f..1.5f } ?: 1f,
                iconSize = json.optInt("iconSize", t.iconSize).takeIf { it in listOf(128, 192, 256) } ?: t.iconSize,
                liveColours = json.optBoolean("liveColours", false),
                shapeAll = json.optBoolean("shapeAll", false),
                wholePack = json.optBoolean("wholePack", false),
            )
        }
        val dir = File(repo.customDir, "t$id").apply { mkdirs() }
        val arr = json.optJSONArray("mappings") ?: JSONArray()
        val out = ArrayList<MappingEntity>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val comp = o.optString("component").takeIf { it.contains('/') } ?: continue
            val pkg = o.optString("package", comp.substringBefore('/'))
            val manual = o.optBoolean("manual", true)
            val source = o.optString("source")
            val pack = o.optString("pack").takeIf { it.isNotEmpty() && it != "null" }
            val drawable = o.optString("drawable").takeIf { it.isNotEmpty() && it != "null" }
            val loaded = pack?.let { packs.load(it) }
            val scale = o.optDouble("scale", 1.0).toFloat().takeIf { it in 0.3f..2f } ?: 1f
            val plate = if (o.has("plate")) o.optInt("plate") else null
            val review = o.optBoolean("review", false)
            // Size and plate go on icons that are drawn again here. Ready-made pictures already have them.
            fun fresh(source: String, pack: String?, drawable: String?, path: String? = null) =
                MappingEntity(id, comp, pkg, source, pack, drawable, path, manual, isGuess = review, scale = scale, bgColor = plate)
            out += when {
                source == Source.PACK && loaded != null && drawable != null && loaded.drawableId(drawable) != 0 ->
                    fresh(Source.PACK, pack, drawable)
                source == Source.ORIGINAL -> fresh(Source.ORIGINAL, null, null)
                source == Source.GENERATED && loaded != null -> fresh(Source.GENERATED, pack, null)
                else -> {
                    val picture = o.optString("picture").takeIf { it.isNotEmpty() }
                    val raw = picture?.let { files.picture(it) }
                    if (raw != null) {
                        val f = File(dir, "${ApkBuilder.resName(picture.substringBeforeLast('.'))}.png").apply { if (!exists()) writeBytes(raw) }
                        fresh(Source.CUSTOM, pack, drawable, f.path)
                    } else {
                        val icon = o.optString("icon")
                        val bytes = files.icon(icon) ?: continue
                        val f = File(dir, "${ApkBuilder.resName(icon)}.png").apply { if (!exists()) writeBytes(bytes) }
                        MappingEntity(id, comp, pkg, Source.CUSTOM, pack, drawable, f.path, manual, isGuess = review)
                    }
                }
            }
        }
        db.mappings().put(out)
        repo.refreshStats(id)
        return id
    }

    private suspend fun importAppfilter(files: ThemeZip): Long {
        val xml = (files.text("assets/appfilter.xml") ?: files.text("appfilter.xml"))
            ?: error("No theme.json or appfilter.xml in this file")
        val id = repo.createTheme(uniqueName("Imported pack"), null)
        val dir = File(repo.customDir, "t$id").apply { mkdirs() }
        val re = Regex("""component="ComponentInfo\{([^/}]+)/([^}]+)\}"\s+drawable="([^"]+)"""")
        val out = ArrayList<MappingEntity>()
        re.findAll(xml).forEach { m ->
            val (pkg, clsRaw, icon) = m.destructured
            val cls = if (clsRaw.startsWith(".")) pkg + clsRaw else clsRaw
            val bytes = files.icon(icon) ?: return@forEach
            val f = File(dir, "${ApkBuilder.resName(icon)}.png").apply { if (!exists()) writeBytes(bytes) }
            out += MappingEntity(id, "$pkg/$cls", pkg, Source.CUSTOM, null, icon, f.path, isManual = true)
        }
        db.mappings().put(out.distinctBy { it.componentKey })
        repo.refreshStats(id)
        return id
    }
}

/** Key that signs exported packs; lives in the phone's Android Keystore, so re-exports update in place. */
object PackSigner {
    private const val ALIAS = "iconforge_pack_signer"

    fun keyAndCert(): Pair<PrivateKey, X509Certificate> {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(ALIAS)) {
            val now = System.currentTimeMillis()
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .setCertificateSubject(X500Principal("CN=Icon Mixer Pack"))
                .setCertificateSerialNumber(BigInteger.ONE)
                .setCertificateNotBefore(Date(now - 86_400_000L))
                .setCertificateNotAfter(Date(now + 30L * 365 * 86_400_000L))
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
        }
        return (ks.getKey(ALIAS, null) as PrivateKey) to (ks.getCertificate(ALIAS) as X509Certificate)
    }
}

/** Result of a PackageInstaller session; shows the confirm screen and reports the outcome. */
class InstallResultReceiver : BroadcastReceiver() {
    companion object { const val EXTRA_SILENT = "silent"; const val EXTRA_SELF = "self"; const val EXTRA_THEME = "theme" }

    override fun onReceive(context: Context, intent: Intent) {
        val silent = intent.getBooleanExtra(EXTRA_SILENT, false)
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_INTENT)) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // Activities can't be started from the background: ask via a notification instead.
                if (com.iconforge.app.AppState.foreground) context.startActivity(confirm)
                else com.iconforge.app.Notifications.packUpdate(context, "Your icon pack is ready",
                    "Tap to install it.", confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> {
                if (intent.getBooleanExtra(EXTRA_SELF, false)) return
                val theme = intent.getLongExtra(EXTRA_THEME, 0L)
                val app = context.applicationContext as com.iconforge.app.IconForgeApp
                val wait = goAsync()
                app.scope.launch {
                    try { if (theme != 0L) app.repo.markDelivered(theme) } finally { wait.finish() }
                    InstallEvents.installed(theme, steps = !silent)
                }
                InstallEvents.emit(if (silent) "Your icon pack is up to date" else "Icon pack installed")
                if (!com.iconforge.app.AppState.foreground && silent) {
                    com.iconforge.app.Notifications.packUpdate(context, "Icon pack updated", "Your home screen has the new icons.", null)
                }
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> InstallEvents.emit("Install cancelled")
            PackageInstaller.STATUS_FAILURE_CONFLICT -> InstallEvents.emit(
                "Couldn't update: an older copy signed with a different key is installed. Uninstall it, then install again.")
            PackageInstaller.STATUS_FAILURE_BLOCKED -> InstallEvents.emit("Install blocked by the phone. Allow Icon Mixer to install apps in Settings.")
            else -> InstallEvents.emit("Install failed (${status}): ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown error"}")
        }
    }
}

object InstallEvents {
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events: SharedFlow<String> = _events
    fun emit(msg: String) { _events.tryEmit(msg) }

    private val _count = MutableStateFlow(0)
    /** Goes up after every installed pack, so screens look again at what is on the phone. */
    val count: StateFlow<Int> = _count
    private val _steps = MutableStateFlow(0L)
    /** Theme whose pack was just installed by hand: its Export page shows how to switch it on. */
    val steps: StateFlow<Long> = _steps

    fun installed(themeId: Long, steps: Boolean) { if (steps) _steps.value = themeId; _count.value++ }
    fun stepsDone() { _steps.value = 0L }
}

/** What is being built, or was built last, per theme. Lives as long as the app, not one screen. */
data class PackBuild(
    val working: Boolean = false, val progress: Float = 0f, val text: String = "",
    /** The finished pack, ready to install, save or share. */
    val file: File? = null,
    val message: String? = null, val failed: Boolean = false,
)

object PackBuilds {
    private val _all = MutableStateFlow<Map<Long, PackBuild>>(emptyMap())
    val all: StateFlow<Map<Long, PackBuild>> = _all

    @Synchronized fun set(themeId: Long, change: (PackBuild) -> PackBuild) {
        _all.value = _all.value + (themeId to change(_all.value[themeId] ?: PackBuild()))
    }

    fun start(themeId: Long, text: String) = set(themeId) { it.copy(working = true, progress = 0f, text = text, file = null, message = null, failed = false) }
    fun progress(themeId: Long, p: Float, text: String) = set(themeId) { it.copy(working = true, progress = p, text = text) }
    fun say(themeId: Long, message: String, failed: Boolean = false) =
        set(themeId) { it.copy(working = false, message = message, failed = failed) }
}
