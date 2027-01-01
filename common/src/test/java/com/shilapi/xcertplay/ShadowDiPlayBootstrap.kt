package com.shilapi.xcertplay

import android.content.Context
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * Test builds have no private offline-MFi assets; this shadow lets a test exercise the host
 * startup without the local identity bootstrapping failing.
 */
@Implements(DiPlayBootstrap::class, isInAndroidSdk = false)
class ShadowDiPlayBootstrap {
    @Implementation fun ensure(context: Context) = Unit

    @Implementation fun deviceId(identity: AirPlayIdentity): String = "02:00:00:00:00:01"
}
