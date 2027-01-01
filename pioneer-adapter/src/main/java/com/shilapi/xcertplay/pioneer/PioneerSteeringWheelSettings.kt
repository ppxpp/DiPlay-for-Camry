package com.shilapi.xcertplay.pioneer

import android.content.Context

/**
 * Per-key switches for the steering-wheel keys received through the Pioneer key_manager.
 * PhoneWindowManager forwards key codes 284..999 to key_manager; the router maps these five.
 * Reads are live so no CarPlay reconnect is needed.
 */
object PioneerSteeringWheelSettings {
    private const val PREFS = "pioneer-steering-wheel"

    enum class Key(val id: String, val keyCode: Int, val aliases: Set<Int> = emptySet()) {
        PREVIOUS("previous", 555, setOf(88)),
        NEXT("next", 554, setOf(87)),
        PLAY_PAUSE("play_pause", 567, setOf(85, 79, 126, 127)),
        PHONE("phone", 561),
        SIRI("siri", 570, setOf(231)),
        ;

        fun matches(code: Int): Boolean = code == keyCode || code in aliases
    }

    fun enabled(context: Context, key: Key): Boolean =
        preferences(context).getBoolean(key.id, true)

    fun setEnabled(context: Context, key: Key, enabled: Boolean) {
        preferences(context).edit().putBoolean(key.id, enabled).apply()
    }

    /** Whether [keyCode] may be consumed; key codes outside the router's mapping keep existing behavior. */
    fun enabled(context: Context, keyCode: Int): Boolean {
        val key = Key.entries.firstOrNull { it.matches(keyCode) } ?: return true
        return enabled(context, key)
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
