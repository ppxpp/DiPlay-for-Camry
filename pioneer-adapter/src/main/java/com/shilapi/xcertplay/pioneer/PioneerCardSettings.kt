package com.shilapi.xcertplay.pioneer

import android.content.Context

/** Per-item switches for the Fengyun Yuexiang desktop card; reads are live. */
object PioneerCardSettings {
    private const val PREFS = "pioneer-card"
    private const val SHOW_EXPRESSION = "show_expression"
    private const val SHOW_CARPLAY_STATUS = "show_carplay_status"

    fun showExpression(context: Context): Boolean =
        prefs(context).getBoolean(SHOW_EXPRESSION, true)

    fun setShowExpression(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(SHOW_EXPRESSION, enabled).apply()
    }

    fun showCarPlayStatus(context: Context): Boolean =
        prefs(context).getBoolean(SHOW_CARPLAY_STATUS, true)

    fun setShowCarPlayStatus(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(SHOW_CARPLAY_STATUS, enabled).apply()
    }

    fun anyEnabled(context: Context): Boolean =
        showExpression(context) || showCarPlayStatus(context)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
