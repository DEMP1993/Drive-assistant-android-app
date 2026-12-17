package com.mapsbledisplay

import android.content.Context

/** Was die App darf. Alles ist von Haus aus an (empfohlen). */
object AppSettings {

    enum class Feature(val key: String) {
        NAVIGATION("navigation"),
        MUSIC("music"),
        NAV_END("nav_end"),
        AUTO_CONNECT("auto_connect"),
        BACKGROUND("background")
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun isOn(context: Context, feature: Feature): Boolean =
        prefs(context).getBoolean(feature.key, true)

    fun set(context: Context, feature: Feature, on: Boolean) =
        prefs(context).edit().putBoolean(feature.key, on).apply()
}
