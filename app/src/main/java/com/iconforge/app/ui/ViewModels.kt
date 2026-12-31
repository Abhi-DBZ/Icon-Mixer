package com.iconforge.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.iconforge.app.IconForgeApp
import com.iconforge.app.core.Coverage
import com.iconforge.app.core.LoadedPack
import com.iconforge.app.core.Suggest
import com.iconforge.app.data.IconPackEntity
import com.iconforge.app.data.InstalledApp
import com.iconforge.app.data.MappingEntity
import com.iconforge.app.data.Source
import com.iconforge.app.data.ThemeEntity
import com.iconforge.app.data.isGone
import com.iconforge.app.data.isOwn
import com.iconforge.app.export.PackBuild
import com.iconforge.app.export.PackBuilds
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun <T> kotlinx.coroutines.flow.Flow<T>.state(vm: AndroidViewModel, initial: T): StateFlow<T> =
    stateIn(vm.viewModelScope, SharingStarted.WhileSubscribed(5000), initial)

data class AppRow(val app: InstalledApp, val mapping: MappingEntity?)

/** App-wide state: themes, apps, packs, and theme-level actions. Activity-scoped. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    val a = application as IconForgeApp
    private val repo = a.repo
    private val _scanned = MutableStateFlow(false)

    val themes = a.db.themes().observe().state(this, emptyList())
    val apps = a.db.apps().observe().state(this, emptyList())
    /** Installed packs A-Z; the ones exported by Icon Mixer itself come last. */
    val packs = a.db.packs().observe().map { l -> l.sortedBy { it.isOwn } }.state(this, emptyList())
    val undoLabels = repo.undoLabels
    val undoable = repo.undoable

    val activeTheme: StateFlow<ThemeEntity?> = combine(themes, a.settings.activeTheme) { list, id ->
        list.firstOrNull { it.id == id } ?: list.firstOrNull()
    }.state(this, null)

    private val allActiveMappings = activeTheme
        .flatMapLatest { t -> if (t == null) flowOf(emptyList()) else a.db.mappings().observe(t.id) }
        .state(this, emptyList())

    /** The active theme's icons that can be drawn (without those of an uninstalled pack). */
    val activeMappings: StateFlow<Map<String, MappingEntity>> = combine(allActiveMappings, a.db.packs().observe()) { list, packs ->
        val here = packs.map { it.packageName }.toSet()
        list.filterNot { it.isGone(here) }.associateBy { it.componentKey }
    }.state(this, emptyMap())

    /** Apps of the active theme whose icon pack was uninstalled. */
    val activeGone: StateFlow<Int> = combine(allActiveMappings, a.db.packs().observe(), apps) { list, packs, apps ->
        val here = packs.map { it.packageName }.toSet(); val keys = apps.map { it.componentKey }.toSet()
        if (here.isEmpty() && !_scanned.value) 0 else list.count { it.isGone(here) && it.componentKey in keys }
    }.state(this, 0)

    val activeCoverage: StateFlow<Coverage> = combine(apps, activeMappings) { apps, maps ->
        Coverage(apps.size, apps.count { it.componentKey in maps })
    }.state(this, Coverage(0, 0))

    /** After an update of the theme's pack: how many apps it can now give an icon. */
    val packOffer: StateFlow<Int> = combine(activeTheme, a.settings.updatedPacks, activeMappings) { t, updated, _ -> t to updated }
        .mapLatest { (t, updated) -> if (t?.basePack == null || t.basePack !in updated) 0 else repo.packOffer(t.id) }
        .flowOn(Dispatchers.Default).state(this, 0)

    fun takeOffer(t: ThemeEntity) = work("Matching icons…") {
        val n = repo.addOffered(t.id)
        t.basePack?.let { a.settings.setPackUpdated(it, false) }
        say(if (n == 1) "1 icon added" else "$n icons added", "Undo") { undo(t.id) }
    }

    fun dismissOffer(t: ThemeEntity) { t.basePack?.let { a.settings.setPackUpdated(it, false) } }

    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy
    /** Snackbar message, optionally with one action (e.g. Undo). */
    data class UiMsg(val text: String, val action: String? = null, val onAction: (() -> Unit)? = null)

    private val _messages = MutableSharedFlow<UiMsg>(extraBufferCapacity = 8)
    val messages: SharedFlow<UiMsg> = _messages
    val scanned: StateFlow<Boolean> = _scanned

    init { refresh(first = true) }

    // ------------------------------------------------------------ app updates (GitHub releases)

    sealed interface Update {
        data object Idle : Update
        data object Checking : Update
        data object UpToDate : Update
        data class Available(val release: com.iconforge.app.core.Updater.Release) : Update
        data class Downloading(val release: com.iconforge.app.core.Updater.Release, val progress: Float) : Update
        data class Failed(val message: String, val release: com.iconforge.app.core.Updater.Release? = null) : Update
    }

    private val _update = MutableStateFlow<Update>(Update.Idle)
    val update: StateFlow<Update> = _update

    private val _showUpdateSheet = MutableStateFlow(false)
    val showUpdateSheet: StateFlow<Boolean> = _showUpdateSheet

    // Must come after _update: Kotlin runs initialisers top to bottom, and the check
    // starts immediately (it crashed 1.10 on first launch when this ran earlier).
    init { checkOnOpen() }

    val appVersion: String get() =
        runCatching { a.packageManager.getPackageInfo(a.packageName, 0).versionName }.getOrNull() ?: "0"

    fun openUpdateSheet() { _showUpdateSheet.value = true }
    fun dismissUpdateSheet() { _showUpdateSheet.value = false }

    /**
     * On launch and whenever the app comes back to the screen: look for a new release, at
     * most every 30 minutes ([force]: now, e.g. from the update notification). A found update
     * pops the changelog sheet once per version and keeps a quiet banner on Home until installed.
     */
    fun checkOnOpen(force: Boolean = false) {
        if (!force && !a.settings.autoUpdateCheck.value) return
        if (_update.value is Update.Checking || _update.value is Update.Downloading) return
        if (force || System.currentTimeMillis() - a.settings.lastUpdateCheck > 30 * 60_000L) checkForUpdate(manual = false)
    }

    fun checkForUpdate(manual: Boolean) = viewModelScope.launch {
        val before = _update.value
        // A background check keeps an "available" banner on screen instead of flickering.
        if (manual || before !is Update.Available) _update.value = Update.Checking
        val next = try {
            val r = com.iconforge.app.core.Updater.latest()
            a.settings.lastUpdateCheck = System.currentTimeMillis()
            if (r != null && com.iconforge.app.core.Updater.isNewer(r.version, appVersion)) {
                // By itself only once per version; the line on Home stays until it's installed.
                if (manual || a.settings.shownUpdate != r.version) {
                    a.settings.shownUpdate = r.version
                    _showUpdateSheet.value = true
                }
                Update.Available(r)
            } else Update.UpToDate
        } catch (e: Exception) {
            if (manual) Update.Failed("Couldn't reach GitHub: ${e.message ?: "no connection"}")
            else before.takeIf { it is Update.Available } ?: Update.Idle
        }
        _update.value = next
    }

    /** Downloads the release APK and hands it to the installer (Android asks to confirm). */
    fun installUpdate(r: com.iconforge.app.core.Updater.Release) = viewModelScope.launch {
        if (!a.packageManager.canRequestPackageInstalls()) {
            a.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                android.net.Uri.parse("package:${a.packageName}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            say("Allow Icon Mixer to install apps, then tap Update again")
            return@launch
        }
        try {
            _update.value = Update.Downloading(r, 0f)
            val apk = com.iconforge.app.core.Updater.download(r, java.io.File(a.cacheDir, "update")) { p ->
                _update.value = Update.Downloading(r, p)
            }
            _update.value = Update.Available(r)
            a.exporter.install(apk, selfUpdate = true)
        } catch (e: Exception) {
            _update.value = Update.Failed("Download failed: ${e.message ?: "no connection"}", r)
        }
    }

    fun say(msg: String) { _messages.tryEmit(UiMsg(msg)) }
    fun say(msg: String, action: String, onAction: () -> Unit) { _messages.tryEmit(UiMsg(msg, action, onAction)) }

    private fun work(label: String?, block: suspend () -> Unit) = viewModelScope.launch {
        if (label != null) _busy.value = label
        try { block() } catch (e: Exception) { say(e.message ?: e.javaClass.simpleName) } finally { if (label != null) _busy.value = null }
    }

    fun refresh(first: Boolean = false) = work(if (first) "Scanning apps and icon packs…" else "Refreshing…") {
        withContext(Dispatchers.IO) {
            val r = a.syncNow(notify = false)
            val packs = a.db.packs().all()
            if (!first) say("${apps.value.size} apps · ${packs.size} icon packs" + if (r.newApps.isNotEmpty()) " · ${r.newApps.size} new" else "")
        }
        _scanned.value = true
    }

    /** On resume: pick up installs/uninstalls silently. */
    fun refreshQuietly() = viewModelScope.launch(Dispatchers.IO) {
        runCatching { a.syncNow(notify = false) }
    }

    /** System uninstall screen for any app (icon packs); refreshQuietly picks up the change on return. */
    fun uninstall(pkg: String) = a.exporter.uninstall(pkg)

    /** Themes that use a pack, with how many icons they take from it. */
    suspend fun packUsage(pkg: String) = repo.packUsage(pkg)

    /** Keeps copies of the pack's icons in the themes that use them, then uninstalls it. */
    fun keepAndUninstall(pkg: String) = work("Saving icons…") {
        val n = withContext(Dispatchers.Default) {
            repo.keepCopies(pkg) { t, src -> a.icons.standIn(src, 256, com.iconforge.app.core.IconLook.of(t)) }
        }
        say("$n icons kept as pictures")
        uninstall(pkg)
    }

    fun setActive(id: Long) = a.settings.setActiveTheme(id)

    fun createTheme(name: String, pack: String?, onCreated: (Long) -> Unit = {}) = work("Matching icons…") {
        val id = repo.createTheme(name.trim().ifEmpty { "My theme" }, pack)
        a.settings.setActiveTheme(id)
        val c = repo.coverage(id)
        say("Theme created: ${c.themed} of ${c.total} apps themed (${c.percent}%) · ${c.missing} missing")
        onCreated(id)
    }

    fun rename(id: Long, name: String) = work(null) { repo.rename(id, name) }
    fun duplicate(id: Long) = work(null) { repo.duplicate(id)?.let { say("Theme duplicated") } }
    fun delete(id: Long) = work(null) {
        val gone = repo.delete(id) ?: return@work
        // Images are kept a little while, so Undo brings the theme back complete.
        val purge = viewModelScope.launch { kotlinx.coroutines.delay(30_000); repo.purgeImages(gone) }
        say("\"${gone.theme.name}\" deleted", "Undo") {
            purge.cancel()
            viewModelScope.launch { repo.restore(gone) }
        }
    }
    fun setIconShape(id: Long, shape: String) = work(null) { repo.setOptions(id) { it.copy(iconShape = shape) } }

    fun setBasePack(id: Long, pack: String) = work(null) {
        val old = a.db.themes().get(id) ?: return@work
        repo.setBasePack(id, pack)
        val label = packs.value.firstOrNull { it.packageName == pack }?.label ?: "that pack"
        say("New apps and Auto-fill now use $label", "Undo") {
            viewModelScope.launch { repo.setBasePack(id, old.basePack, old.basePinned) }
        }
    }

    fun fillMissing(themeId: Long, pack: String) = work("Matching icons…") {
        val n = repo.autoMatch(themeId, pack, onlyMissing = true)
        if (n == 0) say("No extra matches in that pack") else say("$n more apps themed", "Undo") { undo(themeId) }
    }

    fun applyPack(themeId: Long, pack: String) = work("Matching icons…") {
        val n = repo.applyPack(themeId, pack)
        val c = repo.coverage(themeId)
        say("$n icons applied · coverage ${c.percent}%", "Undo") { undo(themeId) }
    }

    /** One tap towards 100% (see ThemeRepository.smartFill). */
    fun smartFill(themeId: Long, guesses: Boolean, generate: Boolean, otherPacks: Boolean, onDone: (Int) -> Unit = {}) = work("Filling icons…") {
        val r = repo.smartFill(themeId, guesses, generate, otherPacks)
        val c = repo.coverage(themeId)
        if (r.total == 0) say("Nothing more to fill")
        else say("${r.matched} matched · ${r.guessed} guessed · ${r.generated} generated · coverage ${c.percent}%", "Undo") { undo(themeId) }
        onDone(r.guessed + r.generated)
    }

    /** Lasting "go back": removes everything Auto-fill added that wasn't kept or changed. */
    fun removeAutoFilled(themeId: Long) = work(null) {
        val n = repo.removeAutoFilled(themeId)
        if (n == 0) say("No auto-filled icons to remove") else say("Removed $n auto-filled icons", "Undo") { undo(themeId) }
    }

    fun acceptAll(themeId: Long) = work(null) { repo.acceptAll(themeId); say("All auto-filled icons kept", "Undo") { undo(themeId) } }

    /** A pack update waiting for an answer: theme id and how many icons it would take away. */
    val askGone = MutableStateFlow<Pair<Long, Int>?>(null)

    /** Rebuild the installed pack now (silent update where Android allows it); asks first when icons would be lost. */
    fun updatePackNow(themeId: Long, evenIfGone: Boolean = false) = work(null) {
        val gone = repo.goneKeys(themeId).size
        if (gone > 0 && !evenIfGone) { askGone.value = themeId to gone; return@work }
        if (gone > 0) repo.dropGone(themeId)
        com.iconforge.app.PackUpdateWorker.enqueue(a, themeId)
    }

    val builds: StateFlow<Map<Long, PackBuild>> = PackBuilds.all

    /** ZIP backup ready to hand to the share sheet. */
    fun shareTheme(themeId: Long, onReady: (File) -> Unit) = work("Preparing to share…") {
        onReady(a.exporter.shareZip(themeId))
    }

    /** Apps without a drawable icon in the theme, A-Z (for going through them one by one). */
    suspend fun missingKeys(themeId: Long): List<String> {
        val here = a.db.packs().all().map { it.packageName }.toSet()
        val have = a.db.mappings().forTheme(themeId).filterNot { it.isGone(here) }.map { it.componentKey }.toSet()
        return a.db.apps().all().filter { it.componentKey !in have }.sortedBy { it.label.lowercase() }.map { it.componentKey }
    }

    fun isPackInstalled(t: ThemeEntity) = a.exporter.isInstalled(t)
    /** The theme has changes the installed pack doesn't have yet. */
    fun isWaiting(t: ThemeEntity) = a.exporter.isWaiting(t)

    fun resetTheme(themeId: Long) = work("Resetting…") {
        repo.resetTheme(themeId); say("Theme reset to its icon pack", "Undo") { undo(themeId) }
    }

    fun undo(themeId: Long) = work(null) { repo.undo(themeId)?.let { say("Undone: $it") } }

    fun import(uri: Uri, onDone: (Long) -> Unit = {}) = work("Importing…") {
        val id = a.exporter.import(uri)
        a.settings.setActiveTheme(id)
        val c = repo.coverage(id)
        say("Theme imported · ${c.themed}/${c.total} of your apps covered")
        onDone(id)
    }

    fun markAllSeen() = work(null) { a.db.apps().clearAllNew() }
}

