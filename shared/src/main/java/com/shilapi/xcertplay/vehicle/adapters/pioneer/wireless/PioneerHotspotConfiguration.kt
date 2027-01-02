package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.security.SecureRandom

/**
 * App-owned Pioneer hotspot credentials. The pair is generated once (Camry-XXXX + 16 characters)
 * and then fixed: the head unit never reads the system AP configuration back, never migrates a
 * legacy name and never adopts changes made in the vehicle settings.
 *
 * The hostapd configuration is rendered here for 5 GHz channel 149 at 20 MHz (the root helper
 * widens to 40 MHz once the AP is on air), WPA2-CCMP and no `country_code` (the firmware already
 * holds the CN regdomain and this driver never answers hostapd's channel-list update, which
 * otherwise delays the first beacon by about five seconds).
 */
object PioneerHotspotConfiguration {
    private val random = SecureRandom()
    private const val PREFERENCES = "pioneer-hotspot-credentials"
    private const val SSID_KEY = "ssid"
    private const val PASSPHRASE_KEY = "passphrase"
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    private const val SSID_PREFIX = "Camry-"

    /** 5 GHz channel 149 (5745 MHz): non-DFS and supported by every iPhone CarPlay model. */
    const val CHANNEL = 149
    const val FREQUENCY_MHZ = 5745

    data class Credentials(val ssid: String, val passphrase: String)

    /** Returns the fixed credentials, generating and committing them on first use. */
    @Synchronized
    fun credentials(context: Context): Credentials {
        val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        return loadOrCreate(
            load = { saved(preferences) },
            save = { credentials ->
                preferences.edit()
                    .putString(SSID_KEY, credentials.ssid)
                    .putString(PASSPHRASE_KEY, credentials.passphrase)
                    .commit()
            },
        )
    }

    /** SSID known to the app without touching the AP or regenerating credentials. */
    fun configuredSsid(context: Context): String? {
        val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        return saved(preferences).takeIf { valid(it.ssid, it.passphrase) }?.ssid
    }

    /** Generates-and-commits on first use, reuses a valid saved pair forever afterwards. */
    internal fun loadOrCreate(load: () -> Credentials?, save: (Credentials) -> Boolean): Credentials {
        val saved = load()
        if (saved != null && valid(saved.ssid, saved.passphrase)) return saved
        val generated = Credentials(SSID_PREFIX + token(4), token(16))
        // Commit before touching the radio so a failure/power loss cannot generate another pair.
        check(save(generated)) { "Could not persist vehicle hotspot credentials" }
        return generated
    }

    internal fun hostapdConfig(credentials: Credentials, iface: String = HotspotProbeHelper.IFACE): String {
        require(valid(credentials.ssid, credentials.passphrase)) { "Invalid vehicle hotspot credentials" }
        require(iface.isNotBlank() && iface.none { it == '\n' || it == '\r' })
        return buildString(320) {
            append("interface=").append(iface).append('\n')
            append("driver=nl80211\n")
            append("ssid=").append(credentials.ssid).append('\n')
            append("hw_mode=a\nchannel=").append(CHANNEL).append('\n')
            append("ieee80211n=1\nht_capab=[SHORT-GI-20]\n")
            append("wmm_enabled=1\nauth_algs=1\n")
            append("wpa=2\nwpa_key_mgmt=WPA-PSK\nrsn_pairwise=CCMP\n")
            append("wpa_passphrase=").append(credentials.passphrase).append('\n')
            append("ignore_broadcast_ssid=0\nap_isolate=0\nmax_num_sta=2\n")
        }
    }

    /** Writes the hostapd config the root helper copies into its wifi-user `ap/` directory. */
    fun writeHostapdConfig(context: Context, credentials: Credentials): File {
        val directory = File(context.applicationContext.filesDir, "run/hotspot").apply { mkdirs() }
        val file = File(directory, "hostapd.conf")
        file.writeText(hostapdConfig(credentials), Charsets.UTF_8)
        return file
    }

    private fun saved(preferences: SharedPreferences): Credentials = Credentials(
        preferences.getString(SSID_KEY, "").orEmpty(),
        preferences.getString(PASSPHRASE_KEY, "").orEmpty(),
    )

    private fun valid(ssid: String, password: String): Boolean =
        ssid.isNotBlank() && ssid.toByteArray(Charsets.UTF_8).size <= 32 && ssid.none { it == '\n' || it == '\r' || it == '\u0000' } &&
            password.length in 8..63 && password.all { it.code in 32..126 }

    private fun token(length: Int): String = buildString(length) {
        repeat(length) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
    }
}
