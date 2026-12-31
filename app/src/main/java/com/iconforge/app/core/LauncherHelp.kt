package com.iconforge.app.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** How an installed icon pack is switched on, for the launcher that is used on this phone. */
object LauncherHelp {
    /** [canUse]: this launcher can use icon packs at all. */
    data class Help(val launcher: String, val steps: List<String>, val note: String? = null, val canUse: Boolean = true)

    /** Package of the launcher the Home button opens; null when none is chosen. */
    fun current(ctx: Context): String? {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        @Suppress("DEPRECATION")
        val r = runCatching { ctx.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY) }.getOrNull()
        return r?.activityInfo?.packageName?.takeIf { it != "android" }
    }

    fun of(launcher: String?, theme: String): Help {
        val p = launcher.orEmpty()
        return when {
            p == "com.android.launcher" || p == "net.oneplus.launcher" || p == "com.oppo.launcher" -> Help(
                "ColorOS / OxygenOS",
                listOf("Hold an empty spot on the home screen", "Tap Icons (or Wallpapers & style, then Icons)", "Pick \"$theme\" and tap Apply"),
                "Still seeing the old icons? Pick another icon pack there, then this one again.",
            )
            p.startsWith("com.teslacoilsw.launcher") -> Help(
                "Nova", listOf("Hold an empty spot on the home screen, tap Settings", "Look & feel, then Icon style", "Icon theme: pick \"$theme\""))
            p.startsWith("app.lawnchair") || p.startsWith("ch.deletescape.lawnchair") -> Help(
                "Lawnchair", listOf("Hold an empty spot on the home screen, tap Home settings", "General, then Icon style", "Icon pack: pick \"$theme\""))
            p.startsWith("ginlemon.flower") -> Help(
                "Smart Launcher", listOf("Hold an empty spot on the home screen, tap Settings", "Icon appearance, then Icon pack", "Pick \"$theme\""))
            p.startsWith("bitpit.launcher") -> Help(
                "Niagara", listOf("Open the Niagara settings", "Look, then Icon pack", "Pick \"$theme\""))
            p == "com.sec.android.app.launcher" -> Help(
                "One UI", listOf("Install Good Lock from the Galaxy Store, and Theme Park in it", "Theme Park, then Icon", "Pick \"$theme\" as the icon pack"))
            p == "com.google.android.apps.nexuslauncher" -> Help(
                "Pixel Launcher", listOf("Install a launcher that can use icon packs, such as Lawnchair or Nova", "Set it as your home app", "Pick \"$theme\" in its icon settings"),
                "The Pixel Launcher can't use icon packs.", canUse = false)
            else -> Help(
                "your launcher", listOf("Open your launcher's settings", "Look for Icons, Icon pack or Icon theme", "Pick \"$theme\""),
                "No such setting? Then your launcher can't use icon packs. Nova, Lawnchair, Smart Launcher and Niagara can.")
        }
    }
}
