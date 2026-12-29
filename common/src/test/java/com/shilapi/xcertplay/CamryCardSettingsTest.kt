package com.shilapi.xcertplay

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.pioneer.PioneerCardSettings
import com.shilapi.xcertplay.pioneer.PioneerUsbPolicy
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-w600dp-h900dp")
class CamryCardSettingsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var activity: DiPlayActivity? = null

    @After fun cleanup() {
        activity?.finish()
        app.getSharedPreferences("pioneer-card", Context.MODE_PRIVATE).edit().clear().commit()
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

    @Test fun camryPageOffersTwoIndependentFengyunCardSwitches() {
        val screen = openCamryPage()
        val expression = switchFor(screen, R.string.settings_camry_card_expression)
        val status = switchFor(screen, R.string.settings_camry_card_carplay_status)
        assertTrue(expression.isChecked)
        assertTrue(status.isChecked)

        expression.performClick()
        assertFalse(PioneerCardSettings.showExpression(screen))
        assertTrue(PioneerCardSettings.showCarPlayStatus(screen))
        assertTrue(switchFor(screen, R.string.settings_camry_card_carplay_status).isChecked)

        switchFor(screen, R.string.settings_camry_card_carplay_status).performClick()
        assertFalse(PioneerCardSettings.showExpression(screen))
        assertFalse(PioneerCardSettings.showCarPlayStatus(screen))

        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.AUDIO)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.CAMRY)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        assertFalse(switchFor(screen, R.string.settings_camry_card_expression).isChecked)
        assertFalse(switchFor(screen, R.string.settings_camry_card_carplay_status).isChecked)
    }
}
