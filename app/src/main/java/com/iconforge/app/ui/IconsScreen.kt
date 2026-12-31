package com.iconforge.app.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.iconforge.app.IconForgeApp
import com.iconforge.app.app
import com.iconforge.app.core.IconLook
import com.iconforge.app.core.IconNames
import com.iconforge.app.core.IconSrc
import com.iconforge.app.core.PackTone
import com.iconforge.app.core.Suggest
import com.iconforge.app.data.IconPackEntity
import com.iconforge.app.data.InstalledApp
import com.iconforge.app.data.Source
import com.iconforge.app.data.ThemeEntity
import com.iconforge.app.data.isOwn
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Every icon on the phone in one place: all icon packs and your own pictures. */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class IconsViewModel(application: Application) : AndroidViewModel(application) {
    private val a = application as IconForgeApp

    /** One icon; [pack] is null for your own pictures. */
    data class Hit(val src: IconSrc, val label: String, val pack: String?, val drawable: String?)
    /** The hits of one pack ([id] = its package) or of your pictures ([PICTURES]). */
    data class Group(val id: String, val label: String, val tone: PackTone, val total: Int, val hits: List<Hit>)
    data class Result(val groups: List<Group> = emptyList(), val loading: Boolean = true)

    val query = MutableStateFlow("")
    /** null = everywhere, a pack's package, or [PICTURES]. */
    val source = MutableStateFlow<String?>(null)

    /** Icon packs, without the ones Icon Mixer made: their icons are copies of these. */
    val packs: StateFlow<List<IconPackEntity>> = a.db.packs().observe().map { l -> l.filterNot { it.isOwn } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Your own pictures in any theme, named after the apps that use them. */
    private val pictures = combine(a.db.mappings().observeCustom(), a.db.apps().observe()) { maps, apps ->
        val names = apps.associate { it.componentKey to it.label }
        maps.filter { m -> m.customPath?.let { OWN_PICTURE.containsMatchIn(File(it).name) } == true }
            .groupBy { it.customPath!! }
            .map { (path, l) -> Hit(IconSrc.FileImage(path), l.mapNotNull { names[it.componentKey] }.distinct().joinToString().ifEmpty { "Picture" }, null, null) }
            .sortedBy { it.label.lowercase() }
    }
    val hasPictures: StateFlow<Boolean> = pictures.map { it.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private data class Ask(val packs: List<IconPackEntity>, val pictures: List<Hit>, val query: String, val source: String?)

    val result: StateFlow<Result> = combine(a.db.packs().observe().map { l -> l.filterNot { it.isOwn } }, pictures,
        query.debounce { if (it.isBlank()) 0L else 150L }, source) { p, pics, q, s -> Ask(p, pics, q.trim(), s) }
        .transformLatest { ask ->
            val out = ArrayList<Group>()
            val few = ask.source == null                                   // everywhere: a few of each, "See all" for the rest
            if (ask.source == null || ask.source == PICTURES) {
                val hit = ask.pictures.filter { ask.query.isEmpty() || it.label.contains(ask.query, ignoreCase = true) }
                if (hit.isNotEmpty()) out += Group(PICTURES, "My pictures", PackTone.MIXED, hit.size, if (few) hit.take(FEW) else hit)
            }
            val apps = if (ask.query.isEmpty() && few) a.db.apps().all() else emptyList()
            for (p in ask.packs) {
                if (ask.source != null && ask.source != p.packageName) continue
                val slow = a.packs.cached(p.packageName) == null
                if (slow) emit(Result(out.toList(), loading = true))
                val pack = a.packs.load(p.packageName) ?: continue
                val names = pack.search(ask.query)
                if (names.isEmpty()) continue
                // Without a search, a pack shows itself with the icons of your own apps.
                val shown = when {
                    !few -> names
                    ask.query.isNotEmpty() -> names.take(FEW)
                    else -> (apps.mapNotNull { pack.match(it.packageName, it.activityName) }.map { pack.canonical(it) } + names).distinct().take(FEW)
                }
                out += Group(p.packageName, p.label, a.icons.packTone(p.packageName), names.size,
                    shown.map { Hit(IconSrc.Pack(p.packageName, it), IconNames.pretty(it), p.packageName, it) })
            }
            emit(Result(out.toList(), loading = false))
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Result())

    /** Apps this icon probably belongs to first (the number says how many of them), then all A-Z. */
    suspend fun appsFor(hit: Hit): Pair<List<InstalledApp>, Int> = withContext(Dispatchers.Default) {
        val apps = a.db.apps().all().sortedBy { it.label.lowercase() }
        val pack = hit.pack?.let { a.packs.load(it) }
        if (pack == null || hit.drawable == null) return@withContext apps to 0
        val fit = apps.mapNotNull { app ->
            val made = pack.match(app.packageName, app.activityName)?.let { pack.canonical(it) } == pack.canonical(hit.drawable)
            val byName = Suggest.rankScored(app.label, app.packageName, listOf(hit.drawable)).firstOrNull()?.takeIf { it.confident }
            if (made) app to 1000 else byName?.let { app to it.score }
        }.sortedByDescending { it.second }.map { it.first }.take(5)
        (fit + (apps - fit.toSet())) to fit.size
    }

    /** Uses the icon for one app of the theme (the message about it offers Undo). */
    fun use(themeId: Long, hit: Hit, app: InstalledApp) = viewModelScope.launch {
        if (hit.pack != null) a.repo.assign(themeId, listOf(app), Source.PACK, hit.pack, hit.drawable)
        else a.repo.assign(themeId, listOf(app), Source.CUSTOM, customPath = (hit.src as IconSrc.FileImage).path)
    }

    companion object {
        const val PICTURES = "pictures"
        private const val FEW = 10
        /** Pictures picked from the gallery, also after a backup was restored (kept or imported pack icons have other names). */
        private val OWN_PICTURE = Regex("(^|_)img_[0-9]+")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IconsScreen(main: MainViewModel) {
    val ctx = LocalContext.current
    val vm: IconsViewModel = viewModel(key = "icons") { IconsViewModel(ctx.app) }
    val packs by vm.packs.collectAsState()
    val query by vm.query.collectAsState()
    val source by vm.source.collectAsState()
    val result by vm.result.collectAsState()
    val pictures by vm.hasPictures.collectAsState()
    val theme by main.activeTheme.collectAsState()
    var open by remember { mutableStateOf<IconsViewModel.Hit?>(null) }
    val grid = rememberLazyGridState()
    val cs = MaterialTheme.colorScheme

    // Back goes from one pack to all of them before it leaves the page.
    androidx.activity.compose.BackHandler(enabled = source != null) { vm.source.value = null }
    LaunchedEffect(query, source) { if (grid.firstVisibleItemIndex > 0) grid.scrollToItem(0) }

    Scaffold(topBar = { TopAppBar(title = { Text("Icons") }) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding()) {
            SearchField(query, { vm.query.value = it }, "Search all icons", Modifier.padding(horizontal = 16.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(source == null, { vm.source.value = null }, { Text("All") })
                if (pictures || source == IconsViewModel.PICTURES) FilterChip(source == IconsViewModel.PICTURES,
                    { vm.source.value = if (source == IconsViewModel.PICTURES) null else IconsViewModel.PICTURES }, { Text("My pictures") })
                packs.forEach { p ->
                    FilterChip(source == p.packageName, { vm.source.value = if (source == p.packageName) null else p.packageName }, { Text(p.label) })
                }
            }
            if (result.loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
            when {
                result.loading || result.groups.isNotEmpty() -> {}
                query.isNotBlank() -> Text("No icon called \"${query.trim()}\"", Modifier.fillMaxWidth().padding(32.dp),
                    textAlign = TextAlign.Center, color = cs.onSurfaceVariant)
                else -> EmptyState(AppIcons.Category, "No icons yet",
                    "Install an icon pack from the Play Store. All its icons show up here, together with the pictures you add yourself.")
            }
            LazyVerticalGrid(
                state = grid, columns = GridCells.Adaptive(76.dp), modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp),
            ) {
                result.groups.forEach { g ->
                    item(key = "h:${g.id}", span = { GridItemSpan(maxLineSpan) }) {
                        Row(Modifier.fillMaxWidth().padding(start = 6.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${g.label} · ${g.total}", style = MaterialTheme.typography.titleSmall, color = cs.primary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
                            if (g.hits.size < g.total) TextButton(onClick = { vm.source.value = g.id }) { Text("See all") }
                        }
                    }
                    items(g.hits, key = { "${g.id}:${it.src.key}" }) { h -> IconCell(h.src, h.label, iconPlate(g.tone)) { open = h } }
                }
            }
        }
    }

    open?.let { h ->
        UseIconSheet(vm, h, result.groups.firstOrNull { it.id == h.pack }?.tone ?: PackTone.MIXED, theme, onDismiss = { open = null }) { app ->
            theme?.let { vm.use(it.id, h, app) }; open = null
        }
    }
}

/** White icons always stand on black here, black ones on a light plate in the dark theme. */
@Composable
private fun iconPlate(tone: PackTone): Color? = if (tone == PackTone.WHITE) Color.Black else plateFor(tone)

/** The icon as the active theme draws it, and the apps it can be used for. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UseIconSheet(
    vm: IconsViewModel, hit: IconsViewModel.Hit, tone: PackTone, theme: ThemeEntity?, onDismiss: () -> Unit, onPick: (InstalledApp) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val apps by produceState<Pair<List<InstalledApp>, Int>>(emptyList<InstalledApp>() to 0, hit) { value = vm.appsFor(hit) }
    var query by remember { mutableStateOf("") }
    val look = remember(theme) { IconLook.of(theme) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().imePadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CompositionLocalProvider(LocalIconLook provides look) {
                    OnPlate(if (look.tile == null) iconPlate(tone) else null, 72.dp) { IconImage(hit.src, 72.dp) }
                }
                Gap(w = 14.dp)
                Column(Modifier.weight(1f)) {
                    Text(hit.label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (theme == null) "Create a theme first, then you can use it for an app" else "Use it in \"${theme.name}\" for:",
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                    )
                }
            }
            if (theme == null) { Gap(h = 20.dp); return@Column }
            Gap(h = 12.dp)
            SearchField(query, { query = it }, "Search apps")
            val (list, fit) = apps
            val shown = if (query.isBlank()) list else list.filter { it.label.contains(query.trim(), ignoreCase = true) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(shown.size, key = { shown[it].componentKey }) { i ->
                    val app = shown[i]
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onPick(app) }
                            .background(if (query.isBlank() && i < fit) cs.secondaryContainer else Color.Transparent)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconImage(IconSrc.original(app), 36.dp, look = IconLook.PLAIN)
                        Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (query.isBlank() && i < fit) cs.onSecondaryContainer else cs.onSurface, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                        if (query.isBlank() && i < fit) Text("Best fit", style = MaterialTheme.typography.labelMedium, color = cs.onSecondaryContainer)
                    }
                }
            }
        }
    }
}
