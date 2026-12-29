package com.shilapi.xcertplay

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.pioneer.PioneerSteeringWheelSettings
import com.shilapi.xcertplay.pioneer.PioneerUsbPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-w600dp-h900dp")
class CamryWheelKeySettingTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var activity: DiPlayActivity? = null

    @After fun cleanup() {
        activity?.finish()
        app.getSharedPreferences("pioneer-steering-wheel", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("pioneer-adapter", Context.MODE_PRIVATE).edit().clear().commit()
        PioneerUsbPolicy.setMode(app, "AUTO")
    }

    private fun openCamryPage(): DiPlayActivity = Robolectric.buildActivity(DiPlayActivity::class.java,
        Intent(app, DiPlayActivity::class.java).putExtra("page", "settings"))
        .setup().get().also {
            activity = it
            ReflectionHelpers.setField(it, "settingsCategory", SettingsCategory.CAMRY)
            ReflectionHelpers.callInstanceMethod<Unit>(it, "render")
        }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    private fun switches(screen: DiPlayActivity) =
        descendants(screen.window.decorView).filterIsInstance<Switch>()

    private fun switchFor(screen: DiPlayActivity, id: Int) =
        switches(screen).single { it.contentDescription == screen.getString(id) }

    @Test fun camryPageOffersAiQuTingDisableAndFiveKeyManagerSwitches() {
        val screen = openCamryPage()
        val titles = switches(screen).mapNotNull { it.contentDescription?.toString() }.toList()
        assertTrue(titles.toString(), screen.getString(R.string.settings_camry_apps_wecarflow) in titles)
        for (id in listOf(
            R.string.settings_camry_steering_wheel_key_previous,
            R.string.settings_camry_steering_wheel_key_next,
            R.string.settings_camry_steering_wheel_key_play_pause,
            R.string.settings_camry_steering_wheel_key_phone,
            R.string.settings_camry_steering_wheel_key_siri,
        )) assertTrue(titles.toString(), screen.getString(id) in titles)
    }

    @Test fun eachSteeringWheelSwitchPersistsIndependently() {
        val screen = openCamryPage()
        val next = switchFor(screen, R.string.settings_camry_steering_wheel_key_next)
        assertTrue(next.isChecked)
        next.performClick()
        assertFalse(PioneerSteeringWheelSettings.enabled(screen, PioneerSteeringWheelSettings.Key.NEXT))
        assertTrue(PioneerSteeringWheelSettings.enabled(screen, PioneerSteeringWheelSettings.Key.PREVIOUS))
        assertTrue(switchFor(screen, R.string.settings_camry_steering_wheel_key_previous).isChecked)

        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.AUDIO)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.CAMRY)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        assertFalse(switchFor(screen, R.string.settings_camry_steering_wheel_key_next).isChecked)
        assertTrue(switchFor(screen, R.string.settings_camry_steering_wheel_key_previous).isChecked)
    }
}
