package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE)
class PioneerHotspotRetentionSettingsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun hotspotRetentionIsAlwaysPermanent() {
        app.getSharedPreferences("diplay_car_hotspot", Context.MODE_PRIVATE).edit()
            .putInt("camry_hotspot_retention_seconds", 15)
            .commit()
        assertEquals(PioneerHotspotRetention.RETENTION_NEVER, PioneerHotspotRetention.retention(app))
        assertTrue(PioneerHotspotRetention.keepMode(app))
    }

    @Test fun legacyRetentionSettingIsIgnored() {
        PioneerHotspotRetention.setRetention(app, 12)
        assertEquals(PioneerHotspotRetention.RETENTION_NEVER, PioneerHotspotRetention.retention(app))
        assertTrue(PioneerHotspotRetention.keepMode(app))
    }
}
