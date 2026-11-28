package com.shreyash.orbitclock

import android.content.Context

object Prefs {
    const val THEME_SYSTEM = 0
    const val THEME_LIGHT = 1
    const val THEME_DARK = 2

    private const val FILE = "orbit_clock"
    private const val KEY_THEME = "theme"
    private const val KEY_FPS = "high_fps"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun theme(ctx: Context): Int = prefs(ctx).getInt(KEY_THEME, THEME_SYSTEM)
    fun setTheme(ctx: Context, value: Int) = prefs(ctx).edit().putInt(KEY_THEME, value).apply()

    /** 60fps when on, 30fps when off. Off is noticeably kinder to the battery. */
    fun highFrameRate(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_FPS, true)
    fun setHighFrameRate(ctx: Context, value: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_FPS, value).apply()
}
