package com.shilapi.xcertplay.hud

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class CamryHudSettingsTest {
    @Test fun savesNewDistanceTiersAndGuidanceMode() {
        val context = RuntimeEnvironment.getApplication()
        CamryHudSettings.save(
            context,
            CamryHudConfig(fixedMeters = 2000, guidanceMode = CamryHudGuidanceMode.ARROWGUIDE),
        )

        val loaded = CamryHudSettings.load(context)
        assertEquals(2000, loaded.fixedMeters)
        assertEquals(CamryHudGuidanceMode.ARROWGUIDE, loaded.guidanceMode)
    }

    @Test fun legacyV35GuidanceModeIsHonouredUntilOurPrefIsWritten() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("camry_navigation_hud", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("toyota_hud", Context.MODE_PRIVATE).edit()
            .putInt("guidance_mode", CamryHudGuidanceMode.ARROWGUIDE.legacyValue).commit()

        assertEquals(CamryHudGuidanceMode.ARROWGUIDE, CamryHudSettings.load(context).guidanceMode)
    }
}
