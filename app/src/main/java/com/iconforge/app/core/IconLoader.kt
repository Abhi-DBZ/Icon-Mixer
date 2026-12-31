package com.iconforge.app.core

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.drawable.toBitmap
import com.iconforge.app.data.InstalledApp
import com.iconforge.app.data.MappingEntity
import com.iconforge.app.data.Source
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where an icon comes from. [key] identifies it in the bitmap cache. */
sealed interface IconSrc {
    val key: String

    data class App(val packageName: String, val activityName: String) : IconSrc {
        override val key get() = "app:$packageName/$activityName"
    }

    data class Pack(val pack: String, val drawable: String) : IconSrc {
        override val key get() = "pack:$pack:$drawable"
    }

    data class FileImage(val path: String) : IconSrc {
        override val key get() = "file:$path"
    }

    /** The app's own icon redrawn with a pack's style kit (back plate, mask, overlay, scale). */
    data class Generated(val pack: String, val packageName: String, val activityName: String) : IconSrc {
        override val key get() = "gen:$pack:$packageName/$activityName"
    }

    /** [base] resized and/or placed on a coloured plate. */
    data class Adjusted(val base: IconSrc, val scale: Float, val bgColor: Int?) : IconSrc {
        override val key get() = "adj:$scale:$bgColor:${base.key}"
    }

    companion object {
        fun original(app: InstalledApp) = App(app.packageName, app.activityName)

        /** Icon a mapping assigns (with its adjustments); null when the app has no assignment. */
        fun of(m: MappingEntity?, app: InstalledApp?): IconSrc? {
            if (m == null) return null
            val base = when (m.source) {
                Source.PACK -> if (m.iconPack != null && m.iconResource != null) Pack(m.iconPack, m.iconResource) else null
                Source.CUSTOM -> m.customPath?.let { FileImage(it) }
                Source.ORIGINAL -> app?.let { original(it) } ?: App(m.packageName, m.componentKey.substringAfter('/'))
                Source.GENERATED -> m.iconPack?.let { Generated(it, m.packageName, m.componentKey.substringAfter('/')) }
                else -> null
            } ?: return null
            return if (m.scale != 1f || m.bgColor != null) Adjusted(base, m.scale, m.bgColor) else base
        }
    }
}

/**
 * Flat tiles (theme setting, Windows-Phone style): every icon's symbol drawn on a [plate]-coloured
 * tile in the theme's shape, painted in [glyph] (null = the icon's own colours).
 */
data class FlatTile(val plate: Int, val glyph: Int?) {
    val key: String get() = Integer.toHexString(plate) + "." + (glyph?.let { Integer.toHexString(it) } ?: "own")

    companion object {
        fun of(t: com.iconforge.app.data.ThemeEntity?): FlatTile? = t?.tileColour?.let { FlatTile(it, t.tileGlyph) }
    }
}

/** How a theme draws its icons: shape, size inside it, flat tiles, and whether every icon is cut to the shape. */
data class IconLook(
    val shape: IconShape = IconShape.DEFAULT, val scale: Float = 1f, val tile: FlatTile? = null, val shapeAll: Boolean = false,
) {
    val key: String get() = shape.name + (if (shapeAll && shape != IconShape.DEFAULT) "+all" else "") +
        (if ((shape != IconShape.DEFAULT || tile != null) && scale != 1f) "*$scale" else "") + (tile?.let { "[${it.key}]" } ?: "")

    companion object {
        /** An icon as its app or pack made it. */
        val PLAIN = IconLook()
        fun of(t: com.iconforge.app.data.ThemeEntity?): IconLook =
            if (t == null) PLAIN else IconLook(IconShape.of(t.iconShape), t.iconScale, FlatTile.of(t), t.shapeAll)
    }
}

/** Whether a pack's icons are almost all white or black: they need a plate behind them to be seen. */
enum class PackTone { WHITE, BLACK, MIXED }

