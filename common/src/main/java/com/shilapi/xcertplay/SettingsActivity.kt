package com.shilapi.xcertplay

import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * DiPlay's settings screen, hosted in its own activity.
 *
 * It is the original DiPlay settings page (概览 / 车机适配 / 连接 / 权限 / 显示 / 音频 / 导航 / 车辆 /
 * 语言 / 诊断 / 高级 / 关于, with search, the category rail and the day/night toggle) moved out of
 * [DiPlayActivity]. The page runs in "settings host" mode: it never starts a connection or the
 * car hotspot, and Back at the top of settings finishes instead of returning to the retired home.
 *
 * Callers choose the destination with [intent] (settings page, optionally a starting category) or
 * [connectionIntent] (the connection setup page itself: 选择连接方式 / 车机热点 / 配对 iPhone).
 */
class SettingsActivity : DiPlayActivity() {
    override val settingsHost: Boolean get() = true

    override fun onCreate(savedInstanceState: Bundle?) {
        // The legacy page picks its destination from a `page` extra. This activity is always a
        // settings destination: pin "settings" when the caller did not choose a page (e.g. only
        // passed a category), and honour an explicit page such as the connection setup page.
        if (savedInstanceState == null && intent.getStringExtra(EXTRA_PAGE).isNullOrBlank()) {
            intent.putExtra(EXTRA_PAGE, PAGE_SETTINGS)
        }
        super.onCreate(savedInstanceState)
    }

    companion object {
        private const val EXTRA_PAGE = "page"
        private const val EXTRA_CATEGORY = "category"
        private const val PAGE_SETTINGS = "settings"
        private const val PAGE_CONNECTION = "connection"

        /** The settings page, on the overview or on [category] when given. */
        internal fun intent(context: Context, category: SettingsCategory? = null): Intent =
            Intent(context, SettingsActivity::class.java).apply {
                putExtra(EXTRA_PAGE, PAGE_SETTINGS)
                if (category != null) putExtra(EXTRA_CATEGORY, category.name)
            }

        /** The connection setup page (选择连接方式 / 车机热点 / 配对 iPhone) opened directly. */
        internal fun connectionIntent(context: Context): Intent =
            Intent(context, SettingsActivity::class.java).putExtra(EXTRA_PAGE, PAGE_CONNECTION)
    }
}