/** Theme editor: filtering, search and multi-select over the theme's apps. */
@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModel(application: Application, val themeId: Long) : AndroidViewModel(application) {
    private val a = application as IconForgeApp

    enum class Filter(val label: String) {
        ALL("All"), MISSING("Missing"), REVIEW("To review"), AUTO("Auto"), MANUAL("Manual"), NEW("New"), SYSTEM("System")
    }

    val filter = MutableStateFlow(Filter.ALL)
    val query = MutableStateFlow("")
    val selection = MutableStateFlow<Set<String>>(emptySet())

    val theme = a.db.themes().observe(themeId).state(this, null)
    private val maps = combine(a.db.mappings().observe(themeId), a.db.packs().observe()) { l, packs ->
        val here = packs.map { it.packageName }.toSet()
        l.filterNot { it.isGone(here) }.associateBy { it.componentKey }
    }
    private val all = combine(a.db.apps().observe(), maps) { apps, m -> apps.map { AppRow(it, m[it.componentKey]) } }

    val counts: StateFlow<Map<Filter, Int>> = all.map { rows -> Filter.entries.associateWith { f -> rows.count { matches(it, f) } } }
        .state(this, emptyMap())

    val rows: StateFlow<List<AppRow>> = combine(all, filter, query) { rows, f, q ->
        val qq = q.trim().lowercase()
        rows.filter { matches(it, f) && (qq.isEmpty() || it.app.label.lowercase().contains(qq) || it.app.packageName.contains(qq)) }
    }.state(this, emptyList())

    private fun matches(r: AppRow, f: Filter) = when (f) {
        Filter.ALL -> true
        Filter.MISSING -> r.mapping == null
        Filter.REVIEW -> r.mapping?.isGuess == true
        Filter.AUTO -> r.mapping != null && !r.mapping.isManual
        Filter.MANUAL -> r.mapping?.isManual == true
        Filter.NEW -> r.app.isNew
        Filter.SYSTEM -> r.app.isSystem
    }

    fun toggle(key: String) { selection.value = selection.value.let { if (key in it) it - key else it + key } }
    fun selectAllVisible() { selection.value = rows.value.map { it.app.componentKey }.toSet() }
    fun clearSelection() { selection.value = emptySet() }

    /** Selected apps the current filter or search hides; every action still changes them. */
    val hiddenSelected: StateFlow<Int> = combine(rows, selection) { r, s -> s.size - r.count { it.app.componentKey in s } }.state(this, 0)
    /** Some selected icons are guesses that can be kept. */
    val guessSelected: StateFlow<Boolean> = combine(all, selection) { r, s -> r.any { it.app.componentKey in s && it.mapping?.isGuess == true } }
        .state(this, false)

    /** Every selected app, also those a filter hides now. */
    private suspend fun selected(): List<InstalledApp> = selection.value.let { s -> a.db.apps().all().filter { it.componentKey in s } }

    fun keepOriginal() = viewModelScope.launch { a.repo.assign(themeId, selected(), Source.ORIGINAL); clearSelection() }
    fun accept() = viewModelScope.launch { a.repo.accept(themeId, selection.value.toList()); clearSelection() }
    fun generate(stylePack: String) = viewModelScope.launch { a.repo.generate(themeId, selected(), stylePack); clearSelection() }
    fun clearIcons() = viewModelScope.launch { a.repo.clear(themeId, selection.value.toList()); clearSelection() }
    fun reset() = viewModelScope.launch { a.repo.resetApps(themeId, selection.value.toList()); clearSelection() }
    fun fromPack(pack: String, onResult: (Int) -> Unit) = viewModelScope.launch {
        val n = a.repo.autoMatch(themeId, pack, onlyMissing = false, overwriteManual = true, keys = selection.value.toList())
        clearSelection(); onResult(n)
    }
}

