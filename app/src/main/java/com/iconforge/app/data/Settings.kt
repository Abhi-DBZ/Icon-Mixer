package com.iconforge.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Small app preferences, exposed as StateFlows for Compose. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun int(key: String, def: Int) = MutableStateFlow(prefs.getInt(key, def))
    private fun bool(key: String, def: Boolean) = MutableStateFlow(prefs.getBoolean(key, def))

    private val _themeMode = int("themeMode", MODE_SYSTEM)
    private val _pureBlack = bool("pureBlack", false)
    private val _dynamicColor = bool("dynamicColor", true)
    private val _seedColor = int("seedColor", DEFAULT_SEED)
    private val _activeTheme = MutableStateFlow(prefs.getLong("activeTheme", 0L))
    private val _notifyNewApps = bool("notifyNewApps", true)
    private val _editorList = bool("editorList", false)
    private val _autoUpdatePack = bool("autoUpdatePack", true)
    private val _autoUpdateCheck = bool("autoUpdateCheck", true)
    private val _tourDone = bool("tourDone", false)
    private val _notifAsked = bool("notifAsked", false)
    private val _dockApps = MutableStateFlow((prefs.getString("dockApps", "") ?: "").split('|').filter { it.isNotEmpty() })
    private val _updatedPacks = MutableStateFlow(prefs.getStringSet("updatedPacks", emptySet())!!.toSet())

    val themeMode: StateFlow<Int> = _themeMode
    val pureBlack: StateFlow<Boolean> = _pureBlack
    val dynamicColor: StateFlow<Boolean> = _dynamicColor
    /** App colour (ARGB) used when [dynamicColor] is off or not available (Android < 12). */
    val seedColor: StateFlow<Int> = _seedColor
    val activeTheme: StateFlow<Long> = _activeTheme
    val notifyNewApps: StateFlow<Boolean> = _notifyNewApps
    /** Theme editor shows a list instead of a grid. */
    val editorList: StateFlow<Boolean> = _editorList
    /** Rebuild + update the installed pack by itself when new apps get icons. */
    val autoUpdatePack: StateFlow<Boolean> = _autoUpdatePack
    /** The question about notifications was shown (once, after the first theme). */
    val notifAsked: StateFlow<Boolean> = _notifAsked
    fun setNotifAsked() { _notifAsked.value = true; prefs.edit().putBoolean("notifAsked", true).apply() }
    /** Apps in the dock of the home-screen preview (component keys); empty = phone, messages, browser, camera. */
    val dockApps: StateFlow<List<String>> = _dockApps
    fun setDockApps(v: List<String>) { _dockApps.value = v; prefs.edit().putString("dockApps", v.joinToString("|")).apply() }
    /** Icon packs updated since the user last looked: Home offers their new icons. */
    val updatedPacks: StateFlow<Set<String>> = _updatedPacks
    @Synchronized fun setPackUpdated(pkg: String, on: Boolean) {
        val v = if (on) _updatedPacks.value + pkg else _updatedPacks.value - pkg
        if (v != _updatedPacks.value) { _updatedPacks.value = v; prefs.edit().putStringSet("updatedPacks", v).apply() }
    }
    /** Look for a new Icon Mixer release on GitHub on opening the app and every few hours. */
    val autoUpdateCheck: StateFlow<Boolean> = _autoUpdateCheck
    /** The three-page intro has been seen. */
    val tourDone: StateFlow<Boolean> = _tourDone
    fun setTourDone(v: Boolean) { _tourDone.value = v; prefs.edit().putBoolean("tourDone", v).apply() }

    fun setThemeMode(v: Int) { _themeMode.value = v; prefs.edit().putInt("themeMode", v).apply() }
    fun setPureBlack(v: Boolean) { _pureBlack.value = v; prefs.edit().putBoolean("pureBlack", v).apply() }
    /** Picks a fixed app colour (turns wallpaper colours off). */
    fun setSeedColor(v: Int) {
        _seedColor.value = v; prefs.edit().putInt("seedColor", v).apply()
        setDynamicColor(false)
    }
    fun setDynamicColor(v: Boolean) { _dynamicColor.value = v; prefs.edit().putBoolean("dynamicColor", v).apply() }
    fun setActiveTheme(v: Long) { _activeTheme.value = v; prefs.edit().putLong("activeTheme", v).apply() }
    fun setNotifyNewApps(v: Boolean) { _notifyNewApps.value = v; prefs.edit().putBoolean("notifyNewApps", v).apply() }
    fun setAutoUpdatePack(v: Boolean) { _autoUpdatePack.value = v; prefs.edit().putBoolean("autoUpdatePack", v).apply() }
    fun setAutoUpdateCheck(v: Boolean) { _autoUpdateCheck.value = v; prefs.edit().putBoolean("autoUpdateCheck", v).apply() }
    var lastUpdateCheck: Long
        get() = prefs.getLong("lastUpdateCheck", 0L)
        set(v) { prefs.edit().putLong("lastUpdateCheck", v).apply() }
    /** Last app version the background check notified about (one notification per release). */
    var notifiedUpdate: String
        get() = prefs.getString("notifiedUpdate", "") ?: ""
        set(v) { prefs.edit().putString("notifiedUpdate", v).apply() }
    /** Last app version whose "What's new" sheet popped up by itself (once per version). */
    var shownUpdate: String
        get() = prefs.getString("shownUpdate", "") ?: ""
        set(v) { prefs.edit().putString("shownUpdate", v).apply() }
    fun setEditorList(v: Boolean) { _editorList.value = v; prefs.edit().putBoolean("editorList", v).apply() }

    var changedPackagesSeq: Int
        get() = prefs.getInt("changedSeq", 0)
        set(v) { prefs.edit().putInt("changedSeq", v).apply() }
    /** The phone's boot number [changedPackagesSeq] belongs to: Android starts counting again at every restart. */
    var changedPackagesBoot: Int
        get() = prefs.getInt("changedBoot", -1)
        set(v) { prefs.edit().putInt("changedBoot", v).apply() }
    /** Theme mode last handed to Android for the start screen (-1 = never). */
    var systemNightMode: Int
        get() = prefs.getInt("systemNight", -1)
        set(v) { prefs.edit().putInt("systemNight", v).apply() }

    companion object {
        /** The app icon's indigo. */
        const val DEFAULT_SEED = 0xFF3D4FC4.toInt()
        const val MODE_SYSTEM = 0
        const val MODE_LIGHT = 1
        const val MODE_DARK = 2
    }
}
