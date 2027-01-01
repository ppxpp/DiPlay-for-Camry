package com.shilapi.xcertplay.pioneer

import android.content.Context
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE)
class PioneerCardSettingsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val preferences get() = app.getSharedPreferences("pioneer-card", Context.MODE_PRIVATE)

    @Before fun setup() { preferences.edit().clear().commit() }
    @After fun cleanup() { preferences.edit().clear().commit() }

    @Test fun bothItemsDefaultOnWithoutSavingAnImplicitChoice() {
        repeat(2) {
            assertTrue(PioneerCardSettings.showExpression(app))
            assertTrue(PioneerCardSettings.showCarPlayStatus(app))
            assertTrue(PioneerCardSettings.anyEnabled(app))
        }
        assertTrue(preferences.all.isEmpty())
    }

    @Test fun eachItemPersistsIndependently() {
        PioneerCardSettings.setShowExpression(app, false)
        assertFalse(PioneerCardSettings.showExpression(app))
        assertTrue(PioneerCardSettings.showCarPlayStatus(app))
        assertTrue(PioneerCardSettings.anyEnabled(app))
        assertFalse(preferences.getBoolean("show_expression", true))

        PioneerCardSettings.setShowCarPlayStatus(app, false)
        assertFalse(PioneerCardSettings.showExpression(app))
        assertFalse(PioneerCardSettings.showCarPlayStatus(app))
        assertFalse(PioneerCardSettings.anyEnabled(app))

        PioneerCardSettings.setShowExpression(app, true)
        assertTrue(PioneerCardSettings.showExpression(app))
        assertFalse(PioneerCardSettings.showCarPlayStatus(app))
        assertTrue(PioneerCardSettings.anyEnabled(app))
    }
}