/** Icon picker for one or more apps. */
@OptIn(ExperimentalCoroutinesApi::class)
class PickerViewModel(application: Application, val themeId: Long, val keys: List<String>) : AndroidViewModel(application) {
    private val a = application as IconForgeApp

    data class Match(val pack: IconPackEntity, val drawable: String)

    val targets: StateFlow<List<InstalledApp>> = a.db.apps().observe()
        .map { list -> list.filter { it.componentKey in keys }.sortedBy { keys.indexOf(it.componentKey) } }
        .state(this, emptyList())
    val mapping: StateFlow<MappingEntity?> = a.db.mappings().observe(themeId)
        .map { l -> l.firstOrNull { it.componentKey == keys.firstOrNull() } }.state(this, null)
    val packs = a.db.packs().observe().map { l -> l.sortedBy { it.isOwn } }.state(this, emptyList())
    val theme = a.db.themes().observe(themeId).state(this, null)

    val selectedPack = MutableStateFlow<String?>(null)
    val query = MutableStateFlow("")
    /** Pack category filter (null = all). */
    val category = MutableStateFlow<String?>(null)

    val loaded: StateFlow<LoadedPack?> = selectedPack.mapLatest { p -> p?.let { a.packs.load(it) } }.state(this, null)

    /** Icons of the selected pack: category → search, best match first (A–Z when browsing). */
    val icons: StateFlow<List<String>> = combine(loaded, query, category) { p, q, cat -> Triple(p, q, cat) }
        .mapLatest { (p, q, cat) -> p?.search(q, cat) ?: emptyList() }
        .flowOn(Dispatchers.Default)                      // big packs have 15,000 icons: never on the screen's thread
        .state(this, emptyList())
    val tone: StateFlow<com.iconforge.app.core.PackTone> = selectedPack
        .mapLatest { p -> p?.let { a.icons.packTone(it) } ?: com.iconforge.app.core.PackTone.MIXED }
        .state(this, com.iconforge.app.core.PackTone.MIXED)

