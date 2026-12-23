package com.mymusic.server

import android.content.Context

/** Small app preferences that are not part of the shared Rust settings file. */
object Prefs {
    private const val FILE = "hometunes_prefs"
    private const val KEY_AUTO_START = "auto_start"
    private const val KEY_HAS_FOLDER = "has_folder"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun isAutoStartEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_START, false)

    fun setAutoStartEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_START, enabled).apply()
    }

    fun hasFolder(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HAS_FOLDER, false)

    fun setHasFolder(context: Context, hasFolder: Boolean) {
        prefs(context).edit().putBoolean(KEY_HAS_FOLDER, hasFolder).apply()
    }
}
