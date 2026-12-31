"""Writes ui/AppIcons.kt: the app's icons as vector paths, taken from Google's Material Symbols
Rounded font (weight 300, 24 dp). Filled versions are used only for what is switched on.

    python -B tool/make_symbols.py <material_symbols_icons package folder>

The folder is the "material_symbols_icons" pub package (it holds the variable font and the names).
"""
import glob
import os
import re
import sys

from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont

SYM = sys.argv[1]
OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "java", "com", "iconforge", "app", "ui", "AppIcons.kt")

# Kotlin name: (symbol, mirrored for right-to-left)
ICONS = {
    "Add": "add", "AddPhoto": "add_photo_alternate", "Android": "android", "ArrowBack": ("arrow_back", True),
    "ArrowForward": ("arrow_forward", True), "AutoFix": "wand_stars", "Bell": "notifications_active", "Block": "block",
    "Category": "category", "Check": "check", "CheckCircle": "check_circle", "ChevronRight": ("chevron_right", True),
    "Close": "close", "Code": "code", "Contrast": "contrast", "Copy": "content_copy", "Crop": "crop", "DarkMode": "dark_mode",
    "Default": "auto_awesome", "Delete": "delete", "Dock": "dock_to_bottom", "DoneAll": "done_all", "Download": "download",
    "Edit": "edit", "ExpandLess": "keyboard_arrow_up", "ExpandMore": "keyboard_arrow_down", "Folder": "folder_open",
    "FolderZip": "folder_zip", "Grid": "grid_view", "HideImage": "hide_image", "Home": "home", "Image": "image",
    "ImageSearch": "image_search", "Info": "info", "Insights": "insights", "Install": "install_mobile", "Layers": "layers",
    "LightMode": "light_mode", "List": ("view_list", True), "MoreHoriz": "more_horiz", "MoreVert": "more_vert", "Original": "history",
    "OpenInNew": ("open_in_new", True), "Palette": "palette", "Refresh": "refresh", "Remove": "do_not_disturb_on", "RemoveDone": "remove_done",
    "Rename": "drive_file_rename_outline", "Reset": "restart_alt", "School": "school", "Search": "search",
    "SelectAll": "select_all", "Settings": "settings", "Share": "share", "Swap": "swap_horiz", "Sync": "sync",
    "SystemUpdate": "system_update", "Tune": "tune", "Undo": ("undo", True), "Update": "update", "Visibility": "visibility",
    "Wallpaper": "wallpaper", "Warning": "warning",
}
FILLED = ["Home", "Category", "Palette", "Settings"]

codes = {n: int(c, 16) for n, c in re.findall(
    r"IconData (\w+)_rounded\s*=\s*IconData\(\s*(0x[0-9a-f]+)",
    open(os.path.join(SYM, "lib", "symbols.dart"), encoding="utf8").read())}
FONT = [f for f in glob.glob(os.path.join(SYM, "**", "*ounded*.ttf"), recursive=True)][0]


def paths(fill, names):
    font = instantiateVariableFont(TTFont(FONT), {"wght": 300, "FILL": fill, "GRAD": 0, "opsz": 24})
    glyphs, cmap, k = font.getGlyphSet(), font.getBestCmap(), 24 / font["head"].unitsPerEm
    asc = 24  # the glyph box is the em square: y runs from 0 (bottom) to 24 (top)
    out = {}
    for n in names:
        v = ICONS[n]
        glyph = cmap[codes[v[0] if isinstance(v, tuple) else v]]
        pen = SVGPathPen(glyphs, ntos=lambda x: f"{x:.2f}".rstrip("0").rstrip(".") or "0")
        glyphs[glyph].draw(TransformPen(pen, (k, 0, 0, -k, 0, asc)))
        out[n] = pen.getCommands()
    return out


thin, full = paths(0, ICONS), paths(1, FILLED)
lines = ["""package com.iconforge.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Every icon the app shows: Google Material Symbols Rounded, weight 300. The *On versions are
 * filled, for what is switched on (the current tab). Written by tool/make_symbols.py.
 */
object AppIcons {
    private fun icon(name: String, path: String, mirror: Boolean = false): Lazy<ImageVector> = lazy(LazyThreadSafetyMode.NONE) {
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = mirror)
            .addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()
    }
"""]
for n, d in sorted({**thin, **{f + "On": full[f] for f in FILLED}}.items()):
    v = ICONS.get(n) or ICONS[n[:-2]]
    lines.append(f'    val {n}: ImageVector by icon("{n}", "{d}"{", mirror = true" if isinstance(v, tuple) else ""})')
lines.append("}\n")
open(OUT, "w", encoding="utf8", newline="\n").write("\n".join(lines))
print(len(thin) + len(full), "icons", os.path.getsize(OUT) // 1024, "KB")