    /** Name-based guesses in the selected pack. */
    val suggestions: StateFlow<List<String>> = combine(loaded, targets) { p, t ->
        val app = t.firstOrNull() ?: return@combine emptyList()
        if (p == null) emptyList() else withContext(Dispatchers.Default) { Suggest.rank(app.label, app.packageName, p.icons) }
    }.state(this, emptyList())

    /** Icons other installed packs map to this exact app. */
    val exactMatches: StateFlow<List<Match>> = combine(packs, targets) { ps, t ->
        val app = t.firstOrNull() ?: return@combine emptyList()
        ps.filterNot { it.isOwn }.mapNotNull { pe -> a.packs.load(pe.packageName)?.match(app.packageName, app.activityName)?.let { Match(pe, it) } }
    }.state(this, emptyList())

    /** A few of the theme's existing icons, to preview the new one next to. */
    val neighbours: StateFlow<List<MappingEntity>> = a.db.mappings().observe(themeId)
        .map { l -> l.filter { it.source == Source.PACK && it.componentKey !in keys }.shuffled(java.util.Random(themeId)).take(3) }
        .state(this, emptyList())

    init {
        viewModelScope.launch {
            val ps = a.db.packs().all()
            // Open on the theme's own pack (the one its icons come from), not the first alphabetically.
            val own = a.repo.themePack(themeId)
            selectedPack.value = own?.takeIf { b -> ps.any { it.packageName == b } }
                ?: (ps.filterNot { it.isOwn }.ifEmpty { ps }).minByOrNull { it.label.lowercase() }?.packageName
        }
    }

