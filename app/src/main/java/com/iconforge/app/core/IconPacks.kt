package com.iconforge.app.core

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Process
import android.util.Xml
import androidx.core.content.pm.PackageInfoCompat
import com.iconforge.app.data.InstalledApp
import com.iconforge.app.export.ApkBuilder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser

/** Lists launchable apps through LauncherApps (what the home screen shows). */
class AppScanner(private val context: Context) {
    fun scan(): List<InstalledApp> {
        val la = context.getSystemService(LauncherApps::class.java)
        val now = System.currentTimeMillis()
        return la.getActivityList(null, Process.myUserHandle())
            .map {
                val cn = it.componentName
                val flags = it.applicationInfo.flags
                InstalledApp(
                    componentKey = key(cn.packageName, cn.className),
                    packageName = cn.packageName,
                    activityName = cn.className,
                    label = it.label?.toString()?.ifBlank { null } ?: cn.packageName,
                    isSystem = flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                    firstSeen = now,
                )
            }
            .distinctBy { it.componentKey }
    }

    companion object {
        fun key(pkg: String, cls: String) = "$pkg/$cls"
    }
}

/** Installed icon pack, as found by intent query (cheap). */
data class PackInfo(val packageName: String, val label: String, val versionCode: Long)

/** A fully parsed icon pack. */
class LoadedPack(
    val packageName: String,
    val label: String,
    val author: String,
    val versionCode: Long,
    val res: Resources,
    /** "pkg/cls" → drawable name. */
    val byComponent: Map<String, String>,
    /** pkg → drawable name (first component of that package). */
    val byPackage: Map<String, String>,
    /** Every usable drawable name, in the pack's own order. */
    val icons: List<String>,
    /** Style kit launchers use for unthemed apps: back plates, mask, overlay, icon scale. */
    val backs: List<String> = emptyList(),
    val mask: String? = null,
    val upon: String? = null,
    val scale: Float = 1f,
    /** "pkg/cls" → calendar prefix (icons <prefix>1 … <prefix>31). */
    val calendars: Map<String, String> = emptyMap(),
    /** Pack-defined groups (drawable.xml <category>), names already de-duplicated. */
    val categories: Map<String, List<String>> = emptyMap(),
    /** Any drawable name → the one name kept for its picture (packs list one picture under several names). */
    private val sameAs: Map<String, String> = emptyMap(),
) {
    /**
     * Prefix of a dated set (<prefix>1 … <prefix>31) that [name] belongs to, e.g.
     * "google_calendar_31" → "google_calendar_"; null when the pack has no full set for it.
     * Lets any app use a pack's calendar icons, not only the app the pack made them for.
     */
    fun dateSetOf(name: String?): String? {
        if (name == null) return null
        val names = listOf(name) + sameAs.filterValues { it == name }.keys      // any alias may carry the number
        for (n in names) {
            val m = Regex("""^(.*?\D)(\d{1,2})$""").find(n) ?: continue
            val prefix = m.groupValues[1]
            if ((1..31).all { drawableId(prefix + it) != 0 }) return prefix
        }
        // The pack's own calendar declaration whose set contains this icon.
        return calendars.values.firstOrNull { p -> (1..31).any { canonical(p + it) == canonical(name) } }
    }

    /** The name [icons] uses for this drawable's picture, so one picture is copied once. */
    fun canonical(name: String): String = sameAs[name] ?: name

    /** One icon, ready to search and sort. */
    class Entry(val name: String, val pretty: String, val squash: String)

    /** Every icon A-Z by readable name (built once, off the main thread). */
    val entries: List<Entry> by lazy {
        icons.map { n -> IconNames.pretty(n).lowercase().let { Entry(n, it, IconNames.squash(n)) } }.sortedBy { it.pretty }
    }

    /** Icons matching [query] (all when blank), best match first, then A-Z. [category]: only that group. */
    fun search(query: String, category: String? = null): List<String> {
        val only = category?.let { categories[it]?.toHashSet() }
        val base = if (only == null) entries else entries.filter { it.name in only }
        return IconSearch.rank(query, base)
    }

    val hasStyle get() = backs.isNotEmpty() || mask != null || upon != null

    private val ids = ConcurrentHashMap<String, Int>()

    @SuppressLint("DiscouragedApi")
    fun drawableId(name: String): Int = ids.getOrPut(name) {
        res.getIdentifier(name, "drawable", packageName).takeIf { it != 0 }
            ?: res.getIdentifier(name, "mipmap", packageName)
    }

    /** Pack's icon for an activity: exact component first, then any activity of the same app. */
    fun match(packageName: String, activityName: String): String? =
        (byComponent[AppScanner.key(packageName, activityName)] ?: byPackage[packageName])
            ?.takeIf { drawableId(it) != 0 }
}

