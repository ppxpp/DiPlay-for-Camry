package com.shilapi.xcertplay.hud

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
@Config(sdk = [29], manifest = Config.NONE)
class ToyotaMeterSongSettingsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("toyota_hud", Context.MODE_PRIVATE)

    @Before fun setup() {
        prefs.edit().clear().commit()
        ToyotaMeterSong.setEnabled(app, true)
        ToyotaMeterSong.setPersist(app, false)
    }

    @After fun cleanup() {
        ToyotaMeterSong.setEnabled(app, true)
        ToyotaMeterSong.setPersist(app, false)
        prefs.edit().clear().commit()
    }

    @Test fun songInfoDefaultsOnAndAlwaysShowDefaultsOff() {
        assertTrue(ToyotaMeterSong.enabled(app))
        assertFalse(ToyotaMeterSong.persistOn(app))
    }

    @Test fun turningSongInfoOffAlsoTurnsAlwaysShowOff() {
        ToyotaMeterSong.setPersist(app, true)
        assertTrue(ToyotaMeterSong.persistOn(app))
        ToyotaMeterSong.setEnabled(app, false)
        assertFalse(ToyotaMeterSong.enabled(app))
        assertFalse(ToyotaMeterSong.persistOn(app))
        assertFalse(prefs.getBoolean("music_persist", false))
    }

    @Test fun alwaysShowCannotBeOnWhileSongInfoIsOff() {
        prefs.edit().putBoolean("music_enabled", false).putBoolean("music_persist", true).commit()
        assertFalse(ToyotaMeterSong.enabled(app))
        assertFalse(ToyotaMeterSong.persistOn(app))
    }
}