    fun apply(pack: String, drawable: String, done: () -> Unit) = viewModelScope.launch {
        a.repo.assign(themeId, targets.value, Source.PACK, pack, drawable); done()
    }

    fun keepOriginal(done: () -> Unit) = viewModelScope.launch { a.repo.assign(themeId, targets.value, Source.ORIGINAL); done() }

    /** "Generate" always uses the theme's own pack, so the theme keeps one look. */
    suspend fun stylePack(): String? = a.repo.themePack(themeId)

    /** [stylePack]: the pack whose look is copied. */
    fun generate(stylePack: String, done: () -> Unit) = viewModelScope.launch {
        a.repo.generate(themeId, targets.value, stylePack); done()
    }

    fun setAdjust(scale: Float, bg: Int?) = viewModelScope.launch { a.repo.setAdjust(themeId, keys, scale, bg) }

    fun clear(done: () -> Unit) = viewModelScope.launch { a.repo.clear(themeId, keys); done() }

    /** A picture from the gallery, small enough to move and zoom before it's used; null = unreadable. */
    suspend fun openImage(uri: Uri): Bitmap? = withContext(Dispatchers.IO) { runCatching { decodeImage(a, uri, 1280) }.getOrNull() }

    /** Uses the square [side] x [side] at ([x], [y]) of [bmp] as the icon. */
    fun useImage(bmp: Bitmap, x: Int, y: Int, side: Int, done: (Boolean) -> Unit) = viewModelScope.launch {
        val path = withContext(Dispatchers.IO) {
            runCatching {
                val s = side.coerceIn(1, minOf(bmp.width, bmp.height))
                val cut = Bitmap.createBitmap(bmp, x.coerceIn(0, bmp.width - s), y.coerceIn(0, bmp.height - s), s, s)
                val scaled = Bitmap.createScaledBitmap(cut, 384, 384, true)
                val dir = File(a.repo.customDir, "t$themeId").apply { mkdirs() }
                val f = File(dir, "img_${System.currentTimeMillis()}.png")
                FileOutputStream(f).use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
                f.path
            }.getOrNull()
        }
        if (path != null) a.repo.assign(themeId, targets.value, Source.CUSTOM, customPath = path)
        done(path != null)
    }
}