/** Finds and parses installed icon packs. Parsed packs are cached per version. */
class IconPacks(private val context: Context) {
    private val pm = context.packageManager
    private val cache = ConcurrentHashMap<String, LoadedPack>()
    private val resources = ConcurrentHashMap<String, Resources>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    fun detect(): List<PackInfo> {
        val found = LinkedHashMap<String, PackInfo>()
        val intents = ApkBuilder.PACK_ACTIONS.map { Intent(it) } + listOf(
            Intent(Intent.ACTION_MAIN).addCategory("com.anddoes.launcher.THEME"),
            Intent(Intent.ACTION_MAIN).addCategory("com.teslacoilsw.launcher.THEME"),
        )
        for (intent in intents) {
            val list = try { pm.queryIntentActivities(intent, PackageManager.GET_META_DATA) } catch (_: Exception) { emptyList() }
            for (ri in list) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == context.packageName || pkg in found) continue
                val info = try { pm.getPackageInfo(pkg, 0) } catch (_: Exception) { continue }
                val label = info.applicationInfo?.loadLabel(pm)?.toString() ?: pkg
                found[pkg] = PackInfo(pkg, label, PackageInfoCompat.getLongVersionCode(info))
            }
        }
        return found.values.sortedBy { it.label.lowercase() }
    }

    private val modeRes = ConcurrentHashMap<String, Resources>()

    /** Pack resources in light ([night] = false) or dark (true) mode; null = the phone's current mode. */
    fun resourcesFor(pkg: String, night: Boolean?): Resources? {
        if (night == null) return resourcesFor(pkg)
        val key = "$pkg#$night"
        modeRes[key]?.let { return it }
        return runCatching {
            val conf = android.content.res.Configuration(context.resources.configuration)
            val mask = android.content.res.Configuration.UI_MODE_NIGHT_MASK
            conf.uiMode = (conf.uiMode and mask.inv()) or
                (if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO)
            context.createPackageContext(pkg, 0).createConfigurationContext(conf).resources
        }.getOrNull()?.also { modeRes[key] = it }
    }

    fun resourcesFor(pkg: String): Resources? = resources[pkg] ?: try {
        pm.getResourcesForApplication(pkg).also { resources[pkg] = it }
    } catch (_: Exception) { null }

    fun cached(pkg: String): LoadedPack? = cache[pkg]

    fun isInstalled(pkg: String): Boolean = try { pm.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }

    /** The pack was updated or removed: read it again, never mix its old ids with the new file. */
    fun forget(pkg: String) {
        cache.remove(pkg); resources.remove(pkg); modeRes.remove("$pkg#true"); modeRes.remove("$pkg#false")
    }

    /** Dark mode or wallpaper colours changed: take fresh resources. */
    fun forgetResources() { resources.clear(); modeRes.clear() }

    suspend fun load(pkg: String): LoadedPack? = withContext(Dispatchers.IO) {
        locks.getOrPut(pkg) { Mutex() }.withLock {
            val version = try { PackageInfoCompat.getLongVersionCode(pm.getPackageInfo(pkg, 0)) } catch (_: Exception) {
                cache.remove(pkg); resources.remove(pkg); return@withLock null
            }
            cache[pkg]?.takeIf { it.versionCode == version }?.let { return@withLock it }
            resources.remove(pkg); modeRes.remove("$pkg#true"); modeRes.remove("$pkg#false")
            parse(pkg, version)?.also { cache[pkg] = it }
        }
    }

    @SuppressLint("DiscouragedApi")
    private fun parse(pkg: String, version: Long): LoadedPack? {
        val res = resourcesFor(pkg) ?: return null
        val label = try { pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString() } catch (_: Exception) { pkg }

        val byComponent = LinkedHashMap<String, String>()
        val byPackage = LinkedHashMap<String, String>()
        val order = LinkedHashSet<String>()
        val componentRe = Regex("""ComponentInfo\{([^/}]+)/([^}]+)\}""")
        val backs = ArrayList<String>(); var mask: String? = null; var upon: String? = null; var scale = 1f
        val calendars = LinkedHashMap<String, String>()
        fun imgs(p: XmlPullParser) = (0 until p.attributeCount).filter { p.getAttributeName(it).startsWith("img") }
            .mapNotNull { p.getAttributeValue(it)?.trim()?.ifEmpty { null } }
        readXml(res, pkg, "appfilter") { p ->
            when (p.name) {
                "iconback" -> backs += imgs(p)
                "iconmask" -> mask = imgs(p).firstOrNull()
                "iconupon" -> upon = imgs(p).firstOrNull()
                "scale" -> p.getAttributeValue(null, "factor")?.toFloatOrNull()?.takeIf { it in 0.2f..1.5f }?.let { scale = it }
                "calendar" -> {
                    val m = componentRe.find(p.getAttributeValue(null, "component") ?: "")
                    val prefix = p.getAttributeValue(null, "prefix")
                    if (m != null && !prefix.isNullOrBlank()) {
                        var cls = m.groupValues[2].trim(); val app = m.groupValues[1].trim()
                        if (cls.startsWith(".")) cls = app + cls
                        calendars[AppScanner.key(app, cls)] = prefix.trim()
                    }
                }
            }
            if (p.name == "item") {
                val comp = p.getAttributeValue(null, "component") ?: return@readXml
                val drawable = p.getAttributeValue(null, "drawable")?.trim()?.ifEmpty { null } ?: return@readXml
                val m = componentRe.find(comp) ?: return@readXml
                val app = m.groupValues[1].trim()
                var cls = m.groupValues[2].trim()
                if (cls.startsWith(".")) cls = app + cls
                byComponent.putIfAbsent(AppScanner.key(app, cls), drawable)
                byPackage.putIfAbsent(app, drawable)
                order += drawable
            }
        }
        val cats = LinkedHashMap<String, MutableList<String>>()
        var cat: String? = null
        readXml(res, pkg, "drawable") { p ->
            when (p.name) {
                "category" -> cat = p.getAttributeValue(null, "title")?.trim()?.ifEmpty { null }
                "item" -> p.getAttributeValue(null, "drawable")?.trim()?.ifEmpty { null }?.let { d ->
                    order += d
                    cat?.let { c -> cats.getOrPut(c) { ArrayList() } += d }
                }
            }
        }

        val pack = LoadedPack(pkg, label, findAuthor(res, pkg), version, res, byComponent, byPackage, emptyList())
        // Many packs list one picture under several names (short + full package name).
        // Group names by the file they resolve to and keep the most readable one.
        val tv = android.util.TypedValue()
        val keepFor = LinkedHashMap<String, String>()          // file → shown name
        val canonical = HashMap<String, String>()              // any name → shown name
        for (n in order) {
            val id = pack.drawableId(n)
            if (id == 0) continue
            val file = runCatching { res.getValue(id, tv, true); tv.string?.toString() }.getOrNull() ?: "id:$id"
            val cur = keepFor[file]
            if (cur == null || IconNames.better(n, cur)) keepFor[file] = n
            canonical[n] = file
        }
        val icons = keepFor.values.toList()
        val categories = cats.mapValues { (_, names) -> names.mapNotNull { canonical[it]?.let(keepFor::get) }.distinct() }
            .filterValues { it.isNotEmpty() }
        fun ok(n: String?) = n?.takeIf { pack.drawableId(it) != 0 }
        return LoadedPack(
            pkg, label, pack.author, version, res, byComponent, byPackage, icons,
            backs = backs.mapNotNull(::ok), mask = ok(mask), upon = ok(upon), scale = scale,
            calendars = calendars.filterValues { pack.drawableId(it + "1") != 0 },
            categories = if (categories.size > 1) categories else emptyMap(),
            sameAs = canonical.mapNotNull { (n, file) -> keepFor[file]?.takeIf { it != n }?.let { n to it } }.toMap(),
        )
    }

    @SuppressLint("DiscouragedApi")
    private fun findAuthor(res: Resources, pkg: String): String {
        val names = listOf(
            "developer_name", "dev_name", "author", "iconpack_author", "app_author", "theme_author",
            "about_dev_name", "dashboard_author", "designer_name", "config_author",
        )
        for (n in names) {
            val id = res.getIdentifier(n, "string", pkg)
            if (id != 0) runCatching { res.getString(id) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() && it.length < 60 }
                ?.let { return it }
        }
        return ""
    }

    /** Reads res/xml/<name>.xml, falling back to assets/<name>.xml. */
    @SuppressLint("DiscouragedApi")
    private fun readXml(res: Resources, pkg: String, name: String, onStart: (XmlPullParser) -> Unit) {
        val id = res.getIdentifier(name, "xml", pkg)
        try {
            if (id != 0) {
                res.getXml(id).useParser { walk(it, onStart) }
                return
            }
            res.assets.open("$name.xml").use { stream ->
                val p = Xml.newPullParser()
                p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                p.setInput(stream, null)
                walk(p, onStart)
            }
        } catch (_: Exception) {
            // Missing or malformed file: keep whatever was read.
        }
    }

    private fun walk(p: XmlPullParser, onStart: (XmlPullParser) -> Unit) {
        var e = p.eventType
        while (e != XmlPullParser.END_DOCUMENT) {
            if (e == XmlPullParser.START_TAG) onStart(p)
            e = p.next()
        }
    }
}

