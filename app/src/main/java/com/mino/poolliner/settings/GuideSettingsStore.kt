package com.mino.poolliner.settings

import android.content.Context

/** Small dependency-free persistent settings store for the first implementation phase. */
class GuideSettingsStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = preferences.getBoolean(KEY_ENABLED, true)
        set(value) { preferences.edit().putBoolean(KEY_ENABLED, value).apply() }

    var opacity: Float
        get() = preferences.getFloat(KEY_OPACITY, 0.76f).coerceIn(0.1f, 1f)
        set(value) { preferences.edit().putFloat(KEY_OPACITY, value.coerceIn(0.1f, 1f)).apply() }

    var thickness: Float
        get() = preferences.getFloat(KEY_THICKNESS, 3f).coerceIn(1f, 8f)
        set(value) { preferences.edit().putFloat(KEY_THICKNESS, value.coerceIn(1f, 8f)).apply() }

    var isPersian: Boolean
        get() = preferences.getBoolean(KEY_LANGUAGE, true)
        set(value) { preferences.edit().putBoolean(KEY_LANGUAGE, value).apply() }

    private companion object {
        const val FILE_NAME = "mino_guide_settings"
        const val KEY_ENABLED = "guide_enabled"
        const val KEY_OPACITY = "guide_opacity"
        const val KEY_THICKNESS = "guide_thickness"
        const val KEY_LANGUAGE = "language_persian"
    }
}