/** Reads a picture with its longest side at most about [max] px. */
private fun decodeImage(ctx: android.content.Context, uri: Uri, max: Int): Bitmap {
    if (android.os.Build.VERSION.SDK_INT >= 28) {
        val src = android.graphics.ImageDecoder.createSource(ctx.contentResolver, uri)
        return android.graphics.ImageDecoder.decodeBitmap(src) { d, info, _ ->
            val long = maxOf(info.size.width, info.size.height)
            if (long > max) d.setTargetSampleSize((long + max - 1) / max)
            d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }
    // Android 8 has no ImageDecoder.
    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
    o.inJustDecodeBounds = false; o.inSampleSize = 1
    while (maxOf(o.outWidth, o.outHeight) / o.inSampleSize > max) o.inSampleSize *= 2
    return ctx.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }!!
}

/** Export screen: build/install/save the APK, or write a ZIP. The work runs outside the screen, so leaving it stops nothing. */
@OptIn(ExperimentalCoroutinesApi::class)
class ExportViewModel(application: Application, val themeId: Long) : AndroidViewModel(application) {
    private val a = application as IconForgeApp

    val build: StateFlow<PackBuild> = PackBuilds.all.map { it[themeId] ?: PackBuild() }
        .state(this, PackBuilds.all.value[themeId] ?: PackBuild())
    val theme = a.db.themes().observe(themeId).state(this, null)
    /** Icons that would be left out because their pack was uninstalled. */
    val gone: StateFlow<Int> = combine(a.db.mappings().observe(themeId), a.db.packs().observe()) { _, _ -> }
        .mapLatest { a.repo.goneKeys(themeId).size }.state(this, 0)

