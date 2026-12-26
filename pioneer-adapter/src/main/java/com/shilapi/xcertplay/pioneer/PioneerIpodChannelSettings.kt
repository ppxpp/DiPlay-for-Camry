package com.shilapi.xcertplay.pioneer

import android.content.Context

/**
 * Persisted Camry media channel choice: the native iPod source (203, default) or the legacy
 * WeCarFlow path (300). The cached value lets the shared audio policy read the choice from
 * threads that have no Context; it starts with the safe production default (iPod enabled).
 */
object PioneerIpodChannelSettings {
    private const val PREFS = "pioneer-ipod-channel"
    private const val ENABLED = "use_ipod_channel"

    @Volatile private var cached = true

    /** True (default) = route DiPlay media through the iPod 203 channel; false = keep WeCarFlow. */
    fun enabled(context: Context): Boolean {
        val value = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(ENABLED, true)
        cached = value
        return value
    }

    /** The last preference read on this process, without a Context. */
    fun cached(): Boolean = cached

    fun setEnabled(context: Context, enabled: Boolean) {
        cached = enabled
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(ENABLED, enabled).apply()
    }
}
