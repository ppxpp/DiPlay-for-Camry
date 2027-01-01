package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.content.Context
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import java.security.SecureRandom

/**
 * App-owned vehicle hotspot credentials. The pair is generated once and then fixed: the head unit
 * never reads the live AP configuration back, never migrates a legacy name and never adopts
 * changes made in the vehicle settings. A connection that needs to start the AP writes this pair
 * directly (5 GHz is selected by [HotspotProbeHelper]).
 */
internal object PioneerHotspotConfiguration {
    private val random = SecureRandom()
    private const val PREFERENCES = "pioneer-hotspot-credentials"
    private const val SSID_KEY = "ssid"
    private const val PASSPHRASE_KEY = "passphrase"
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    private const val SSID_PREFIX = "Camry-"

    internal data class Credentials(val ssid: String, val passphrase: String)

    /** Returns the fixed credentials, generating and committing them on first use. */
    fun credentials(context: Context): Credentials {
        val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val saved = Credentials(
            preferences.getString(SSID_KEY, "").orEmpty(),
            preferences.getString(PASSPHRASE_KEY, "").orEmpty(),
        )
        if (valid(saved.ssid, saved.passphrase)) return saved
        val generated = Credentials(SSID_PREFIX + token(4), token(16))
        // Commit before touching the system AP so a failure/power loss cannot generate another pair.
        check(preferences.edit()
            .putString(SSID_KEY, generated.ssid)
            .putString(PASSPHRASE_KEY, generated.passphrase)
            .commit()) { "Could not persist vehicle hotspot credentials" }
        return generated
    }

    /** SSID known to the app without asking the AP or regenerating credentials. */
    fun configuredSsid(context: Context): String? {
        val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val credentials = Credentials(
            preferences.getString(SSID_KEY, "").orEmpty(),
            preferences.getString(PASSPHRASE_KEY, "").orEmpty(),
        )
        return credentials.takeIf { valid(it.ssid, it.passphrase) }?.ssid
    }

    /** Fixed configuration for an already running AP; never queries the system AP. */
    fun savedConfiguration(context: Context): WifiConfiguration? {
        val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val credentials = Credentials(
            preferences.getString(SSID_KEY, "").orEmpty(),
            preferences.getString(PASSPHRASE_KEY, "").orEmpty(),
        )
        return credentials.takeIf { valid(it.ssid, it.passphrase) }
            ?.let { configuration(it.ssid, it.passphrase) }
    }

    /**
     * Writes the fixed configuration before starting a stopped AP. This intentionally does not
     * read back or compare the previous system configuration: the firmware stores it synchronously
     * and a failure is surfaced immediately.
     */
    @Synchronized
    fun ensure(context: Context, wifi: WifiManager): WifiConfiguration {
        val credentials = credentials(context)
        check(apState(wifi) == 11) { "Stop the vehicle hotspot before writing its configuration" }
        val configuration = configuration(credentials.ssid, credentials.passphrase)
        check(setConfiguration(wifi, configuration)) { "Vehicle hotspot configuration was rejected" }
        return configuration
    }

    internal fun ensureForTest(
        loadSaved: () -> Credentials?,
        save: (Credentials) -> Unit,
        write: (WifiConfiguration) -> Boolean,
    ): WifiConfiguration {
        val credentials = loadSaved()?.takeIf { valid(it.ssid, it.passphrase) }
            ?: Credentials(SSID_PREFIX + token(4), token(16)).also(save)
        val configuration = configuration(credentials.ssid, credentials.passphrase)
        check(write(configuration)) { "Vehicle hotspot configuration was rejected" }
        return configuration
    }

    private fun apState(wifi: WifiManager): Int =
        wifi.javaClass.getMethod("getWifiApState").invoke(wifi) as Int

    private fun setConfiguration(wifi: WifiManager, configuration: WifiConfiguration): Boolean =
        // Verified firmware enforces CHANGE_WIFI_STATE and persists via WifiApConfigStore.
        wifi.javaClass.getMethod("setWifiApConfiguration", WifiConfiguration::class.java)
            .invoke(wifi, configuration) != false

    private fun valid(ssid: String, password: String): Boolean =
        ssid.isNotBlank() && '\u0000' !in ssid && ssid.toByteArray(Charsets.UTF_8).size <= 32 &&
            password.length in 8..63 && password.all { it.code in 32..126 }

    private fun configuration(ssid: String, passphrase: String) = WifiConfiguration().apply {
        SSID = ssid
        preSharedKey = passphrase
        allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA2_PSK)
        allowedProtocols.set(WifiConfiguration.Protocol.RSN)
        allowedPairwiseCiphers.set(WifiConfiguration.PairwiseCipher.CCMP)
        allowedGroupCiphers.set(WifiConfiguration.GroupCipher.CCMP)
    }

    private fun token(length: Int) = buildString {
        repeat(length) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
    }
}