    fun buildAndInstall() = com.iconforge.app.PackUpdateWorker.enqueue(a, themeId, silent = false)

    fun exportZip(uri: Uri) = a.scope.launch {
        val file = build.value.file
        PackBuilds.start(themeId, "Starting")
        PackBuilds.set(themeId) { it.copy(file = file) }          // a pack built before stays ready
        try {
            a.exporter.exportZip(themeId, uri) { p, t -> PackBuilds.progress(themeId, p, t) }
            PackBuilds.say(themeId, "ZIP backup saved")
        } catch (e: Throwable) { PackBuilds.say(themeId, "Backup failed: ${e.message ?: e.javaClass.simpleName}", failed = true) }
    }

    /** [fresh]: a new build; false for a copy of the installed pack. */
    fun saveApk(file: File, uri: Uri, fresh: Boolean) = viewModelScope.launch {
        val ok = withContext(Dispatchers.IO) {
            runCatching { a.contentResolver.openOutputStream(uri, "wt")!!.use { out -> file.inputStream().use { it.copyTo(out) } } }.isSuccess
        }
        if (ok && fresh) a.repo.markDelivered(themeId)
        if (ok) PackBuilds.say(themeId, "APK saved") else fail("Couldn't save the file")
    }

    fun fail(text: String) = PackBuilds.say(themeId, text, failed = true)

    fun install(file: File) {
        runCatching { a.exporter.install(file, themeId = themeId) }.onFailure { fail("Install failed: ${it.message}") }
    }

    fun set(change: (ThemeEntity) -> ThemeEntity) = viewModelScope.launch { a.repo.setOptions(themeId, change) }
    fun isInstalled(t: ThemeEntity) = a.exporter.isInstalled(t)

    /** The APK of this theme's installed pack, so it can be saved / shared without building again. */
    fun installedApk(t: ThemeEntity): File? = runCatching {
        File(a.packageManager.getApplicationInfo(a.exporter.packageNameFor(t), 0).sourceDir)
    }.getOrNull()?.takeIf { it.canRead() }

    /** A copy in the app's cache: the share sheet can only hand out files from there. */
    suspend fun shareableCopy(src: File, t: ThemeEntity): File? = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(a.cacheDir, "share").apply { mkdirs() }
            File(dir, a.exporter.fileName(t.name) + ".apk").also { src.copyTo(it, overwrite = true) }
        }.getOrNull()
    }

    /** Icon Mixer packs installed on the phone (refreshed when the screen resumes). */
    val installed = MutableStateFlow<List<com.iconforge.app.export.PackExporter.InstalledPack>>(emptyList())
    fun refreshInstalled() = viewModelScope.launch { installed.value = a.exporter.installedPacks() }
    fun uninstall(pkg: String) = a.exporter.uninstall(pkg)
    fun packageName(t: ThemeEntity) = a.exporter.packageNameFor(t)
    fun fileName(t: ThemeEntity) = a.exporter.fileName(t.name)
}