private inline fun <T> android.content.res.XmlResourceParser.useParser(block: (android.content.res.XmlResourceParser) -> T): T =
    try { block(this) } finally { close() }

/** Readable names for pack drawables. */
object IconNames {
    private val prefixes = setOf("com", "org", "net", "in", "io", "app", "co", "de", "me", "tv", "ru", "cn", "jp", "br", "uk", "android")

    /** Looks like an Android package written as a resource name, e.g. com_whatsapp_w4b. */
    fun packageLike(n: String) = n.substringBefore('_') in prefixes && n.count { it == '_' } >= 1

    /** "com_aapdfhd_pdf_reader" → "aapdfhd pdf reader"; "pdf_extra" → "pdf extra". */
    fun pretty(n: String): String {
        val parts = n.split('_').filter { it.isNotEmpty() }
        val trimmed = if (packageLike(n)) parts.dropWhile { it in prefixes }.ifEmpty { parts } else parts
        return trimmed.joinToString(" ")
    }

    /** Prefer the short, human name over the package-style alias of the same picture. */
    fun better(a: String, b: String): Boolean {
        val pa = packageLike(a); val pb = packageLike(b)
        return if (pa != pb) !pa else a.length < b.length
    }

    /** For matching: lower case, no separators. */
    fun squash(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
}

/** Search inside a pack: exact name, then start of the name, start of a word, anywhere. */
object IconSearch {
    fun rank(query: String, entries: List<LoadedPack.Entry>): List<String> {
        val q = IconNames.squash(query)
        if (q.isEmpty()) return entries.map { it.name }
        val groups = List(4) { ArrayList<String>() }          // [entries] are A-Z already, so each group stays A-Z
        for (e in entries) {
            val short = IconNames.squash(e.pretty)
            val g = when {
                short == q || e.squash == q -> 0
                short.startsWith(q) -> 1
                e.pretty.split(' ').any { it.startsWith(q) } -> 2
                short.contains(q) || e.squash.contains(q) -> 3
                else -> continue
            }
            groups[g] += e.name
        }
        return groups.flatten()
    }
}

/** Name-similarity suggestions: which icons in a pack probably fit an app. */
object Suggest {
    private val stop = setOf(
        "com", "org", "net", "www", "android", "app", "apps", "mobile", "the", "and", "for",
        "lite", "pro", "free", "inc", "ltd", "activity", "main", "launcher", "client",
    )

