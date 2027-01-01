package com.shilapi.xcertplay.hud

import android.annotation.SuppressLint
import android.content.Context
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.util.Log
import com.shilapi.xcertplay.media.CarPlayNowPlaying
import com.shilapi.xcertplay.vehicle.adapters.pioneer.CeamInstrumentMediaSink
import com.shilapi.xcertplay.vehicle.api.NowPlayingSnapshot
import java.nio.charset.StandardCharsets

/**
 * Single CarPlay song controller for the head unit's meter/HUD song channel.
 *
 * "CarPlay song info" is the master switch. When it is on, "always show song info" selects the
 * output: off uses the 0.6.x CEAM text sink (one write per change, no auto-clear); on uses the
 * verified Camry 0152 IMeter path with persistent refresh. Turning song info off also turns the
 * selector off and clears both channels. Failure never blocks CarPlay.
 */
object ToyotaMeterSong {
    private const val PREFS = "toyota_hud"
    private const val KEY_ENABLED = "music_enabled"
    private const val KEY_PERSIST = "music_persist"
    private const val TAG = "DiPlay-MeterSong"
    private const val PERSIST_TICK_MS = 2_500L
    private const val FAST_RETRY_DELAY_MS = 250L
    private const val FAST_RETRY_LIMIT = 5
    private const val CARPLAY_SOURCE_ID = 300

    @Volatile private var appContext: Context? = null
    @Volatile private var meterBinder: IBinder? = null

    private val handler: Handler? by lazy {
        runCatching { Handler(Looper.getMainLooper()) }.getOrNull()
    }

    private val fastRetryTask = Runnable { retryDirect() }
    private val persistTask = Runnable { persistTick() }
    private val legacySink = CeamInstrumentMediaSink { message -> MeterSongDiag.emit(message) }

    private enum class Mode { NONE, LEGACY_CEAM, TOYOTA_METER }
    private var activeMode = Mode.NONE

