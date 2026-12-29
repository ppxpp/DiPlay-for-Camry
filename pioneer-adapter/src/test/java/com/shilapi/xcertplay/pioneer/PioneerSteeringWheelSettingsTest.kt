package com.shilapi.xcertplay.pioneer

import android.content.Context
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import com.shilapi.xcertplay.pioneer.PioneerSteeringWheelSettings.Key

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE)
class PioneerSteeringWheelSettingsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val preferences get() = app.getSharedPreferences("pioneer-steering-wheel", Context.MODE_PRIVATE)
    private val settings get() = PioneerSteeringWheelSettings

    @Before fun setup() { preferences.edit().clear().commit() }
    @After fun cleanup() { preferences.edit().clear().commit() }

    @Test fun freshInstallDefaultsEveryKeyOnWithoutSavingAnImplicitChoice() {
        for (key in Key.entries) {
            repeat(2) { assertTrue(settings.enabled(app, key)) }
        }
        assertTrue(preferences.all.isEmpty())
    }

    @Test fun eachKeyHasAnIndependentPersistedChoice() {
        settings.setEnabled(app, Key.NEXT, false)
        assertFalse(settings.enabled(app, Key.NEXT))
        assertTrue(settings.enabled(app, Key.PREVIOUS))
        assertTrue(settings.enabled(app, Key.PLAY_PAUSE))
        assertTrue(settings.enabled(app, Key.PHONE))
        assertTrue(settings.enabled(app, Key.SIRI))
        assertEquals(mapOf("next" to false), preferences.all)

        settings.setEnabled(app, Key.PHONE, false)
        assertFalse(settings.enabled(app, Key.NEXT))
        assertFalse(settings.enabled(app, Key.PHONE))
        assertTrue(settings.enabled(app, Key.SIRI))
        assertEquals(mapOf("next" to false, "phone" to false), preferences.all)
    }

    @Test fun keyCodeLookupCoversKeyManagerCodesAndRouterAliases() {
        for ((key, codes) in mapOf(
            Key.PREVIOUS to listOf(555, 88),
            Key.NEXT to listOf(554, 87),
            Key.PLAY_PAUSE to listOf(567, 85, 79, 126, 127),
            Key.PHONE to listOf(561),
            Key.SIRI to listOf(570, 231),
        )) {
            settings.setEnabled(app, key, false)
            for (code in codes) assertFalse("$key/$code", settings.enabled(app, code))
            assertTrue(settings.enabled(app, 999))
            settings.setEnabled(app, key, true)
        }
    }
}