    /** Makers' names: they say who made the app, not which app it is. */
    private val makers = setOf(
        "google", "microsoft", "samsung", "amazon", "meta", "facebook", "adobe", "apple", "oneplus", "oppo", "oplus", "coloros",
        "xiaomi", "miui", "huawei", "sony", "motorola", "asus", "jio", "tata", "yahoo", "yandex", "zoho",
    )

    /** Words that only say which version of an icon this is. */
    private val variants = setOf("alt", "new", "old", "icon", "logo", "dark", "light", "round")

    /** An icon that may fit; [confident]: the name you see on the home screen matches it. */
    data class Hit(val name: String, val score: Int, val confident: Boolean)

    private fun words(s: String) = s.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotEmpty() }

    /** The app's own words: "Zomato: Food Delivery" is Zomato. */
    private fun nameWords(label: String): List<String> {
        val short = label.split(":", " - ", " | ", " \u2013 ", "(").first()
        val all = words(short).distinct()
        return all.filter { it.length >= 2 && it !in stop }.ifEmpty { all }
    }

    fun rank(label: String, packageName: String, icons: List<String>, limit: Int = 30): List<String> =
        rankScored(label, packageName, icons, limit).map { it.name }

    /**
     * Icons whose name fits the app, best first. The name you see decides. The hidden package name
     * only helps to order icons and never makes one [Hit.confident]: it often holds the maker's
     * name (Threads is "com.instagram.…").
     */
    fun rankScored(label: String, packageName: String, icons: List<String>, limit: Int = 30): List<Hit> {
        val name = nameWords(label)
        val own = name.filter { it !in makers }.ifEmpty { name }         // an app called just "Facebook" is its maker
        val pkg = packageName.lowercase().split('.', '_').filter { it.length >= 3 && it !in stop && it !in makers && it !in name }.distinct()
        val joined = IconNames.squash(label); val joinedOwn = own.joinToString("")
        if (own.isEmpty() && pkg.isEmpty()) return emptyList()
        return icons.asSequence().mapNotNull { icon ->
            val parts = icon.lowercase().split('_').filter { it.isNotEmpty() }
            val flat = parts.joinToString("")
            val short = IconNames.squash(IconNames.pretty(icon))
            val exact = joined.length >= 2 && (short == joined || flat == joined || (joinedOwn.length >= 3 && short == joinedOwn))
            var score = if (exact) 40 else 0
            var matched = 0
            for (w in own) when {
                w in parts -> { score += 10; matched++ }
                w.length >= 4 && flat.contains(w) -> score += 4
            }
            if (score == 0 && pkg.none { it in parts }) return@mapNotNull null
            score += name.count { it in makers && it in parts } * 2
            score += pkg.count { it in parts }.coerceAtMost(3)
            // Words of the icon that are not the app's: "microsoft_word" is not Microsoft Teams.
            val extra = if (exact) 0 else IconNames.pretty(icon).split(' ')
                .count { p -> p !in name && p !in makers && p !in pkg && p !in stop && p !in variants && p.toIntOrNull() == null }
            score = (score - extra * 2).coerceAtLeast(1)
            Hit(icon, score, exact || (own.isNotEmpty() && matched == own.size && extra <= 1))
        }.sortedWith(compareByDescending<Hit> { it.confident }.thenByDescending { it.score }.thenBy { it.name.length }).take(limit).toList()
    }
}