    private var displayReady = false
    private var fastRetryAttempts = 0
    private var lastActivatedState = 0
    private var lastAlbum: String? = null
    private var lastArtist: String? = null
    private var lastDurationMs = 0L
    private var lastElapsedMs = 0L
    private var lastPlayingState = 0
    private var lastSentAlbum: String? = null
    private var lastSentArtist: String? = null
    private var lastSentTitle: String? = null
    private var lastTitle: String? = null
    private var npDurationMs = -1L
    private var npElapsedMs = -1L
    private var tickRunning = false
    private var warned = false

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    fun persistOn(context: Context): Boolean =
        enabled(context) &&
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PERSIST, false)

    @Synchronized
    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext ?: context
            if (lastTitle == null) {
                lastPlayingState = 0
                lastActivatedState = -1
                lastDurationMs = 0
                lastElapsedMs = -1
            }
            app()?.let { if (persistOn(it)) startPersistTick() }
        }
    }

    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean) {
        init(context)
        val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, enabled)
        if (!enabled) edit.putBoolean(KEY_PERSIST, false)
        edit.apply()
        if (!enabled) clearForce()
        applyMode(context)
        if (enabled && activeMode == Mode.TOYOTA_METER && displayReady && !lastTitle.isNullOrEmpty()) {
            pushDirect()
            startPersistTick()
        }
    }

    @Synchronized
    fun setPersist(context: Context, persist: Boolean) {
        init(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val edit = prefs.edit().putBoolean(KEY_PERSIST, persist)
        if (persist) edit.putBoolean(KEY_ENABLED, true)
        edit.apply()
        applyMode(context)
        if (activeMode == Mode.TOYOTA_METER && displayReady && !lastTitle.isNullOrEmpty()) {
            pushDirect()
            startPersistTick()
        }
    }

    @Synchronized
    fun togglePersist() {
        val context = app() ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = !prefs.getBoolean(KEY_PERSIST, false)
        setPersist(context, next)
        MeterSongDiag.emitBool("persist toggled=", next)
    }

    @Synchronized
    fun onCarPlayShown() {
        if (displayReady) return
        displayReady = true
        val context = app() ?: return
        if (!enabled(context)) return
        applyMode(context)
        if (lastTitle.isNullOrEmpty()) return
        when (activeMode) {
            Mode.LEGACY_CEAM -> legacySink.publish(legacySnapshot())
            Mode.TOYOTA_METER -> {
                pushDirect()
                startPersistTick()
                MeterSongDiag.emit("carplay shown: persist")
            }
            Mode.NONE -> Unit
        }
    }

    @Synchronized
    fun onCarPlayHidden() {
        displayReady = false
        MeterSongDiag.emit("carplay hidden")
    }

    @Synchronized
    fun onNowPlaying(nowPlaying: CarPlayNowPlaying?) {
        val context = app() ?: return
        val previousMode = activeMode
        applyMode(context)
        when (activeMode) {
            Mode.NONE -> {
                if (nowPlaying == null) resetSession() else rememberNowPlaying(nowPlaying)
                legacySink.publish(NowPlayingSnapshot())
            }
            Mode.LEGACY_CEAM -> {
                if (nowPlaying == null) {
                    resetSession()
                    legacySink.publish(NowPlayingSnapshot())
                    return
                }
                rememberNowPlaying(nowPlaying)
                if (lastTitle.isNullOrEmpty()) legacySink.publish(NowPlayingSnapshot())
                else legacySink.publish(legacySnapshot())
            }
            Mode.TOYOTA_METER -> onToyotaNowPlaying(nowPlaying, force = previousMode != Mode.TOYOTA_METER)
        }
    }

    private fun onToyotaNowPlaying(nowPlaying: CarPlayNowPlaying?, force: Boolean) {
        if (nowPlaying != null) {
            val title = nowPlaying.title.orEmpty()
            val artist = nowPlaying.artist.orEmpty()
            val album = nowPlaying.album.orEmpty()
            lastPlayingState = if (nowPlaying.playing) 1 else 0
            if (title.isNotEmpty()) {
                npDurationMs = nowPlaying.durationMillis ?: -1L
                npElapsedMs = nowPlaying.elapsedMillis ?: -1L
                val newTrack = computeNewTrack(title, artist)
                if (title != lastTitle) MeterSongDiag.emit("np title=", title)
                lastTitle = title
                lastArtist = artist
                lastAlbum = album
                if (npDurationMs > 0) lastDurationMs = npDurationMs else if (newTrack) lastDurationMs = 0
                if (npElapsedMs >= 0) lastElapsedMs = npElapsedMs else if (!newTrack) lastElapsedMs = -1
                if (!displayReady) {
                    MeterSongDiag.emit("gated: waiting carplay display")
                    return
                }
                MeterSongDiag.emit("onNowPlaying sending persist")
                sendLast(force = newTrack || force)
                startPersistTick()
                return
            }
        }
        resetSession()
    }

    /** Redraw the retained song after the meter patch or source icon changes. */
    @Synchronized
    fun forceRepublish() {
        val context = app() ?: return
        applyMode(context)
        if (lastTitle.isNullOrEmpty()) return
        when (activeMode) {
            Mode.LEGACY_CEAM -> {
                legacySink.forcePublish(legacySnapshot())
                MeterSongDiag.emit("force republish legacy")
            }
            Mode.TOYOTA_METER -> {
                handler?.removeCallbacks(fastRetryTask)
                fastRetryAttempts = 0
                pushDirect()
                startPersistTick()
                MeterSongDiag.emit("force republish persist")
            }
            Mode.NONE -> Unit
        }
    }

    private fun desiredMode(context: Context): Mode = when {
        !enabled(context) -> Mode.NONE
        persistOn(context) -> Mode.TOYOTA_METER
        else -> Mode.LEGACY_CEAM
    }

    private fun applyMode(context: Context) {
        val target = desiredMode(context)
        if (target == activeMode) return
        val previous = activeMode
        activeMode = target
        MeterSongDiag.emit("mode $previous->$target")
        when (previous) {
            Mode.TOYOTA_METER -> {
                stopPersistTick()
                clearRawDisplay()
            }
            Mode.LEGACY_CEAM -> legacySink.publish(NowPlayingSnapshot())
            Mode.NONE -> Unit
        }
        if (target == Mode.LEGACY_CEAM && !lastTitle.isNullOrEmpty()) {
            legacySink.publish(legacySnapshot())
        }
    }

    private fun clearRawDisplay() {
        handler?.removeCallbacks(fastRetryTask)
        fastRetryAttempts = 0
        if (!lastSentTitle.isNullOrEmpty()) {
            lastSentTitle = null
            lastSentArtist = null
            lastSentAlbum = null
            sendRaw("", "", "")
        }
    }

    private fun legacySnapshot(): NowPlayingSnapshot = NowPlayingSnapshot(
        title = lastTitle.orEmpty(),
        artist = lastArtist.orEmpty(),
        album = lastAlbum.orEmpty(),
    )

    private fun rememberNowPlaying(nowPlaying: CarPlayNowPlaying) {
        val title = nowPlaying.title.orEmpty()
        lastTitle = title.ifEmpty { null }
        lastArtist = nowPlaying.artist.orEmpty().ifEmpty { null }
        lastAlbum = nowPlaying.album.orEmpty().ifEmpty { null }
        if (nowPlaying.durationMillis != null) lastDurationMs = nowPlaying.durationMillis
        if (nowPlaying.elapsedMillis != null) lastElapsedMs = nowPlaying.elapsedMillis
    }

    private fun computeNewTrack(title: String, artist: String): Boolean {
        val previousTitle = lastTitle
        if (previousTitle.isNullOrEmpty()) return true
        if (lastDurationMs > 0) {
            if (npDurationMs > 0 && npDurationMs != lastDurationMs) return true
            if (isElapsedJumpNewTrack(lastElapsedMs, npElapsedMs)) return true
        }
        val previousArtist = lastArtist
        if (!previousArtist.isNullOrEmpty() && artist.isNotEmpty() && artist == previousArtist) return false
        return true
    }

    internal fun isElapsedJumpNewTrack(previousElapsedMs: Long, newElapsedMs: Long): Boolean =
        previousElapsedMs >= 2_000L && newElapsedMs >= 0 && previousElapsedMs - newElapsedMs > 1_500L

    private fun sendLast(force: Boolean = false) {
        val title = lastTitle
        if (title.isNullOrEmpty()) return
        val artist = lastArtist.orEmpty()
        val album = lastAlbum.orEmpty()
        MeterSongDiag.emit("song event len=${title.length} title=[$title] artist=[$artist]")
        sendRaw(title, artist, album, force)
    }

    private fun sendDirect() {
        val title = lastTitle
        if (title.isNullOrEmpty()) return
        lastSentTitle = null
        lastSentArtist = null
        lastSentAlbum = null
        sendRaw(title, lastArtist.orEmpty(), lastAlbum.orEmpty())
        if (lastSentTitle.isNullOrEmpty() && fastRetryAttempts < FAST_RETRY_LIMIT) {
            fastRetryAttempts++
            handler?.postDelayed(fastRetryTask, FAST_RETRY_DELAY_MS)
        }
    }

    private fun pushDirect() {
        fastRetryAttempts = 0
        sendDirect()
    }

    @Synchronized
    private fun retryDirect() {
        val context = app() ?: return
        applyMode(context)
        if (activeMode == Mode.TOYOTA_METER) sendDirect()
    }

    private fun startPersistTick() {
        val main = handler ?: return
        if (tickRunning) return
        tickRunning = true
        main.removeCallbacks(persistTask)
        main.post(persistTask)
    }

    private fun stopPersistTick() {
        tickRunning = false
        handler?.removeCallbacks(persistTask)
    }

    @Synchronized
    private fun persistTick() {
        val context = app()
        if (context == null || !enabled(context) || !persistOn(context) || activeMode != Mode.TOYOTA_METER) {
            stopPersistTick()
            return
        }
        pushDirect()
        handler?.postDelayed(persistTask, PERSIST_TICK_MS)
    }

    private fun clearForce() {
        handler?.removeCallbacks(fastRetryTask)
        stopPersistTick()
        fastRetryAttempts = 0
        if (activeMode == Mode.TOYOTA_METER || meterBinder != null || !lastSentTitle.isNullOrEmpty()) {
            lastSentTitle = null
            lastSentArtist = null
            lastSentAlbum = null
            sendRaw("", "", "")
        }
        legacySink.publish(NowPlayingSnapshot())
    }

    private fun resetSession() {
        handler?.removeCallbacks(fastRetryTask)
        stopPersistTick()
        fastRetryAttempts = 0
        if (!lastSentTitle.isNullOrEmpty()) sendRaw("", "", "")
        lastTitle = null
        lastArtist = null
        lastAlbum = null
        lastSentTitle = null
        lastSentArtist = null
        lastSentAlbum = null
        meterBinder = null
        lastPlayingState = 0
        lastActivatedState = -1
        lastDurationMs = 0
        lastElapsedMs = -1
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun app(): Context? {
        appContext?.let { return it }
        return runCatching {
            Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? Context
        }.getOrNull()
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun meter(): IBinder? = runCatching {
        Class.forName("android.os.ServiceManager").getMethod("checkService", String::class.java)
            .invoke(null, "MeterServer") as? IBinder
    }.getOrNull()

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun sourceState(): Int {
        val service = runCatching {
            Class.forName("android.os.ServiceManager").getMethod("checkService", String::class.java)
                .invoke(null, "MediaManager") as? IBinder
        }.getOrNull()
        if (service == null) {
            MeterSongDiag.emit("MediaManager service not found")
            return -1
        }
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken("jp.pioneer.ceam.MediaManager.IMediaManager")
            data.writeInt(0)
            if (service.transact(6, data, reply, 0)) {
                reply.readException()
                if (reply.dataAvail() == 4) {
                    val state = reply.readInt()
                    MeterSongDiag.emit("sourceState=$state")
                    return state
                }
            }
            MeterSongDiag.emit("sourceState query failed (transact or format)")
            return -1
        } catch (error: Throwable) {
            MeterSongDiag.emit("sourceState exception", error.toString())
            return -1
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun open(server: IBinder): IBinder? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken("android.IMeterService")
            data.writeInt(Process.myPid())
            data.writeStrongBinder(Binder())
            if (server.transact(1, data, reply, 0)) reply.readStrongBinder() else null
        } catch (error: Throwable) {
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun prepare(meter: IBinder): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken("android.IMeter")
            data.writeInt(CARPLAY_SOURCE_ID)
            meter.transact(2, data, reply, 0) && reply.dataAvail() == 8 &&
                reply.readInt() == CARPLAY_SOURCE_ID && reply.readInt() == 1
        } catch (error: Throwable) {
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun notifySource(meter: IBinder, source: Int): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken("android.IMeter")
            data.writeInt(source)
            if (meter.transact(13, data, reply, 0) && reply.dataAvail() == 8) {
                val echoed = reply.readInt()
                val state = reply.readInt()
                echoed == source && state in 0..1
            } else false
        } catch (error: Throwable) {
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun syncPlaying() {
        val meter = meterBinder ?: return
        if (lastPlayingState == lastActivatedState) return
        val first = if (lastPlayingState != 0) 3 else 5
        runCatching {
            val firstResult = notifySource(meter, first)
            val secondResult = notifySource(meter, first + 1)
            MeterSongDiag.emit("sourceNotify first=$firstResult second=$secondResult")
            lastActivatedState = lastPlayingState
        }
    }

    private fun sendRaw(rawTitle: String?, rawArtist: String?, rawAlbum: String?, force: Boolean = false) {
        MeterPatch.onMeterWritten()
        val title = rawTitle.orEmpty()
        val artist = rawArtist.orEmpty()
        val album = rawAlbum.orEmpty()
        if (!force && meterBinder != null &&
            title == lastSentTitle && artist == lastSentArtist && album == lastSentAlbum) {
            if (title.isNotEmpty()) syncPlaying()
            MeterSongDiag.emit("skip duplicate song")
            return
        }
        MeterSongDiag.emit("sendRaw enter")
        try {
            val server = meter()
            if (server == null) {
                if (!warned) {
                    warned = true
                    runCatching { Log.w(TAG, "原厂仪表媒体服务未运行") }
                    MeterSongDiag.emit("MeterServer not found on this head unit")
                }
                return
            }
            var meter = meterBinder
            if (meter == null) {
                meter = open(server)
                if (meter == null) {
                    MeterSongDiag.emit("open=null (IMeter transact 1 rejected)")
                    return
                }
                meterBinder = meter
                lastActivatedState = -1
            }
            val prepared = prepare(meter)
            MeterSongDiag.emitBool("prepare=", prepared)
            if (!prepared) {
                MeterSongDiag.emit("prepare 0x12c capability check failed")
                return
            }
            val source = sourceState()
            MeterSongDiag.emitInt("source=", source)
            if (source != CARPLAY_SOURCE_ID) MeterSongDiag.emit("sourceState=$source force send anyway")
            if (title.isNotEmpty()) {
                lastActivatedState = -1
                syncPlaying()
            }
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken("android.IMeter")
                writeString(data, "CarPlay")
                data.writeInt(0)
                writeString(data, title)
                writeString(data, artist)
                writeString(data, album)
                val transacted = meter.transact(12, data, reply, 0)
                MeterSongDiag.emitBool("transact=", transacted)
                val available = reply.dataAvail()
                MeterSongDiag.emitInt("avail=", available)
                if (transacted && available == 4) {
                    val result = reply.readInt()
                    MeterSongDiag.emitInt("reply=", result)
                    if (result == 1) {
                        lastSentTitle = title
                        lastSentArtist = artist
                        lastSentAlbum = album
                        MeterSongDiag.emit("sent ok title=$title artist=$artist album=$album")
                        warned = false
                    } else {
                        MeterSongDiag.emit("meter replied 0 (transaction ok but song not accepted)")
                    }
                } else {
                    meterBinder = null
                    MeterSongDiag.emit("transact 0xc failed or bad reply")
                }
            } finally {
                data.recycle()
                reply.recycle()
            }
        } catch (error: Throwable) {
            runCatching { Log.w(TAG, "send failed", error) }
            MeterSongDiag.emit("sendRaw exception", error.toString())
        }
    }

    internal fun encodeMeterString(value: String?): IntArray {
        val bytes = value.orEmpty().toByteArray(StandardCharsets.UTF_8)
        val length = minOf(bytes.size, 1024)
        val words = (length + 4) and -4
        val encoded = IntArray(words / 4)
        var word = 0
        while (word < words) {
            var valueInt = 0
            for (byteIndex in 0 until 4) {
                val index = word + byteIndex
                if (index < length) valueInt = valueInt or ((bytes[index].toInt() and 0xff) shl (byteIndex * 8))
            }
            encoded[word / 4] = valueInt
            word += 4
        }
        return encoded
    }

    private fun writeString(parcel: Parcel, value: String?) {
        encodeMeterString(value).forEach(parcel::writeInt)
    }
}
