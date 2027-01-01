package com.shilapi.xcertplay

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.shilapi.xcertplay.bootstrap.ConnectionOrchestrator
import com.shilapi.xcertplay.host.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "zh-rCN-w320dp-h600dp")
class SettingsActivityTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        context.getSharedPreferences("diplay", 0).edit().clear().commit()
        context.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
        ConnectionOrchestrator.uninstallForTest()
    }

    @After fun tearDown() {
        ConnectionOrchestrator.uninstallForTest()
    }

    @Test fun settingsActivityHostsTheOriginalSettingsPage() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        assertEquals("settings", ReflectionHelpers.getField<Any?>(activity, "page"))
        assertEquals(SettingsCategory.OVERVIEW, ReflectionHelpers.getField<Any?>(activity, "settingsCategory"))
        assertTrue(hasText(activity, R.string.settings_overview))
    }

    @Test fun categoryExtraSelectsTheStartingCategory() {
        val activity = Robolectric.buildActivity(
            SettingsActivity::class.java,
            Intent(context, SettingsActivity::class.java).putExtra("category", "CONNECTION"),
        ).setup().get()
        assertEquals(SettingsCategory.CONNECTION, ReflectionHelpers.getField<Any?>(activity, "settingsCategory"))
    }

    @Test fun connectionEntryLandsOnTheConnectionSetupPageAndBackReturnsToStartup() {
        val activity = Robolectric.buildActivity(
            SettingsActivity::class.java,
            SettingsActivity.connectionIntent(context),
        ).setup().get()
        assertEquals("connection", ReflectionHelpers.getField<Any?>(activity, "page"))
        // The connection page is not a landing card with another "打开连接设置" button.
        assertTrue(hasText(activity, R.string.connection_setup))
        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue("Back from the connection page returns to the startup page", activity.isFinishing)
    }

    @Test fun backAtTheTopOfSettingsFinishesInsteadOfReturningHome() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue(activity.isFinishing)
    }

    @Test fun openingSettingsDoesNotStartAConnection() {
        var started = 0
        DiPlayPreferences.saveAutoConnect(context, true)
        ConnectionOrchestrator.install(context)
        ConnectionOrchestrator.runtimeStarter = { _, _, _, _ -> started += 1; true }
        Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        assertEquals(0, started)
    }

    private fun hasText(activity: SettingsActivity, res: Int): Boolean {
        val text = activity.getString(res)
        return descendants(activity.window!!.decorView)
            .filterIsInstance<TextView>()
            .any { it.text?.toString() == text }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
