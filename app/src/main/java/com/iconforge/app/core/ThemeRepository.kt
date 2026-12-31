package com.iconforge.app.core

import android.content.Context
import com.iconforge.app.data.AppDatabase
import com.iconforge.app.data.IconPackEntity
import com.iconforge.app.data.InstalledApp
import com.iconforge.app.data.MappingEntity
import com.iconforge.app.data.Settings
import com.iconforge.app.data.Source
import com.iconforge.app.data.ThemeEntity
import com.iconforge.app.data.isGone
import com.iconforge.app.data.isOwn
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class Coverage(val total: Int, val themed: Int) {
    val missing get() = total - themed
    val percent get() = if (total == 0) 0 else (themed * 100f / total).toInt()
    val fraction get() = if (total == 0) 0f else themed.toFloat() / total
}

data class SyncResult(
    val newApps: List<InstalledApp>, val stillMissing: List<InstalledApp>, val removed: Int,
    /** New apps that got an icon in the active theme (reason to update the installed pack). */
    val activeThemedNew: Int = 0,
)

/** All theme / mapping changes go through here so they can be undone. */
class ThemeRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val packs: IconPacks,
    private val scanner: AppScanner,
    private val settings: Settings,
) {
    private class UndoStep(
        val themeId: Long, val label: String, val before: List<MappingEntity>, val affected: Set<String>,
        /** The theme's pack before the change, when the change may have moved it. */
        val base: Pair<String?, Boolean>?,
    )

    private val undoStack = ArrayDeque<UndoStep>()
    private val _undoLabels = MutableStateFlow<Map<Long, String>>(emptyMap())
    /** Theme id → the change Undo would revert in that theme. */
    val undoLabels: StateFlow<Map<Long, String>> = _undoLabels

    data class Undoable(val themeId: Long, val text: String)

    private val _undoable = kotlinx.coroutines.flow.MutableSharedFlow<Undoable>(extraBufferCapacity = 4)
    /** For an "Undo" snackbar, sent after a hand-made icon change. */
    val undoable: kotlinx.coroutines.flow.SharedFlow<Undoable> = _undoable
    private val syncLock = Mutex()

    val customDir: File get() = File(context.filesDir, "custom").apply { mkdirs() }

    // ------------------------------------------------------------ themes

    suspend fun createTheme(name: String, basePack: String?): Long {
        val now = System.currentTimeMillis()
        val id = db.themes().insert(
            ThemeEntity(name = name, createdAt = now, updatedAt = now, basePack = basePack, packSuffix = newSuffix()),
        )
        if (basePack != null) autoMatchInternal(id, basePack, onlyMissing = false, overwriteManual = false, keys = null)
        refreshStats(id)
        if (settings.activeTheme.value == 0L || db.themes().get(settings.activeTheme.value) == null) settings.setActiveTheme(id)
        return id
    }

    suspend fun rename(id: Long, name: String) {
        val t = db.themes().get(id) ?: return
        db.themes().update(t.copy(name = name.trim().ifEmpty { t.name }, updatedAt = System.currentTimeMillis()))
    }

    /** Points the theme at an existing pack package (com.iconforge.pack.<suffix>) so exports update it. */
    suspend fun setPackSuffix(id: Long, suffix: String) {
        val t = db.themes().get(id) ?: return
        if (t.packSuffix != suffix && db.themes().all().none { it.id != id && it.packSuffix == suffix }) {
            db.themes().update(t.copy(packSuffix = suffix))
        }
    }

    /** [pinned]: chosen by the user, so it stays even when most icons come from another pack. */
    suspend fun setBasePack(id: Long, pack: String?, pinned: Boolean = true) = db.themes().setBase(id, pack, pinned && pack != null)

    /** Changes one or more of a theme's look and export options. */
    suspend fun setOptions(id: Long, change: (ThemeEntity) -> ThemeEntity) {
        val t = db.themes().get(id) ?: return
        val n = change(t)
        if (n != t) db.themes().update(n.copy(updatedAt = System.currentTimeMillis()))
    }

    suspend fun duplicate(id: Long): Long? {
        val t = db.themes().get(id) ?: return null
        val now = System.currentTimeMillis()
        val newId = db.themes().insert(
            t.copy(id = 0, name = "${t.name} (copy)", createdAt = now, updatedAt = now, packSuffix = newSuffix(),
                lastExportedAt = 0, exportCount = 0),
        )
        db.mappings().put(db.mappings().forTheme(id).map { it.copy(themeId = newId) })
        refreshStats(newId)
        return newId
    }

    /** A deleted theme, kept in memory so the delete can be undone. */
    class DeletedTheme(val theme: ThemeEntity, val mappings: List<MappingEntity>, val wasActive: Boolean)

    /** Deletes the theme but keeps its images until [purgeImages]; returns what [restore] needs. */
    suspend fun delete(id: Long): DeletedTheme? {
        val t = db.themes().get(id) ?: return null
        val gone = DeletedTheme(t, db.mappings().forTheme(id), settings.activeTheme.value == id)
        db.mappings().deleteTheme(id)
        db.themes().delete(id)
        synchronized(undoStack) { undoStack.removeAll { it.themeId == id } }; publishUndo()
        if (gone.wasActive) settings.setActiveTheme(db.themes().all().maxByOrNull { it.updatedAt }?.id ?: 0L)
        return gone
    }

    /** Puts a deleted theme back exactly as it was (same id, icons and pack name). */
    suspend fun restore(d: DeletedTheme) {
        if (db.themes().get(d.theme.id) != null) return
        db.themes().insert(d.theme)
        db.mappings().put(d.mappings)
        if (d.wasActive) settings.setActiveTheme(d.theme.id)
    }

    /** Removes a deleted theme's own images that no other theme uses (once Undo is gone). */
    suspend fun purgeImages(d: DeletedTheme) {
        if (db.themes().get(d.theme.id) != null) return
        val mine = d.mappings.mapNotNull { it.customPath }.toSet()
        val used = db.themes().all().flatMap { t -> db.mappings().forTheme(t.id).mapNotNull { it.customPath } }.toSet()
        (mine - used).forEach { File(it).delete() }
    }

    /** A pack was built (counts up its version). */
    suspend fun markBuilt(id: Long) = db.themes().countBuild(id)

    /** The built pack reached its place: installed, or saved as a file. */
    suspend fun markDelivered(id: Long) = db.themes().setExported(id, System.currentTimeMillis())

    private fun newSuffix(): String {
        val chars = "abcdefghijklmnopqrstuvwxyz"
        return "t" + (1..9).map { chars.random() }.joinToString("")
    }

    // ------------------------------------------------------------ mapping edits (undoable)

    private suspend fun change(themeId: Long, keys: Collection<String>?, label: String, announce: String? = null,
                               movesBase: Boolean = false, block: suspend () -> Unit) {
        val base = if (movesBase) db.themes().get(themeId)?.let { it.basePack to it.basePinned } else null
        val before = if (keys == null) db.mappings().forTheme(themeId) else db.mappings().get(themeId, keys.toList())
        block()
        val after = if (keys == null) db.mappings().forTheme(themeId) else db.mappings().get(themeId, keys.toList())
        val moved = base != null && db.themes().get(themeId)?.let { it.basePack to it.basePinned } != base
        if (moved || before.toSet() != after.toSet()) {
            val affected = (keys?.toSet() ?: emptySet()) + before.map { it.componentKey } + after.map { it.componentKey }
            synchronized(undoStack) {
                undoStack.addLast(UndoStep(themeId, label, before, affected, base))
                while (undoStack.size > 50) undoStack.removeFirst()
            }
            publishUndo()
            announce?.let { _undoable.tryEmit(Undoable(themeId, it)) }
        }
        touch(themeId)
    }

    private fun publishUndo() {
        _undoLabels.value = synchronized(undoStack) { undoStack.associate { it.themeId to it.label } }   // the last one per theme wins
    }

    /** Takes back the last change made in this theme. */
    suspend fun undo(themeId: Long): String? {
        val step = synchronized(undoStack) {
            undoStack.lastOrNull { it.themeId == themeId }?.also { undoStack.remove(it) }
        } ?: return null
        db.mappings().replace(step.themeId, step.affected.toList(), step.before)
        step.base?.let { (pack, pinned) -> db.themes().setBase(themeId, pack, pinned) }
        publishUndo()
        touch(step.themeId)
        return step.label
    }

    /** Manually assign one icon to apps. */
    suspend fun assign(themeId: Long, apps: List<InstalledApp>, source: String, pack: String? = null,
                       drawable: String? = null, customPath: String? = null) {
        val label = if (apps.size == 1) "Icon for ${apps[0].label}" else "Icon for ${apps.size} apps"
        val dated = source == Source.PACK && pack != null && packs.load(pack)?.dateSetOf(drawable) != null
        val said = (if (apps.size == 1) "Icon changed for ${apps[0].label}" else "Icon changed for ${apps.size} apps") +
            if (dated) " · shows today's date" else ""
        change(themeId, apps.map { it.componentKey }, label, announce = said) {
            db.mappings().put(apps.map {
                MappingEntity(themeId, it.componentKey, it.packageName, source, pack, drawable, customPath, isManual = true)
            })
            db.apps().clearNew(apps.map { it.componentKey })
        }
    }

    /** Remove the assignment, so the apps show up as missing. */
    suspend fun clear(themeId: Long, keys: List<String>) =
        change(themeId, keys, "Removed ${keys.size} icon(s)",
            announce = if (keys.size == 1) "Icon removed" else "${keys.size} icons removed") { db.mappings().delete(themeId, keys) }

    /** Back to what the theme's base pack gives (or nothing). */
    suspend fun resetApps(themeId: Long, keys: List<String>) {
        val base = themePack(themeId)
        change(themeId, keys, "Reset ${keys.size} app(s)",
            announce = if (keys.size == 1) "Icon reset" else "${keys.size} icons reset") {
            db.mappings().delete(themeId, keys)
            if (base != null) autoMatchInternal(themeId, base, onlyMissing = true, overwriteManual = false, keys = keys)
        }
    }

    suspend fun resetTheme(themeId: Long) {
        val base = themePack(themeId)
        change(themeId, null, "Reset theme") {
            db.mappings().deleteTheme(themeId)
            if (base != null) autoMatchInternal(themeId, base, onlyMissing = false, overwriteManual = false, keys = null)
        }
    }

    /**
     * Assigns a pack's matching icons.
     * onlyMissing: fill apps without an icon. Otherwise replace auto-assigned icons too
     * (and manual ones when [overwriteManual], used for explicit bulk edits).
     * Returns how many apps got an icon.
     */
    suspend fun autoMatch(themeId: Long, pack: String, onlyMissing: Boolean, overwriteManual: Boolean = false,
                          keys: List<String>? = null): Int {
        var n = 0
        val label = (packs.cached(pack)?.label ?: "pack").let { if (onlyMissing) "Filled from $it" else "Applied $it" }
        change(themeId, keys, label) { n = autoMatchInternal(themeId, pack, onlyMissing, overwriteManual, keys) }
        return n
    }

    /** Replaces the theme's automatic icons with this pack's, and makes it the theme's pack. */
    suspend fun applyPack(themeId: Long, pack: String): Int {
        var n = 0
        change(themeId, null, "Applied ${packs.cached(pack)?.label ?: "pack"}", movesBase = true) {
            n = autoMatchInternal(themeId, pack, onlyMissing = false, overwriteManual = false, keys = null)
            setBasePack(themeId, pack)
        }
        return n
    }

    private suspend fun autoMatchInternal(themeId: Long, packPkg: String, onlyMissing: Boolean,
                                          overwriteManual: Boolean, keys: Collection<String>?): Int {
        val pack = packs.load(packPkg) ?: return 0
        val apps = db.apps().all().let { all -> if (keys == null) all else keys.toSet().let { k -> all.filter { it.componentKey in k } } }
        val existing = usable(themeId).associateBy { it.componentKey }
        val manual = keys != null && overwriteManual
        val out = ArrayList<MappingEntity>()
        for (app in apps) {
            val cur = existing[app.componentKey]
            if (cur != null && (onlyMissing || (cur.isManual && !overwriteManual))) continue
            val drawable = pack.match(app.packageName, app.activityName) ?: continue
            out += MappingEntity(themeId, app.componentKey, app.packageName, Source.PACK, packPkg, drawable, null, isManual = manual)
        }
        db.mappings().put(out)
        return out.size
    }

    data class FillResult(val matched: Int, val guessed: Int, val generated: Int) {
        val total get() = matched + guessed + generated
    }

    /** The pack a theme is built on: the one the user picked, else the pack most of its icons come from. */
    suspend fun themePack(themeId: Long): String? {
        val t = db.themes().get(themeId) ?: return null
        if (t.basePinned && t.basePack != null && packs.isInstalled(t.basePack)) return t.basePack
        return dominantPack(themeId) ?: t.basePack
    }

    /** The theme's icons that can still be drawn (icons of an uninstalled pack count as missing). */
    private suspend fun usable(themeId: Long): List<MappingEntity> {
        val all = db.mappings().forTheme(themeId)
        val here = all.mapNotNull { it.iconPack }.distinct().filter { packs.isInstalled(it) }.toSet()
        return all.filterNot { it.isGone(here) }
    }

    /** Apps whose icon came from a pack that is no longer on the phone. */
    suspend fun goneKeys(themeId: Long): List<String> {
        val ok = usable(themeId).map { it.componentKey }.toSet()
        val apps = db.apps().all().map { it.componentKey }.toSet()
        return db.mappings().forTheme(themeId).map { it.componentKey }.filter { it !in ok && it in apps }
    }

    /** Lets go of icons whose pack is gone, so an update of the installed pack is no longer held back. */
    suspend fun dropGone(themeId: Long) {
        val keys = goneKeys(themeId)
        if (keys.isNotEmpty()) change(themeId, keys, "Removed ${keys.size} icon(s)") { db.mappings().delete(themeId, keys) }
    }

    /** Themes that use a pack, with how many of this phone's apps get their icon from it. */
    suspend fun packUsage(pack: String): List<Pair<ThemeEntity, Int>> {
        val apps = db.apps().all().map { it.componentKey }.toSet()
        return db.themes().all().map { t ->
            t to db.mappings().forTheme(t.id).count { it.iconPack == pack && it.source == Source.PACK && it.componentKey in apps }
        }.filter { it.second > 0 }
    }

    /**
     * Before a pack is uninstalled: keeps copies of its icons as pictures in every theme that uses
     * them. [draw] gives the picture. Returns how many icons were kept.
     */
    suspend fun keepCopies(pack: String, draw: suspend (ThemeEntity, IconSrc) -> android.graphics.Bitmap?): Int {
        packs.load(pack) ?: return 0
        val apps = db.apps().all().associateBy { it.componentKey }
        var kept = 0
        for (t in db.themes().all()) {
            val mine = db.mappings().forTheme(t.id).filter { it.iconPack == pack && it.source == Source.PACK && it.componentKey in apps }
            if (mine.isEmpty()) continue
            val dir = File(customDir, "t${t.id}").apply { mkdirs() }
            val files = HashMap<String, String>()          // one file per picture
            val stamp = System.currentTimeMillis()
            val out = mine.mapNotNull { m ->
                val name = m.iconResource ?: return@mapNotNull null
                val path = files[name] ?: draw(t, IconSrc.Pack(pack, name))?.let { b ->
                    val f = File(dir, "keep_${stamp}_${files.size}.png")
                    f.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    f.path.also { files[name] = it }
                } ?: return@mapNotNull null
                m.copy(source = Source.CUSTOM, customPath = path)
            }
            change(t.id, out.map { it.componentKey }, "Kept ${out.size} icon(s) as pictures") { db.mappings().put(out) }
            kept += out.size
        }
        return kept
    }

    /** Apps this theme's pack can now give an icon: missing ones, and guesses nobody has kept yet. */
    private suspend fun offerKeys(themeId: Long): List<String> {
        val pack = themePack(themeId)?.let { packs.load(it) } ?: return emptyList()
        val have = usable(themeId).associateBy { it.componentKey }
        return db.apps().all().filter { app ->
            val m = have[app.componentKey]
            (m == null || m.isGuess) && pack.match(app.packageName, app.activityName)?.let { it != m?.iconResource } == true
        }.map { it.componentKey }
    }

    suspend fun packOffer(themeId: Long): Int = offerKeys(themeId).size

    /** Takes the icons counted by [packOffer]. */
    suspend fun addOffered(themeId: Long): Int {
        val pack = themePack(themeId) ?: return 0
        return autoMatch(themeId, pack, onlyMissing = false, keys = offerKeys(themeId))
    }

    /** Deletes pictures no theme uses any more (at start, when nothing can be undone). */
    suspend fun purgeUnusedImages() {
        val used = db.mappings().customPaths().map { File(it).name }.toSet()
        val old = System.currentTimeMillis() - 86_400_000L
        customDir.walkBottomUp().filter { it.isFile && it.name !in used && it.lastModified() < old }.forEach { it.delete() }
    }

    /** The pack at least half of the theme's pack icons come from (null if none dominates). */
    private suspend fun dominantPack(themeId: Long): String? {
        val counts = usable(themeId).filter { it.source == Source.PACK }
            .mapNotNull { it.iconPack }.groupingBy { it }.eachCount()
        val total = counts.values.sum()
        val top = counts.maxByOrNull { it.value } ?: return null
        return top.key.takeIf { total >= 3 && top.value * 2 >= total }
    }

    /**
     * Unless the user picked it, keeps the stored base pack equal to the pack the theme is really
     * made of, so everything that uses it (default tab in the picker, "whole base pack", reset, new
     * apps) picks the right one.
     */
    private suspend fun syncBasePack(t: ThemeEntity) {
        if (t.basePinned) return
        val d = dominantPack(t.id) ?: return
        if (d != t.basePack) db.themes().setBase(t.id, d, false)
    }

    /**
     * One tap towards 100%, keeping the theme's look: by default only the theme's own pack is
     * used. For apps without an icon, in this order
     *  1. icons the pack(s) made for exactly that app,
     *  2. best name guesses (whole-word matches) — marked "to review",
     *  3. the app's own icon redrawn in the theme pack's style — marked "to review".
     * [otherPacks] lets steps 1–2 also use the other installed packs (mixes styles).
     */
    suspend fun smartFill(themeId: Long, guesses: Boolean, generate: Boolean, otherPacks: Boolean): FillResult {
        var r = FillResult(0, 0, 0)
        val own = themePack(themeId)
        change(themeId, null, "Auto-fill") {
            val others = if (otherPacks) db.packs().all().filterNot { it.isOwn }.sortedByDescending { it.mappedComponents }.map { it.packageName } else emptyList()
            val order = (listOfNotNull(own) + others).distinct()
            suspend fun missing(existing: Set<String>) = db.apps().all().filter { it.componentKey !in existing }
            var matched = 0; var guessed = 0; var generated = 0
            for (p in order) {
                matched += autoMatchInternal(themeId, p, onlyMissing = true, overwriteManual = false, keys = null)
            }
            if (guesses) {
                val now = usable(themeId)
                val loaded = order.mapNotNull { packs.load(it) }
                fun picture(p: LoadedPack, name: String) = "${p.packageName}:${p.canonical(name)}"
                // Which app has which picture: two different apps never get the same one by a guess.
                val owner = HashMap<String, String>()
                now.forEach { m -> if (m.source == Source.PACK && m.iconPack != null && m.iconResource != null)
                    owner.putIfAbsent(packs.cached(m.iconPack)?.let { picture(it, m.iconResource) } ?: "${m.iconPack}:${m.iconResource}", m.packageName) }
                class Fit(val app: InstalledApp, val pack: LoadedPack, val hit: Suggest.Hit)
                val fits = missing(now.map { it.componentKey }.toSet()).flatMap { app ->
                    loaded.flatMap { p ->
                        Suggest.rankScored(app.label, app.packageName, p.icons, 5).filter { it.confident }.map { Fit(app, p, it) }
                    }
                }.sortedByDescending { it.hit.score }
                val out = LinkedHashMap<String, MappingEntity>()
                for (f in fits) {
                    if (f.app.componentKey in out) continue
                    val pic = picture(f.pack, f.hit.name)
                    if (owner.getOrPut(pic) { f.app.packageName } != f.app.packageName) continue
                    out[f.app.componentKey] = MappingEntity(themeId, f.app.componentKey, f.app.packageName, Source.PACK,
                        f.pack.packageName, f.hit.name, null, isManual = false, isGuess = true)
                }
                db.mappings().put(out.values.toList()); guessed = out.size
            }
            if (generate) {
                // Always the theme's own pack (no style kit → the app icon in the theme's shape).
                val stylePack = own
                if (stylePack != null) {
                    val have = usable(themeId).map { it.componentKey }.toSet()
                    val out = missing(have).map {
                        MappingEntity(themeId, it.componentKey, it.packageName, Source.GENERATED, stylePack, null, null,
                            isManual = false, isGuess = true)
                    }
                    db.mappings().put(out); generated = out.size
                }
            }
            r = FillResult(matched, guessed, generated)
        }
        return r
    }

    /** Redraw the apps' own icons in a pack's style. */
    suspend fun generate(themeId: Long, apps: List<InstalledApp>, stylePack: String) =
        change(themeId, apps.map { it.componentKey }, "Generated ${apps.size} icon(s)",
            announce = if (apps.size == 1) "Icon generated" else "${apps.size} icons generated") {
            db.mappings().put(apps.map {
                MappingEntity(themeId, it.componentKey, it.packageName, Source.GENERATED, stylePack, null, null, isManual = true)
            })
        }

    /** Keep auto-filled icons: they leave the "to review" list. */
    suspend fun accept(themeId: Long, keys: List<String>) = change(themeId, keys, "Accepted ${keys.size} icon(s)") {
        db.mappings().put(db.mappings().get(themeId, keys).map { it.copy(isGuess = false) })
    }

    /** Icons Auto-fill added and nobody kept or chose (guesses + generated). */
    suspend fun autoFilledKeys(themeId: Long): List<String> = db.mappings().forTheme(themeId)
        .filter { it.isGuess || (it.source == Source.GENERATED && !it.isManual) }.map { it.componentKey }

    /** Takes back Auto-fill: those apps become "missing" again. Undoable. */
    suspend fun removeAutoFilled(themeId: Long): Int {
        val keys = autoFilledKeys(themeId)
        if (keys.isNotEmpty()) change(themeId, keys, "Removed ${keys.size} auto-filled icon(s)") { db.mappings().delete(themeId, keys) }
        return keys.size
    }

    suspend fun acceptAll(themeId: Long) {
        val keys = db.mappings().forTheme(themeId).filter { it.isGuess }.map { it.componentKey }
        if (keys.isNotEmpty()) accept(themeId, keys)
    }

    /** Size / background plate for these apps' icons (one step to undo). */
    suspend fun setAdjust(themeId: Long, keys: List<String>, scale: Float, bgColor: Int?) =
        change(themeId, keys, "Adjusted ${keys.size} icon(s)",
            announce = if (keys.size == 1) "Icon adjusted" else "${keys.size} icons adjusted") {
            db.mappings().put(db.mappings().get(themeId, keys).map {
                it.copy(scale = scale, bgColor = bgColor, isGuess = false, lastUpdated = System.currentTimeMillis())
            })
        }

    /** How many installed apps a pack would theme (for previews). */
    suspend fun packCoverage(packPkg: String): Coverage {
        val pack = packs.load(packPkg) ?: return Coverage(0, 0)
        val apps = db.apps().all()
        return Coverage(apps.size, apps.count { pack.match(it.packageName, it.activityName) != null })
    }

    // ------------------------------------------------------------ stats

    suspend fun coverage(themeId: Long): Coverage {
        val apps = db.apps().all()
        val mapped = usable(themeId).map { it.componentKey }.toSet()
        return Coverage(apps.size, apps.count { it.componentKey in mapped })
    }

    suspend fun refreshStats(themeId: Long) {
        syncBasePack(db.themes().get(themeId) ?: return)
        val c = coverage(themeId)
        db.themes().setStats(themeId, c.total, c.themed, c.fraction)
    }

    private suspend fun touch(themeId: Long) {
        refreshStats(themeId)
        db.themes().setUpdated(themeId, System.currentTimeMillis())
    }

    /** Some apps rename their start screen in an update: the icon chosen for the old name moves over. */
    private suspend fun moveRenamed(themeId: Long, added: List<InstalledApp>, present: Set<String>): Set<String> {
        if (added.isEmpty()) return emptySet()
        val all = db.mappings().forTheme(themeId)
        val have = all.map { it.componentKey }.toSet()
        val moved = added.filter { it.componentKey !in have }.mapNotNull { app ->
            val old = all.filter { it.packageName == app.packageName && it.componentKey !in present }.maxByOrNull { it.lastUpdated }
            old?.copy(componentKey = app.componentKey)
        }
        db.mappings().put(moved)
        return moved.map { it.componentKey }.toSet()
    }

    // ------------------------------------------------------------ device sync

    /**
     * Re-scans launchable apps. New apps are auto-filled in every theme from the theme's
     * base pack, then from the other packs that theme already uses; whatever is still
     * unthemed in the active theme is returned so the caller can notify.
     */
    suspend fun syncApps(): SyncResult = syncLock.withLock {
        val current = scanner.scan()
        val old = db.apps().all().associateBy { it.componentKey }
        val firstRun = old.isEmpty()
        val merged = current.map { app ->
            old[app.componentKey]?.let { app.copy(firstSeen = it.firstSeen, isNew = it.isNew) } ?: app.copy(isNew = !firstRun)
        }
        val added = merged.filter { it.componentKey !in old }
        val removed = old.keys - current.map { it.componentKey }.toSet()
        db.apps().upsert(merged)
        if (removed.isNotEmpty()) db.apps().delete(removed.toList())

        val stillMissing = ArrayList<InstalledApp>()
        var activeThemedNew = 0
        val present = current.map { it.componentKey }.toSet()
        // Oldest first, so themes that get new icons keep their order on Home.
        for (theme in db.themes().all().sortedBy { it.updatedAt }) {
            if (added.isNotEmpty() && !firstRun) {
                val keys = added.map { it.componentKey }
                val before = db.mappings().get(theme.id, keys).toSet()
                val renamed = moveRenamed(theme.id, added, present)
                // Only the theme's own pack, so new apps never bring in another pack's style.
                themePack(theme.id)?.let { p ->
                    autoMatchInternal(theme.id, p, onlyMissing = true, overwriteManual = false, keys = keys)
                }
                val after = db.mappings().get(theme.id, keys).toSet()
                // The installed pack doesn't have these icons yet: Home shows "Update pack" until it does.
                if (after != before) db.themes().setUpdated(theme.id, System.currentTimeMillis())
                if (theme.id == settings.activeTheme.value) {
                    val mapped = after.map { it.componentKey }.toSet()
                    stillMissing += added.filter { it.componentKey !in mapped }
                    activeThemedNew = (after - before).size
                    if (renamed.isNotEmpty()) db.apps().clearNew(renamed.toList())      // not new to the user
                }
            }
            refreshStats(theme.id)
        }
        SyncResult(added, stillMissing, removed.size, activeThemedNew)
    }

    /** Detects installed icon packs and stores their summary. */
    suspend fun syncPacks(): List<IconPackEntity> {
        val found = packs.detect()
        val known = db.packs().all().associateBy { it.packageName }
        val out = found.map { info ->
            known[info.packageName]?.takeIf { it.versionCode == info.versionCode && it.totalIcons > 0 }
                ?: packs.load(info.packageName)?.let {
                    IconPackEntity(it.packageName, it.label, it.author, it.icons.size, it.byComponent.size,
                        it.versionCode, System.currentTimeMillis())
                }
                ?: IconPackEntity(info.packageName, info.label, "", 0, 0, info.versionCode, System.currentTimeMillis())
        }
        out.forEach { p -> if (known[p.packageName]?.let { it.versionCode != p.versionCode } == true) settings.setPackUpdated(p.packageName, true) }
        db.packs().upsert(out)
        db.packs().deleteOthers(out.map { it.packageName })
        return out
    }
}
