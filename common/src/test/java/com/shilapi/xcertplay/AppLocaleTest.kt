package com.shilapi.xcertplay

import android.app.LocaleManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import android.view.View
import com.shilapi.xcertplay.host.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class AppLocaleTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.getSystemService(LocaleManager::class.java)
    private val preferences get() = context.getSharedPreferences("diplay", Context.MODE_PRIVATE)

    @Test fun pickerOffersSimplifiedChineseAndEnglishOnly() {
        assertEquals(listOf(AppLocale.SIMPLIFIED_CHINESE, AppLocale.ENGLISH), AppLocale.ALL)
    }

    @Test fun englishSystemDefaultsToEnglish() {
        assertEquals(AppLocale.ENGLISH, AppLocale.preference(context))
        AppLocale.wrap(context)
        // English is written explicitly; leaving it empty would also follow the system.
        assertEquals("en", manager.applicationLocales.toLanguageTags())
    }

    @Test @Config(qualifiers = "zh-rCN-w400dp-h800dp-mdpi")
    fun chineseSystemDefaultsToSimplifiedChinese() {
        assertEquals(AppLocale.SIMPLIFIED_CHINESE, AppLocale.preference(context))
        AppLocale.wrap(context)
        assertEquals("zh-CN", manager.applicationLocales.toLanguageTags())
    }

    @Test fun englishChoiceRoundTrips() {
        AppLocale.save(context, AppLocale.ENGLISH)
        assertEquals("en", manager.applicationLocales.toLanguageTags())
        assertEquals(AppLocale.ENGLISH, AppLocale.preference(context))
        assertSame(context, AppLocale.wrap(context))
    }

    @Test fun simplifiedChineseChoiceRoundTrips() {
        AppLocale.save(context, AppLocale.SIMPLIFIED_CHINESE)
        assertEquals("zh-CN", manager.applicationLocales.toLanguageTags())
        assertEquals(AppLocale.SIMPLIFIED_CHINESE, AppLocale.preference(context))
    }

    @Test fun traditionalSystemLanguageResolvesToSimplifiedChinese() {
        for (tag in listOf("zh-TW", "zh-HK", "zh-MO", "zh-Hant")) {
            manager.applicationLocales = LocaleList.forLanguageTags(tag)
            assertEquals(tag, AppLocale.SIMPLIFIED_CHINESE, AppLocale.preference(context))
        }
    }

    @Test @Config(sdk = [28, 32])
    fun olderAndroidWrapsChineseWithoutChangingGlobalResources() {
        val original = context.resources.configuration.locales.toLanguageTags()
        AppLocale.save(context, AppLocale.SIMPLIFIED_CHINESE)
        val wrapped = AppLocale.wrap(context)
        assertEquals(Locale.SIMPLIFIED_CHINESE, wrapped.resources.configuration.locales[0])
        assertEquals(View.LAYOUT_DIRECTION_LTR, wrapped.resources.configuration.layoutDirection)
        assertEquals(original, context.resources.configuration.locales.toLanguageTags())
    }

    @Test @Config(sdk = [28, 29, 30, 31, 32])
    fun englishWrapsEnglishResourcesOnOlderAndroid() {
        AppLocale.save(context, AppLocale.ENGLISH)
        val wrapped = AppLocale.wrap(context)
        assertEquals("en", wrapped.resources.configuration.locales.toLanguageTags())
        assertEquals("App language", wrapped.getString(R.string.language_app_language))
    }

    @Test fun legacyTraditionalPreferenceMigratesToSimplifiedChinese() {
        preferences.edit().putString("app_language", AppLocale.TRADITIONAL_CHINESE).commit()
        AppLocale.wrap(context)
        assertEquals("zh-CN", manager.applicationLocales.toLanguageTags())
        assertEquals(AppLocale.SIMPLIFIED_CHINESE, AppLocale.preference(context))
    }

    @Test fun legacyUnsupportedPreferenceMigratesToSimplifiedChinese() {
        preferences.edit().putString("app_language", AppLocale.ARABIC).commit()
        AppLocale.wrap(context)
        assertEquals("zh-CN", manager.applicationLocales.toLanguageTags())
        assertEquals(AppLocale.SIMPLIFIED_CHINESE, AppLocale.preference(context))
    }

    @Test fun existingEnglishSystemChoiceIsKept() {
        manager.applicationLocales = LocaleList.forLanguageTags("en")
        assertEquals(AppLocale.ENGLISH, AppLocale.preference(context))
        AppLocale.wrap(context)
        assertEquals("en", manager.applicationLocales.toLanguageTags())
    }

    @org.junit.Ignore("Camry fork ships only zh-rCN and English UI")
    @Test fun koreanIsSelectableOnAndroid13() {
        AppLocale.save(context, AppLocale.KOREAN)
        assertEquals("ko", manager.applicationLocales.toLanguageTags())
        assertEquals(AppLocale.KOREAN, AppLocale.preference(context))
        assertEquals("한국어", AppLocale.displayName(context, AppLocale.KOREAN))
        assertSame(context, AppLocale.wrap(context))
        AppLocale.save(context, AppLocale.SYSTEM)
        assertTrue(manager.applicationLocales.isEmpty)
    }

    @org.junit.Ignore("Camry fork ships only zh-rCN and English UI")
    @Test @Config(sdk = [28, 32])
    fun koreanWorksOnOlderAndroidAndUsesTranslatedResources() {
        AppLocale.save(context, AppLocale.KOREAN)
        val wrapped = AppLocale.wrap(context)
        assertEquals("ko", wrapped.resources.configuration.locales.toLanguageTags())
        assertEquals("앱 언어", wrapped.getString(R.string.language_app_language))
        assertEquals(View.LAYOUT_DIRECTION_LTR, wrapped.resources.configuration.layoutDirection)
        assertEquals(AppLocale.KOREAN, AppLocale.preference(context))
    }

    @org.junit.Ignore("Camry fork ships only zh-rCN and English UI")
    @Test fun turkishIsSelectableOnAndroid13() {
        AppLocale.save(context, AppLocale.TURKISH)
        assertEquals("tr", manager.applicationLocales.toLanguageTags())
        assertEquals(AppLocale.TURKISH, AppLocale.preference(context))
        assertEquals("Türkçe", AppLocale.displayName(context, AppLocale.TURKISH))
        assertSame(context, AppLocale.wrap(context))
        AppLocale.save(context, AppLocale.SYSTEM)
        assertTrue(manager.applicationLocales.isEmpty)
    }

    // Android 7.1 has no notification channels, Android 10 has them: both paths of the service.
    @Test @Config(sdk = [25, 29])
    fun connectionNotificationFollowsTheAppLanguageOnOlderAndroid() {
        // System default on an English system: the same text as the literals the service had before.
        val english = connectionNotification()
        assertEquals("CarPlay connection running", english.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals("Disconnect", english.actions.single().title.toString())

        AppLocale.save(context, AppLocale.SIMPLIFIED_CHINESE)
        val chinese = AppLocale.wrap(context)
        val notification = connectionNotification()
        val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertEquals(chinese.getString(R.string.session_notification_running), text)
        assertNotEquals("CarPlay connection running", text)
        assertEquals(chinese.getString(R.string.disconnect), notification.actions.single().title.toString())
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(notification.channelId)
            assertEquals(chinese.getString(R.string.session_notification_channel), channel.name.toString())
        }
    }

    private fun connectionNotification(): Notification {
        val service = Robolectric.buildService(DiPlaySessionService::class.java).create().get()
        service.onStartCommand(null, 0, 1)
        return shadowOf(service).lastForegroundNotification
    }
}