/** Loads icons as bitmaps, with a memory-bounded cache shared by the whole UI. */
class IconLoader(private val context: Context, private val packs: IconPacks) {
    private val pm = context.packageManager
    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 6).toInt().coerceAtLeast(8 * 1024),
    ) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount / 1024
    }

    private val _epoch = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** Goes up when icons on screen must be drawn again (dark mode, wallpaper colours, an updated app or pack). */
    val epoch: kotlinx.coroutines.flow.StateFlow<Int> = _epoch

    /** Everything a picture depends on, so an old one is never shown. */
    private fun cacheKey(src: IconSrc, sizePx: Int, look: IconLook, night: Boolean?) =
        "${src.key}@$sizePx#${look.key}|${srcStamp(src)}|${lookStamp(night)}"

    fun peek(src: IconSrc, sizePx: Int, look: IconLook = IconLook.PLAIN, night: Boolean? = null): Bitmap? =
        cache.get(cacheKey(src, sizePx, look, night))

    /** [night]: draw pack icons in light/dark mode (null = the phone's current mode). */
    suspend fun bitmap(src: IconSrc, sizePx: Int, look: IconLook = IconLook.PLAIN, night: Boolean? = null): Bitmap? {
        val ck = cacheKey(src, sizePx, look, night)
        cache.get(ck)?.let { return it }
        return withContext(Dispatchers.IO) {
            val file = diskFile(ck)
            val cached = file?.takeIf { it.exists() }?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }
            (cached ?: renderForExport(src, sizePx, look, night)?.also { b -> file?.let { saveToDisk(b, it) } })
                ?.also { cache.put(ck, it) }
        }
    }

    // ---------------------------------------------------------------- disk cache
    // Rendered icons are kept on disk, so big themes open fast after the first time. The file
    // name carries everything the picture depends on: app / pack versions, the image file's
    // date, dark mode and the wallpaper colours (Material You icons), so an old picture is
    // never shown; files no longer used are trimmed by age.

    private val diskDir by lazy { File(context.cacheDir, "icons").apply { mkdirs() } }
    private val stamps = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun pkgStamp(pkg: String): Long = stamps.getOrPut(pkg) {
        runCatching {
            val pi = pm.getPackageInfo(pkg, 0)
            pi.lastUpdateTime xor androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(pi)
        }.getOrDefault(0L)
    }

    private fun srcStamp(src: IconSrc): String = when (src) {
        is IconSrc.App -> pkgStamp(src.packageName).toString()
        is IconSrc.Pack -> pkgStamp(src.pack).toString()
        is IconSrc.FileImage -> File(src.path).lastModified().toString()
        is IconSrc.Generated -> "${pkgStamp(src.pack)}.${pkgStamp(src.packageName)}"
        is IconSrc.Adjusted -> srcStamp(src.base)
    }

    /** Things outside the icon that change how it looks: dark mode and wallpaper colours. */
    private fun lookStamp(night: Boolean?): String {
        // Asked for every icon on screen, so it is kept until [lookChanged].
        return lookStamps.getOrPut(night?.toString() ?: "now") { readLook(night) }
    }

    private val lookStamps = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun readLook(night: Boolean?): String {
        val cfg = context.resources.configuration
        val dark = night ?: ((cfg.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES)
        val palette = if (Build.VERSION.SDK_INT >= 31) runCatching {
            listOf(android.R.color.system_accent1_500, android.R.color.system_accent2_500,
                android.R.color.system_accent3_500, android.R.color.system_neutral1_500)
                .joinToString(".") { Integer.toHexString(context.getColor(it)) }
        }.getOrDefault("") else ""
        return "$dark/$palette/${cfg.densityDpi}/$DRAWING"
    }

    private fun diskFile(ck: String): File? = runCatching {
        val md = java.security.MessageDigest.getInstance("SHA-1").digest(ck.toByteArray())
        File(diskDir, md.joinToString("") { "%02x".format(it) } + ".png")
    }.getOrNull()

    private fun saveToDisk(b: Bitmap, f: File) {
        runCatching {
            val tmp = File(f.path + ".tmp")
            tmp.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            tmp.renameTo(f)
        }
    }

    /** Keeps the disk cache under [maxBytes] by deleting the oldest files. */
    fun trimDiskCache(maxBytes: Long = 60L shl 20) {
        val files = diskDir.listFiles()?.toList() ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= maxBytes * 2 / 3) break
            total -= f.length(); f.delete()
        }
    }

    /** Light/dark mode forced for the render running on this thread (null = phone's current mode). */
    private val forcedNight = ThreadLocal<Boolean?>()
    /** Size of adaptive foregrounds inside the shape, for the render running on this thread. */
    private val forcedScale = ThreadLocal<Float?>()
    /** "Shape every icon" of the theme, for the render running on this thread. */
    private val forcedAll = ThreadLocal<Boolean?>()

    private fun <T> withLook(look: IconLook, night: Boolean?, block: () -> T): T {
        val n = forcedNight.get(); val s = forcedScale.get(); val a = forcedAll.get()
        forcedNight.set(night); forcedScale.set(look.scale); forcedAll.set(look.shapeAll)
        return try { block() } finally { forcedNight.set(n); forcedScale.set(s); forcedAll.set(a) }
    }

    /** Full-quality bitmap for export (not cached). [night]: draw pack icons in light/dark mode. */
    fun renderForExport(src: IconSrc, sizePx: Int, look: IconLook = IconLook.PLAIN, night: Boolean? = null): Bitmap? = withLook(look, night) {
        runCatching { if (look.tile != null) renderTile(src, sizePx, look.shape, look.tile) else render(src, sizePx, look.shape) }.getOrNull()
    }

    /**
     * A picture that can stand in for [src] in a theme with this [look], for when its icon pack goes
     * away: with flat tiles only the symbol (the tile is drawn again behind it).
     */
    fun standIn(src: IconSrc, sizePx: Int, look: IconLook): Bitmap? = withLook(look, false) {
        runCatching { if (look.tile != null) symbol(src, sizePx, tinted = look.tile.glyph != null) else render(src, sizePx, look.shape) }.getOrNull()
    }

    private val tones = java.util.concurrent.ConcurrentHashMap<String, PackTone>()

    /** Tone of a pack's icons in light mode, from a few of them. */
    suspend fun packTone(pkg: String): PackTone = tones[pkg] ?: withContext(Dispatchers.IO) {
        val pack = packs.load(pkg) ?: return@withContext PackTone.MIXED
        val names = pack.icons.let { all -> if (all.size <= 16) all else List(16) { all[it * all.size / 16] } }
        var white = 0; var black = 0; var n = 0
        for (name in names) {
            val b = renderForExport(IconSrc.Pack(pkg, name), 32, IconLook.PLAIN, night = false) ?: continue
            val px = IntArray(32 * 32).also { b.getPixels(it, 0, 32, 0, 0, 32, 32) }.filter { (it ushr 24) > 128 }
            if (px.isEmpty()) continue
            n++
            val lum = px.map { (((it shr 16) and 255) * 3 + ((it shr 8) and 255) * 6 + (it and 255)) / 10 }
            if (lum.count { it > 215 } > px.size * 0.85) white++
            if (lum.count { it < 45 } > px.size * 0.85) black++
        }
        when {
            n >= 3 && white >= n * 0.7 -> PackTone.WHITE
            n >= 3 && black >= n * 0.7 -> PackTone.BLACK
            else -> PackTone.MIXED
        }.also { tones[pkg] = it }
    }

    // ---------------------------------------------------------------- flat tiles

    /**
     * Flat tile: the icon's symbol on a plain plate in the theme's shape ("Launcher default" =
     * square). A white-glyph pack + a colour gives Windows-Phone-like tiles; full-colour icons
     * give up their own background (the logo is cut out). A per-icon plate colour or size
     * (Adjust) wins over the theme's; apps the pack lacks use their own symbol.
     */
    private fun renderTile(src0: IconSrc, s: Int, shape: IconShape, tile: FlatTile): Bitmap? {
        var src = src0; var k = fgScale(); var plateColour = tile.plate
        if (src is IconSrc.Adjusted) { k *= src.scale; src.bgColor?.let { plateColour = it }; src = src.base }
        if (src is IconSrc.Generated) src = IconSrc.App(src.packageName, src.activityName)
        val plate = if (shape == IconShape.DEFAULT) IconShape.SQUARE else shape
        // A photo from the gallery has no symbol: it fills the tile.
        if (src is IconSrc.FileImage) decode(src.path, s)?.takeIf { isPhoto(it) }?.let { return clipTo(it, plate) }
        val sym = symbol(src, s, tinted = tile.glyph != null) ?: return null
        val path = plate.path(s.toFloat())
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = plateColour })
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            tile.glyph?.let { colorFilter = android.graphics.PorterDuffColorFilter(it, PorterDuff.Mode.SRC_IN) }
        }
        val side = s * k; val off = (s - side) / 2f
        c.save(); c.clipPath(path)
        c.drawBitmap(sym, null, RectF(off, off, off + side, off + side), p)
        c.restore()
        return out
    }

    /**
     * The icon's symbol on a transparent background, framed like the icon ([s] x [s]):
     * transparent pack icons as they are; adaptive icons their themed-icon symbol ([tinted]) or
     * foreground; icons with their own background the logo cut out of it (own colours kept).
     */
    private fun symbol(src: IconSrc, s: Int, tinted: Boolean): Bitmap? {
        val d = drawable(src) ?: return null
        if (d is AdaptiveIconDrawable) {
            val mono = if (Build.VERSION.SDK_INT >= 33 && tinted) d.monochrome else null
            (mono ?: d.foreground)?.let { layer ->
                val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
                val inset = s / 4
                layer.setBounds(-inset, -inset, s + inset, s + inset)
                layer.draw(Canvas(out))
                if (mono != null) return out
                // A foreground covering most of the icon is a picture, not a symbol.
                val px = IntArray(s * s).also { out.getPixels(it, 0, s, 0, 0, s, s) }
                if (px.count { (it ushr 24) > 128 } <= s * s * 0.45) return out
            }
            val full = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val inset = s / 4
            val fc = Canvas(full)
            d.background?.let { it.setBounds(-inset, -inset, s + inset, s + inset); it.draw(fc) }
            d.foreground?.let { it.setBounds(-inset, -inset, s + inset, s + inset); it.draw(fc) }
            return cutLogo(full)
        }
        return cutLogo(d.toBitmap(s, s, Bitmap.Config.ARGB_8888))
    }

    /** [b] with its own background removed when it has one (only the logo kept); else [b]. */
    private fun cutLogo(b: Bitmap): Bitmap {
        val s = b.width
        val px = IntArray(s * s).also { b.getPixels(it, 0, s, 0, 0, s, s) }
        val cut = PackLookAnalyzer.cutLogo(px, s) ?: return b
        return Bitmap.createBitmap(cut, s, s, Bitmap.Config.ARGB_8888)
    }

    private fun decode(path: String, s: Int): Bitmap? = BitmapFactory.decodeFile(path)?.let {
        if (it.width == s && it.height == s) it else Bitmap.createScaledBitmap(it, s, s, true)
    }

    /** A full square picture (all four corners solid), not an icon with its own outline. */
    private fun isPhoto(b: Bitmap): Boolean {
        val e = b.width - 1 - b.width / 40; val o = b.width / 40
        return listOf(b.getPixel(o, o), b.getPixel(e, o), b.getPixel(o, e), b.getPixel(e, e)).all { (it ushr 24) > 200 }
    }

    private fun render(src: IconSrc, sizePx: Int, shape: IconShape): Bitmap? = when (src) {
        // Your own pictures follow the theme's shape; pictures with an outline of their own keep it.
        is IconSrc.FileImage -> decode(src.path, sizePx)?.let { if (isPhoto(it)) clipTo(it, shape) else it }
        is IconSrc.Generated -> renderGenerated(src, sizePx, shape)
        is IconSrc.Adjusted -> renderAdjusted(src, sizePx, shape)
        else -> drawable(src)?.let { d ->
            if (shape != IconShape.DEFAULT && d is AdaptiveIconDrawable) renderAdaptive(d, sizePx, shape)
            else d.toBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).let {
                // "Apply the shape to every icon": cut ordinary (non-adaptive) icons too.
                if (forcedAll.get() == true && shape != IconShape.DEFAULT) clipTo(zoom(it, fgScale()), shape) else it
            }
        }
    }

    private fun packBitmap(pack: String, name: String?, s: Int): Bitmap? =
        name?.let { drawable(IconSrc.Pack(pack, it))?.toBitmap(s, s, Bitmap.Config.ARGB_8888) }

    private val looks = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<PackLook>>()

    /** Two-tone look of a pack (plate + glyph colours, shape), learned from its icons; null if it has none. */
    fun packLook(pack: LoadedPack): PackLook? = looks.getOrPut("${pack.packageName}@${pack.versionCode}#${forcedNight.get()}") {
        val s = 64
        val samples = pack.byComponent.values.distinct().take(40).mapNotNull { name ->
            drawable(IconSrc.Pack(pack.packageName, name))?.let { d ->
                runCatching {
                    val b = d.toBitmap(s, s, Bitmap.Config.ARGB_8888)
                    IntArray(s * s).also { b.getPixels(it, 0, s, 0, 0, s, s) }
                }.getOrNull()
            }
        }
        java.util.Optional.ofNullable(PackLookAnalyzer.analyze(samples, s))
    }.orElse(null)

    /**
     * The app's single-colour symbol (the layer Android 13 uses for themed icons), else its
     * adaptive foreground when that is a symbol and not a full picture. Only alpha is used.
     */
    private fun glyphBitmap(app: IconSrc.App, s: Int): Bitmap? {
        val d = drawable(app) ?: return null
        if (d is AdaptiveIconDrawable) {
            val mono = if (Build.VERSION.SDK_INT >= 33) d.monochrome else null
            val layer = mono ?: d.foreground
            if (layer != null) {
                val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
                val inset = s / 4
                layer.setBounds(-inset, -inset, s + inset, s + inset)
                layer.draw(Canvas(out))
                if (mono != null) return out
                // A foreground covering most of the icon is a picture, not a symbol.
                val px = IntArray(s * s).also { out.getPixels(it, 0, s, 0, 0, s, s) }
                if (px.count { (it ushr 24) > 128 } <= s * s * 0.45) return out
            }
        }
        // No symbol layer: cut the logo out of the normal icon (what stands out from its background).
        val full = render(app, s, IconShape.SQUARE) ?: return null
        val px = IntArray(s * s).also { full.getPixels(it, 0, s, 0, 0, s, s) }
        val cut = PackLookAnalyzer.cutLogo(px, s) ?: return null
        return Bitmap.createBitmap(cut, s, s, Bitmap.Config.ARGB_8888)
    }

    private fun fgScale(): Float = (forcedScale.get() ?: 1f).coerceIn(0.5f, 1.5f)

    /** [b] scaled by [k] about its centre, on a canvas of the same size. */
    private fun zoom(b: Bitmap, k: Float): Bitmap {
        if (k == 1f) return b
        val s = b.width
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val side = s * k; val off = (s - side) / 2f
        Canvas(out).drawBitmap(b, null, RectF(off, off, off + side, off + side), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return out
    }

    /** Keeps only the part of [b] inside [shape]. */
    private fun clipTo(b: Bitmap, shape: IconShape): Bitmap {
        if (shape == IconShape.DEFAULT) return b
        val s = b.width
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.drawPath(shape.path(s.toFloat()), p)
        p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        c.drawBitmap(b, 0f, 0f, p)
        return out
    }

    /**
     * An icon for an app the pack doesn't cover, made to look like the pack:
     *  - two-tone packs (e.g. a white glyph on a dark circle): a plate in the pack's colour and
     *    shape (or the theme's shape) with the app's own symbol in the pack's glyph colour;
     *  - packs with a style kit: the app icon scaled, masked and placed on the pack's back plate;
     *  - otherwise the app icon in the theme's shape.
     */
    private fun renderGenerated(src: IconSrc.Generated, s: Int, shape: IconShape): Bitmap? {
        val pack = kotlinx.coroutines.runBlocking { packs.load(src.pack) }
        val appSrc = IconSrc.App(src.packageName, src.activityName)
        val look = pack?.let { packLook(it) }
        if (look != null) {
            val plateShape = if (shape != IconShape.DEFAULT) shape else look.shape
            // A monochrome layer's symbol spans ~61% of the icon at normal size.
            val gs = (s * look.glyphSize / 0.61f).toInt().coerceIn(s / 3, (s * 1.3f).toInt())
            val glyph = glyphBitmap(appSrc, gs)
            if (glyph != null) {
                val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                val plateSide = if (shape != IconShape.DEFAULT) s.toFloat() else s * look.plateSize
                val inset = (s - plateSide) / 2f
                c.save(); c.translate(inset, inset)
                c.drawPath(plateShape.path(plateSide), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = look.plate })
                c.restore()
                val gp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = android.graphics.PorterDuffColorFilter(look.glyph, PorterDuff.Mode.SRC_IN)
                }
                c.drawBitmap(glyph, (s - gs) / 2f, (s - gs) / 2f, gp)
                return out
            }
        }
        if (pack == null || !pack.hasStyle) return render(appSrc, s, if (shape == IconShape.DEFAULT) IconShape.SQUIRCLE else shape)
        return renderStyleKit(src, pack, appSrc, s, shape)?.let { clipTo(it, shape) }
    }

    /** Launcher-style fallback: app icon scaled, cut by the mask, on the back plate, overlay on top. */
    private fun renderStyleKit(src: IconSrc.Generated, pack: LoadedPack, appSrc: IconSrc.App, s: Int, shape: IconShape): Bitmap? {
        val scale = pack.scale
        val inner = (s * scale).toInt().coerceAtLeast(8)
        val icon = render(appSrc, inner, shape) ?: return null
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val off = (s - inner) / 2f
        c.drawBitmap(icon, off, off, null)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        packBitmap(src.pack, pack.mask, s)?.let {
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT); c.drawBitmap(it, 0f, 0f, paint)
        }
        if (pack.backs.isNotEmpty()) {
            val back = pack.backs[Math.floorMod(src.packageName.hashCode(), pack.backs.size)]
            packBitmap(src.pack, back, s)?.let {
                paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OVER); c.drawBitmap(it, 0f, 0f, paint)
            }
        }
        packBitmap(src.pack, pack.upon, s)?.let { paint.xfermode = null; c.drawBitmap(it, 0f, 0f, paint) }
        return out
    }

    /** Resized icon, optionally on a plate in the theme's shape. */
    private fun renderAdjusted(src: IconSrc.Adjusted, s: Int, shape: IconShape): Bitmap? {
        val inner = (s * src.scale).toInt().coerceIn(8, s * 2)
        val icon = render(src.base, inner, shape) ?: return null
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        src.bgColor?.let { color ->
            val plate = if (shape == IconShape.DEFAULT) IconShape.SQUIRCLE else shape
            c.drawPath(plate.path(s.toFloat()), Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        }
        val off = (s - inner) / 2f
        c.drawBitmap(icon, off, off, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /**
     * Draws an adaptive icon's own layers into [shape] instead of the launcher's mask.
     * Layers are 108dp with the visible 72dp in the middle, so they extend 1/4 beyond each edge.
     */
    private fun renderAdaptive(d: AdaptiveIconDrawable, s: Int, shape: IconShape): Bitmap {
        val layers = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val lc = Canvas(layers)
        val inset = s / 4
        d.background?.let { it.setBounds(-inset, -inset, s + inset, s + inset); it.draw(lc) }
        d.foreground?.let {
            // The foreground can be drawn bigger or smaller inside the shape (theme setting).
            val side = s * 1.5f * fgScale(); val off = ((s - side) / 2f).toInt()
            it.setBounds(off, off, s - off, s - off)
            it.draw(lc)
        }
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        c.drawPath(shape.path(s.toFloat()), paint)                  // anti-aliased mask
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)  // keep layers only inside it
        c.drawBitmap(layers, 0f, 0f, paint)
        layers.recycle()
        return out
    }

    @SuppressLint("DiscouragedApi")
    fun drawable(src: IconSrc): Drawable? = when (src) {
        is IconSrc.App -> try {
            pm.getActivityIcon(ComponentName(src.packageName, src.activityName))
        } catch (_: Exception) {
            runCatching { pm.getApplicationIcon(src.packageName) }.getOrNull()
        }
        is IconSrc.Pack -> {
            val res = packs.resourcesFor(src.pack, forcedNight.get())
            val id = packs.cached(src.pack)?.drawableId(src.drawable)
                ?: res?.getIdentifier(src.drawable, "drawable", src.pack)?.takeIf { it != 0 }
                ?: res?.getIdentifier(src.drawable, "mipmap", src.pack)
                ?: 0
            if (res == null || id == 0) null else ResourcesCompat.getDrawable(res, id, null)
        }
        is IconSrc.FileImage -> File(src.path).takeIf { it.exists() }?.let {
            android.graphics.drawable.BitmapDrawable(context.resources, BitmapFactory.decodeFile(it.path))
        }
        is IconSrc.Generated, is IconSrc.Adjusted -> render(src, 192, IconShape.DEFAULT)
            ?.let { android.graphics.drawable.BitmapDrawable(context.resources, it) }
    }

    /** Dark mode or the wallpaper colours changed: icons on screen are drawn again if they differ. */
    fun lookChanged() {
        val before = lookStamps["now"]
        lookStamps.clear()
        if (before != null && before != lookStamp(null)) { packs.forgetResources(); looks.clear(); _epoch.value++ }
    }

    /** An app or pack was updated or removed: its pictures are drawn again. */
    fun forget(pkg: String) {
        stamps.remove(pkg); tones.remove(pkg); packs.forget(pkg)
        looks.keys.removeAll { it.startsWith("$pkg@") }
        _epoch.value++
    }

    private companion object {
        /** Raise when icons are drawn differently, so pictures kept from older versions are not used. */
        const val DRAWING = 2
    }
}

/** Shapes adaptive icons can be cut into (launchers on ColorOS/OxygenOS can't change it). */
enum class IconShape(val label: String) {
    DEFAULT("Launcher default"),
    CIRCLE("Circle"),
    SQUIRCLE("Squircle"),
    ROUNDED("Rounded square"),
    TEARDROP("Teardrop"),
    SQUARE("Square"),
    HEXAGON("Hexagon"),
    FLOWER("Flower"),
    LEAF("Leaf"),
    PEBBLE("Pebble");

    fun path(s: Float): Path = Path().apply {
        val r = RectF(0f, 0f, s, s)
        when (this@IconShape) {
            HEXAGON, FLOWER, LEAF, PEBBLE -> {
                // Drawn from the same outline the live export uses (100x100 box).
                addPath(androidx.core.graphics.PathParser.createPathFromPathData(
                    com.iconforge.app.export.ShapePaths.svg(name)!!))
                transform(android.graphics.Matrix().apply { setScale(s / 100f, s / 100f) })
            }
            DEFAULT, SQUARE -> addRect(r, Path.Direction.CW)
            CIRCLE -> addOval(r, Path.Direction.CW)
            ROUNDED -> addRoundRect(r, s * 0.22f, s * 0.22f, Path.Direction.CW)
            TEARDROP -> {
                val big = s / 2; val small = s * 0.12f
                // corners: top-left, top-right, bottom-right (small), bottom-left
                addRoundRect(r, floatArrayOf(big, big, big, big, small, small, big, big), Path.Direction.CW)
            }
            SQUIRCLE -> {
                // superellipse |x|^n + |y|^n = 1
                val n = 4.0; val h = s / 2
                for (i in 0..360) {
                    val t = Math.toRadians(i.toDouble())
                    val c = Math.cos(t); val sn = Math.sin(t)
                    val x = h + h * Math.signum(c) * Math.pow(Math.abs(c), 2 / n)
                    val y = h + h * Math.signum(sn) * Math.pow(Math.abs(sn), 2 / n)
                    if (i == 0) moveTo(x.toFloat(), y.toFloat()) else lineTo(x.toFloat(), y.toFloat())
                }
                close()
            }
        }
    }

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
