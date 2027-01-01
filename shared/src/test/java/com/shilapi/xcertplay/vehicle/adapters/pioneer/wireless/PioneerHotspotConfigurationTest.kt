package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.net.wifi.WifiConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE)
class PioneerHotspotConfigurationTest {
    @Test fun firstUseGeneratesAndCommitsFixedCredentials() {
        var saved: PioneerHotspotConfiguration.Credentials? = null
        var written: WifiConfiguration? = null
        val config = PioneerHotspotConfiguration.ensureForTest(
            loadSaved = { saved },
            save = { saved = it },
            write = { written = it; true },
        )
        assertTrue(config.SSID.matches(Regex("Camry-[A-Za-z0-9]{4}")))
        assertTrue(config.preSharedKey.matches(Regex("[A-Za-z0-9]{16}")))
        assertTrue(config.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.WPA2_PSK))
        assertEquals(saved!!.ssid, config.SSID)
        assertEquals(saved.passphrase, config.preSharedKey)
        assertEquals(config, written)
    }

    @Test fun savedCredentialsAreReusedWithoutRegeneration() {
        val fixed = PioneerHotspotConfiguration.Credentials("Camry-a6EZ", "fixed-password-123")
        var written: WifiConfiguration? = null
        val config = PioneerHotspotConfiguration.ensureForTest(
            loadSaved = { fixed },
            save = { error("Nothing to save") },
            write = { written = it; true },
        )
        assertEquals("Camry-a6EZ", config.SSID)
        assertEquals("fixed-password-123", config.preSharedKey)
        assertEquals(config, written)
    }

    @Test fun systemConfigurationIsNeverReadBackOrMigrated() {
        val fixed = PioneerHotspotConfiguration.Credentials("Camry-a6EZ", "fixed-password-123")
        // A driver's renamed AP must not influence the fixed pair; there is no read callback at all.
        val config = PioneerHotspotConfiguration.ensureForTest(
            loadSaved = { fixed },
            save = { },
            write = { true },
        )
        assertEquals("Camry-a6EZ", config.SSID)
        assertEquals("fixed-password-123", config.preSharedKey)
    }

    @Test fun invalidSavedPairIsReplacedOnceAndCommittedBeforeWriting() {
        var saved = PioneerHotspotConfiguration.Credentials("Camery-old", "short")
        var written: WifiConfiguration? = null
        val config = PioneerHotspotConfiguration.ensureForTest(
            loadSaved = { saved },
            save = { saved = it },
            write = {
                assertEquals(saved.ssid, it.SSID)
                assertEquals(saved.passphrase, it.preSharedKey)
                written = it
                true
            },
        )
        assertTrue(config.SSID.startsWith("Camry-"))
        assertEquals(16, config.preSharedKey.length)
        assertEquals(written, config)
    }

    @Test fun rejectedWriteFailsBeforeConnection() {
        assertThrows(IllegalStateException::class.java) {
            PioneerHotspotConfiguration.ensureForTest(
                loadSaved = { PioneerHotspotConfiguration.Credentials("Camry-a6EZ", "fixed-password-123") },
                save = { },
                write = { false },
            )
        }
    }

    @Test fun persistenceFailurePreventsWritingSystemConfiguration() {
        assertThrows(IllegalStateException::class.java) {
            PioneerHotspotConfiguration.ensureForTest(
                loadSaved = { null },
                save = { error("Backup disk write failed") },
                write = { error("Must not write without committed credentials") },
            )
        }
    }
}
