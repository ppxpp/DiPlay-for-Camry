package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PioneerHotspotConfigurationTest {
    @Test fun firstUseGeneratesAndCommitsFixedCredentials() {
        var saved: PioneerHotspotConfiguration.Credentials? = null
        val credentials = PioneerHotspotConfiguration.loadOrCreate(
            load = { saved },
            save = { saved = it; true },
        )
        assertTrue(credentials.ssid.matches(Regex("Camry-[A-Za-z0-9]{4}")))
        assertTrue(credentials.passphrase.matches(Regex("[A-Za-z0-9]{16}")))
        assertEquals(saved, credentials)
    }

    @Test fun savedCredentialsAreReusedWithoutRegeneration() {
        val fixed = PioneerHotspotConfiguration.Credentials("Camry-a6EZ", "fixed-password-123")
        val credentials = PioneerHotspotConfiguration.loadOrCreate(
            load = { fixed },
            save = { error("Nothing to save") },
        )
        assertSame(fixed, credentials)
    }

    @Test fun invalidSavedPairIsReplacedAndCommittedBeforeUse() {
        var saved = PioneerHotspotConfiguration.Credentials("Camery-old", "short")
        val credentials = PioneerHotspotConfiguration.loadOrCreate(
            load = { saved },
            save = { saved = it; true },
        )
        assertTrue(credentials.ssid.startsWith("Camry-"))
        assertEquals(16, credentials.passphrase.length)
        assertEquals(saved, credentials)
    }

    @Test fun persistenceFailurePreventsUsingUncommittedCredentials() {
        assertThrows(IllegalStateException::class.java) {
            PioneerHotspotConfiguration.loadOrCreate(load = { null }, save = { false })
        }
    }

    @Test fun hostapdConfigurationIsFixedFiveGigahertzWithoutCountryCode() {
        val config = PioneerHotspotConfiguration.hostapdConfig(
            PioneerHotspotConfiguration.Credentials("Camry-a6EZ", "fixed-password-123"),
        )
        assertTrue(config.contains("interface=bcm1\n"))
        assertTrue(config.contains("driver=nl80211\n"))
        assertTrue(config.contains("ssid=Camry-a6EZ\n"))
        assertTrue(config.contains("hw_mode=a\nchannel=149\n"))
        assertTrue(config.contains("wpa=2\nwpa_key_mgmt=WPA-PSK\nrsn_pairwise=CCMP\n"))
        assertTrue(config.contains("wpa_passphrase=fixed-password-123\n"))
        assertTrue(config.contains("ap_isolate=0\n"))
        assertTrue(config.contains("max_num_sta=2\n"))
        // This driver never answers hostapd's channel-list update: a country_code delays the
        // first beacon by about five seconds.
        assertFalse(config.contains("country_code"))
    }

    @Test fun hostapdConfigurationRejectsInvalidCredentials() {
        assertThrows(IllegalArgumentException::class.java) {
            PioneerHotspotConfiguration.hostapdConfig(
                PioneerHotspotConfiguration.Credentials("bad\nssid", "fixed-password-123"),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PioneerHotspotConfiguration.hostapdConfig(
                PioneerHotspotConfiguration.Credentials("Camry-a6EZ", "short"),
            )
        }
    }
}
