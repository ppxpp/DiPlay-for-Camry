package com.shilapi.xcertplay.pioneer

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Runtime side of the Camry iPod 203 media route.
 *
 * The native path is deliberately split into small responsibilities:
 *  - deploy/inject the native hooks (root helper, [PioneerRootSession]);
 *  - select source 203 for a media start and then respect later user source changes;
 *  - feed decoded 44.1 kHz stereo PCM to the FIFO consumed by SMARTPHONEPlayer;
 *  - mirror CarPlay Now Playing metadata/artwork into the native iPod data object;
 *  - tail events produced by the native hooks (steering wheel / AV page controls).
 *
 * Nothing in this file changes the legacy WeCarFlow path. When the setting is off, or while
 * injection is not ready, callers keep using the original AndroidMediaSink/AudioRouteController.
 */
object PioneerIpodChannelRuntime {
    const val SOURCE_IPOD = 203
    const val SOURCE_WECARFLOW = 300
    const val WORK_DIR = "/data/local/tmp/diplay-ipod"
    private const val NOWPLAYING_PATH = "$WORK_DIR/nowplaying.json"
    private const val COVER_PATH = "$WORK_DIR/cover.565"
    private const val COVER_MAX_DIMENSION = 400
    private const val AUTO_SELECT_TIMEOUT_MS = 12_000L
    private const val MAX_SELECT_ATTEMPTS = 5

    private val lock = Any()
    private val selectionLock = Any()
    private val controlExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "diplay-ipod-control").apply { isDaemon = true }
    }
    private val metadataExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "diplay-ipod-meta").apply { isDaemon = true }
    }
    private val rootExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "diplay-ipod-root").apply { isDaemon = true }
    }
    private val pcm = IpodPcmOutput()
    private val poller = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "diplay-ipod-poll").apply { isDaemon = true }
    }
    private val eventTailer = IpodEventTailer()

    @Volatile private var appContext: Context? = null
    @Volatile private var attached = false
    @Volatile private var enabled = false
    @Volatile private var injectionReady = false
    @Volatile private var starting = false
    @Volatile private var lastStartAttemptMs = 0L
    @Volatile private var lastRootStatusMs = 0L
    @Volatile private var lastValidRequestMs = 0L
    @Volatile private var injectedSmpPid = 0
    @Volatile private var guardedAvPid = 0
    @Volatile private var autoSelectArmed = false
    @Volatile private var autoSelectStartedMs = 0L
    @Volatile private var sourcePollErrLogged = false
    @Volatile private var source: Int = -1
    @Volatile private var sourceActive = false
    @Volatile private var weSelectedSource = false
    @Volatile private var listening = false
    @Volatile private var eventListener: ((String) -> Unit)? = null
    private var selectAttempts = 0

    private val metaLock = Any()
    private var lastMetadataSignature: String? = null
    private var lastArtworkRef: Bitmap? = null
    private var lastCoverRevision = 0
    private var lastCoverWidth = 0
    private var lastCoverHeight = 0

    private val mediaControllerType: Class<*>? by lazy {
        runCatching { Class.forName("jp.pioneer.ceam.MediaManager.MediaController") }.getOrNull()
    }
    private val mediaController: Any? by lazy {
        mediaControllerType?.let { runCatching { it.getMethod("getInstance").invoke(null) }.getOrNull() }
    }

    /** True when this process has attached a CarPlay session and the Camry setting selects iPod. */
    fun enabledForMedia(): Boolean = attached && enabled && CamryAdaptation.enabled()

    /** True only after the native hooks are verified ready. Callers fall back to WeCarFlow otherwise. */
    fun injectionReady(): Boolean = enabledForMedia() && injectionReady

    /** True while a complete 44.1 kHz stereo PCM stream should be routed to the FIFO. */
    fun routesMediaPcm(): Boolean = injectionReady()

    fun isSourceActive(): Boolean = sourceActive

    fun currentSource(): Int = source

    fun attach(context: Context) {
        val app = context.applicationContext
        val nowEnabled = PioneerIpodChannelSettings.enabled(app)
        synchronized(lock) {
            appContext = app
            attached = true
            enabled = nowEnabled
            autoSelectArmed = false
            source = -1
            sourceActive = false
            weSelectedSource = false
            injectionReady = false
            injectedSmpPid = 0
            guardedAvPid = 0
            lastRootStatusMs = 0
        }
        if (nowEnabled) ensureStarted()
        startPolling()
        eventTailer.start(app, ::dispatchEvent)
    }

    fun detach() {
        val context: Context?
        val restore: Boolean
        synchronized(lock) {
            context = appContext
            restore = weSelectedSource
            attached = false
            enabled = false
            autoSelectArmed = false
            injectionReady = false
            appContext = null
            sourceActive = false
            weSelectedSource = false
            eventListener = null
        }
        pcm.stopOutput()
        eventTailer.stop()
        if (restore && context != null) {
            controlExecutor.execute {
                runCatching {
                    synchronized(selectionLock) {
                        if (readSource() == SOURCE_IPOD) {
                            val result = change2Source(display = 1, id = SOURCE_WECARFLOW)
                            PioneerDebugRuntime.log(context, "iPod channel: session ended, restore 300 result=$result actual=${readSource()}")
                        }
                    }
                }
            }
        }
    }

    /** Called from the settings toggle; takes effect while a CarPlay session is already running. */
    fun onSettingChanged(context: Context, nowEnabled: Boolean) {
        val app = context.applicationContext
        synchronized(lock) {
            if (appContext != null) appContext = app
            enabled = nowEnabled
            autoSelectArmed = nowEnabled && attached
            if (nowEnabled) autoSelectStartedMs = SystemClock.elapsedRealtime()
            if (!nowEnabled) {
                injectionReady = false
                sourceActive = false
            }
        }
        if (nowEnabled) {
            if (attached) ensureStarted()
        } else {
            pcm.stopOutput()
            if (attached) {
                controlExecutor.execute {
                    runCatching {
                        synchronized(selectionLock) {
                            if (readSource() == SOURCE_IPOD) {
                                change2Source(display = 1, id = SOURCE_WECARFLOW)
                                weSelectedSource = false
                            }
                        }
                    }
                }
            }
        }
    }

    /** A new media stream is an explicit reason to select 203 once; later user source changes win. */
    fun onMediaAudioStarted(context: Context?) {
        val active = enabledForMedia()
        synchronized(lock) {
            if (!active) return
            autoSelectArmed = true
            autoSelectStartedMs = SystemClock.elapsedRealtime()
            selectAttempts = 0
        }
        ensureStarted()
    }

    fun setEventListener(listener: ((String) -> Unit)?) {
        eventListener = listener
    }

    /**
     * Select 203 for a fresh media start. Deliberately does nothing after the one-shot switch
     * completed: if the user subsequently changes source, DiPlay observes it but does not fight it.
     */
    fun requestMediaSourceSelection(controller: Any, report: (String) -> Unit) {
        if (!enabledForMedia()) return
        synchronized(selectionLock) {
            if (!injectionReady) {
                ensureStarted()
                report("iPod channel: injection not ready (waiting before selecting 203)")
                return
            }
            val current = readSource(controller)
            if (current == SOURCE_IPOD) {
                source = current
                sourceActive = true
                autoSelectArmed = false
                return
            }
            if (!autoSelectArmed) return
            if (SystemClock.elapsedRealtime() - autoSelectStartedMs > AUTO_SELECT_TIMEOUT_MS) {
                autoSelectArmed = false
                report("iPod channel: select 203 timed out; preserving current source=$current")
                return
            }
            val status = readSourceStatus(controller, SOURCE_IPOD)
            if (status != 3) {
                requestValid("203 status=$status")
                report("iPod channel: waiting for 203 VALID status=$status")
                return
            }
            val result = runCatching { change2Source(controller, 1, SOURCE_IPOD) }.getOrElse {
                report("iPod channel: change2Source(203) failed ${it.javaClass.simpleName}: ${it.message}")
                -1
            }
            try { Thread.sleep(200) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            val actual = readSource(controller)
            selectAttempts++
            report("iPod channel: source previous=$current requested=203 result=$result actual=$actual status=$status attempt=$selectAttempts")
            if (actual == SOURCE_IPOD) {
                source = actual
                sourceActive = true
                autoSelectArmed = false
                weSelectedSource = true
                selectAttempts = 0
                pcm.setOutputAllowed(true)
            } else if (selectAttempts >= MAX_SELECT_ATTEMPTS) {
                autoSelectArmed = false
                report("iPod channel: source switch retry limit reached current=$actual")
            }
        }
    }

    /** Writes decoded media PCM; returns the number of input bytes accepted by the bridge. */
    fun writePcm(data: ByteArray, offset: Int, length: Int, sampleRate: Int, channels: Int): Int {
        if (!routesMediaPcm()) return 0
        if (length <= 0) return 0
        val allowed = sourceActive || autoSelectArmed
        pcm.setOutputAllowed(allowed)
        if (!allowed) return 0
        return pcm.accept(data, offset, length, sampleRate, channels)
    }

    /**
     * Mirrors CarPlay metadata to the native iPod data object. The combo agent polls the JSON
     * file and updates IPODPlayerService's IpodData/artwork, so AV and the instrument cluster
     * show the same song as CarPlay.
     */
    fun publishNowPlaying(
        title: String?,
        artist: String?,
        album: String?,
        durationMs: Long,
        elapsedMs: Long,
        playing: Boolean,
        artwork: Bitmap?,
    ) {
        if (!enabledForMedia()) return
        val context = appContext ?: return
        val work = File(WORK_DIR)
        if (!work.isDirectory) return
        val elapsedSec = (elapsedMs.coerceAtLeast(0) / 1000L)
        val signature = listOf(title.orEmpty(), artist.orEmpty(), album.orEmpty(), durationMs.coerceAtLeast(0).toString(), elapsedSec.toString(), playing.toString()).joinToString("\u0000")
        val coverToWrite: CoverBytes?
        val revision: Int
        val width: Int
        val height: Int
        synchronized(metaLock) {
            val artworkChanged = artwork !== lastArtworkRef
            if (!artworkChanged && signature == lastMetadataSignature) return
            coverToWrite = if (artworkChanged) artwork?.let(::decodeCover) else null
            if (artworkChanged) {
                lastArtworkRef = artwork
                lastCoverRevision = if (artwork != null && coverToWrite != null) lastCoverRevision + 1 else 0
                lastCoverWidth = coverToWrite?.width ?: 0
                lastCoverHeight = coverToWrite?.height ?: 0
            }
            revision = lastCoverRevision
            width = lastCoverWidth
            height = lastCoverHeight
            lastMetadataSignature = signature
        }
        metadataExecutor.execute {
            runCatching {
                if (coverToWrite != null) {
                    val tmp = File(work, "cover.tmp")
                    FileOutputStream(tmp).use { it.write(coverToWrite.bytes) }
                    val dest = File(COVER_PATH)
                    if (!tmp.renameTo(dest)) FileOutputStream(dest).use { it.write(coverToWrite.bytes) }
                }
                val json = JSONObject()
                    .put("title", title.orEmpty())
                    .put("artist", artist.orEmpty())
                    .put("album", album.orEmpty())
                    .put("durationMs", durationMs.coerceAtLeast(0))
                    .put("elapsedMs", elapsedMs.coerceAtLeast(0))
                    .put("playing", playing)
                    .put("coverRev", revision)
                    .put("coverW", width)
                    .put("coverH", height)
                    .put("atMs", System.currentTimeMillis())
                    .toString()
                val tmp = File(work, "nowplaying.tmp")
                tmp.writeText(json)
                if (!tmp.renameTo(File(NOWPLAYING_PATH))) File(NOWPLAYING_PATH).writeText(json)
                PioneerDebugRuntime.log(context, "iPod channel: metadata \"${title.orEmpty()}\" / ${artist.orEmpty()} playing=$playing cover=${width}x${height}")
            }.onFailure { PioneerDebugRuntime.log(context, "iPod channel: metadata publish failed ${it.javaClass.simpleName}") }
        }
    }

    private fun decodeCover(original: Bitmap): CoverBytes? = runCatching {
        // The caller owns and may recycle `original`; copy the pixels before leaving this call.
        val maxDim = max(original.width, original.height).coerceAtLeast(1)
        val scale = min(1f, COVER_MAX_DIMENSION.toFloat() / maxDim.toFloat())
        val width = max(1, (original.width * scale).roundToInt())
        val height = max(1, (original.height * scale).roundToInt())
        val scaled = if (width == original.width && height == original.height) original
            else Bitmap.createScaledBitmap(original, width, height, true)
        val rgb = if (scaled.config == Bitmap.Config.RGB_565) scaled
            else scaled.copy(Bitmap.Config.RGB_565, false)
        val bytes = ByteArray(rgb.width * rgb.height * 2)
        rgb.copyPixelsToBuffer(ByteBuffer.wrap(bytes))
        if (rgb !== scaled) rgb.recycle()
        if (scaled !== original) scaled.recycle()
        CoverBytes(bytes, width, height)
    }.getOrNull()

    fun snapshot(): JSONObject = JSONObject()
        .put("attached", attached)
        .put("enabled", enabled)
        .put("injectionReady", injectionReady)
        .put("source", source)
        .put("sourceActive", sourceActive)
        .put("autoSelectArmed", autoSelectArmed)
        .put("weSelectedSource", weSelectedSource)
        .put("smpPid", injectedSmpPid)
        .put("avPid", guardedAvPid)

    private data class CoverBytes(val bytes: ByteArray, val width: Int, val height: Int)

    private fun startPolling() {
        synchronized(lock) {
            if (listening) return
            listening = true
        }
        poller.scheduleWithFixedDelay(::pollTick, 250, 250, TimeUnit.MILLISECONDS)
    }

    private fun pollTick() {
        if (!attached || !enabledForMedia()) return
        try {
            val current = readSource()
            val previous = source
            source = current
            val nowIpod = current == SOURCE_IPOD
            if (nowIpod != sourceActive) {
                sourceActive = nowIpod
                if (nowIpod) {
                    autoSelectArmed = false
                    pcm.setOutputAllowed(true)
                    debug("iPod channel: source entered 203 (previous=$previous)")
                } else {
                    autoSelectArmed = false
                    weSelectedSource = false
                    pcm.stopOutput()
                    debug("iPod channel: source left 203 -> $current (output suspended)")
                }
            }
            if (nowIpod) {
                autoSelectArmed = false
            } else if (previous == SOURCE_IPOD) {
                weSelectedSource = false
            }
            if (!nowIpod && autoSelectArmed) {
                val status = readSourceStatus(null, SOURCE_IPOD)
                if (status != 3) requestValid("poll status=$status")
            }
            sourcePollErrLogged = false
            if (!injectionReady) ensureStarted()
            maybeRefreshRootStatus()
        } catch (error: Throwable) {
            if (!sourcePollErrLogged) {
                sourcePollErrLogged = true
                debug("iPod channel: source poll unavailable ${error.javaClass.simpleName}: ${error.message}")
            }
        }
    }

    private fun ensureStarted() {
        val context = appContext ?: return
        if (!enabledForMedia()) return
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (starting) return
            if (injectionReady && injectedSmpPid > 0) return
            if (now - lastStartAttemptMs < 2_000) return
            starting = true
            lastStartAttemptMs = now
        }
        rootExecutor.execute {
            try {
                val payload = JSONObject().put("op", "start").put("apk", context.applicationInfo.sourceDir)
                val result = PioneerRootSession.request(context, "IPOD_CHANNEL", payload, 90_000, { true })
                val codeOk = result.optString("code", "OK") == "OK"
                val comboReady = result.optBoolean("comboReady", codeOk)
                val avPid = result.optInt("avPid", 0)
                val avReady = result.optBoolean("avGuardReady", avPid <= 0)
                injectionReady = comboReady && avReady
                injectedSmpPid = result.optInt("smpPid", 0)
                guardedAvPid = avPid
                PioneerDebugRuntime.log(context, "iPod channel: injection result code=${result.optString("code")} combo=$comboReady avGuard=$avReady smp=${result.optInt("smpPid")} av=$avPid")
                syncOutputState()
                if (!injectionReady) {
                    PioneerDebugRuntime.log(context, "iPod channel: injection log=${result.optString("log").take(600).replace('\n', ' ')}")
                }
            } catch (error: Throwable) {
                injectionReady = false
                PioneerDebugRuntime.log(context, "iPod channel: injection failed ${error.javaClass.simpleName}: ${error.message}")
            } finally {
                synchronized(lock) { starting = false }
            }
        }
    }

    private fun maybeRefreshRootStatus() {
        val context = appContext ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRootStatusMs < 3_000) return
        if (starting) return
        lastRootStatusMs = now
        rootExecutor.execute {
            try {
                val status = PioneerRootSession.request(context, "IPOD_CHANNEL", JSONObject().put("op", "status"), 5_000, { true })
                if (status.optString("code") != "OK") return@execute
                val smp = status.optInt("smpPid", -1)
                val av = status.optInt("avPid", -1)
                val comboReady = status.optBoolean("comboReady", false)
                val avReady = status.optBoolean("avGuardReady", av <= 0)
                if (smp > 0 && (smp != injectedSmpPid || !comboReady)) {
                    injectionReady = false
                    injectedSmpPid = 0
                    PioneerDebugRuntime.log(context, "iPod channel: SMP injection lost (pid=$smp comboReady=$comboReady), restarting")
                    ensureStarted()
                    return@execute
                }
                if (av > 0 && (av != guardedAvPid || !avReady)) {
                    PioneerDebugRuntime.log(context, "iPod channel: AV guard refresh needed pid=$av ready=$avReady")
                    rootExecutor.execute {
                        runCatching {
                            val guard = PioneerRootSession.request(context, "IPOD_CHANNEL",
                                JSONObject().put("op", "guard").put("apk", context.applicationInfo.sourceDir), 30_000, { true })
                            guardedAvPid = guard.optInt("avPid", av)
                            val guardOk = guard.optString("code", "OK") == "OK" && guard.optBoolean("avGuardReady", false)
                            injectionReady = comboReady && guardOk
                            syncOutputState()
                            PioneerDebugRuntime.log(context, "iPod channel: AV guard refreshed ok=$guardOk")
                        }
                    }
                }
                val ready = comboReady && avReady
                injectionReady = ready
                syncOutputState()
            } catch (_: Throwable) {
                // Status is advisory; do not tear down an injection that is still playing because one read failed.
            }
        }
    }

    private fun syncOutputState() {
        val allowed = enabledForMedia() && injectionReady && (sourceActive || autoSelectArmed)
        if (allowed) pcm.setOutputAllowed(true) else pcm.stopOutput()
    }

    private fun requestValid(reason: String) {
        val context = appContext ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastValidRequestMs < 2_500) return
        lastValidRequestMs = now
        PioneerDebugRuntime.log(context, "iPod channel: requesting 203 VALID ($reason)")
        rootExecutor.execute {
            runCatching {
                PioneerRootSession.request(context, "IPOD_CHANNEL",
                    JSONObject().put("op", "valid").put("apk", context.applicationInfo.sourceDir), 20_000, { true })
            }
        }
    }

    private fun dispatchEvent(line: String) {
        val listener = eventListener ?: return
        runCatching { listener(line) }.onFailure {
            debug("iPod channel: event listener failed ${it.javaClass.simpleName}")
        }
    }

    private fun debug(message: String) {
        appContext?.let { runCatching { PioneerDebugRuntime.log(it, message) } }
    }

    // ---------------------------------------------------------------- MediaController reflection

    private fun controller(): Any? = mediaController

    private fun readSource(controller: Any? = controller()): Int {
        val c = controller ?: return -1
        return (c.javaClass.getMethod("getCurSource", Int::class.javaPrimitiveType).invoke(c, 1) as Number).toInt()
    }

    private fun readSourceStatus(controller: Any? = controller(), id: Int): Int {
        val c = controller ?: return -1
        return runCatching {
            (c.javaClass.getMethod("getSourceStatus", Int::class.javaPrimitiveType).invoke(c, id) as Number).toInt()
        }.getOrDefault(-1)
    }

    private fun change2Source(controller: Any? = controller(), display: Int, id: Int): Int {
        val c = controller ?: return -1
        return (c.javaClass.getMethod("change2Source", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .invoke(c, display, id) as Number).toInt()
    }
}

/** A small bounded FIFO writer, decoupled from the decoder so a stopped consumer can never block it. */
private class IpodPcmOutput {
    private val lock = Object()
    private val queue = ArrayDeque<ByteArray>(MAX_QUEUED_CHUNKS)
    private val resampleLock = Any()
    private var worker: Thread? = null
    @Volatile private var closed = false
    @Volatile private var allowOutput = false
    private var pendingL = ShortArray(2048)
    private var pendingR = ShortArray(2048)
    private var pendingCount = 0
    private var nextT = 0.0
    private var lastRate = 0
    private var lastChannels = 0
    private var leftover = ByteArray(8)
    private var leftoverLen = 0
    private var staging = ByteArray(0)
    private var stagingLen = 0

    fun setOutputAllowed(allowed: Boolean) {
        var reset = false
        synchronized(lock) {
            if (allowOutput == allowed) return
            allowOutput = allowed
            if (!allowed) {
                queue.clear()
                reset = true
            }
            lock.notifyAll()
        }
        if (reset) resetResampler()
    }

    fun stopOutput() = setOutputAllowed(false)

    fun accept(data: ByteArray, offset: Int, length: Int, sampleRate: Int, channels: Int): Int {
        if (length <= 0) return 0
        synchronized(resampleLock) {
            val rate = sampleRate.takeIf { it > 0 } ?: PCM_RATE
            val ch = channels.coerceAtLeast(1)
            val frameBytes = ch * 2
            if (rate != lastRate || ch != lastChannels) {
                resetResamplerLocked()
                lastRate = rate
                lastChannels = ch
            }
            if (rate == PCM_RATE && ch == 2 && pendingCount == 0 && leftoverLen == 0) {
                appendBytes(data, offset, length)
                return length
            }
            var p = offset
            val end = offset + length
            if (leftoverLen > 0) {
                val need = frameBytes - leftoverLen
                val take = min(need, end - p)
                System.arraycopy(data, p, leftover, leftoverLen, take)
                leftoverLen += take
                p += take
                if (leftoverLen == frameBytes) {
                    appendFrame(leftover, 0, ch)
                    leftoverLen = 0
                }
            }
            while (p + frameBytes <= end) {
                appendFrame(data, p, ch)
                p += frameBytes
            }
            if (p < end) {
                leftoverLen = end - p
                System.arraycopy(data, p, leftover, 0, leftoverLen)
            }
            produce(rate)
            return length
        }
    }

    private fun resetResampler() {
        synchronized(resampleLock) { resetResamplerLocked() }
    }

    private fun resetResamplerLocked() {
        pendingCount = 0
        nextT = 0.0
        leftoverLen = 0
        stagingLen = 0
        lastRate = 0
        lastChannels = 0
    }

    private fun ensurePending(extra: Int) {
        val need = pendingCount + extra
        if (need <= pendingL.size) return
        var size = pendingL.size
        while (size < need) size *= 2
        pendingL = pendingL.copyOf(size)
        pendingR = pendingR.copyOf(size)
    }

    private fun appendFrame(bytes: ByteArray, offset: Int, channels: Int) {
        ensurePending(1)
        val first = sample16(bytes, offset)
        if (channels == 1) {
            pendingL[pendingCount] = first
            pendingR[pendingCount] = first
        } else {
            pendingL[pendingCount] = first
            pendingR[pendingCount] = sample16(bytes, offset + 2)
        }
        pendingCount++
    }

    private fun produce(rate: Int) {
        val step = rate.toDouble() / PCM_RATE.toDouble()
        while (pendingCount >= 2 && nextT + 1.0 < pendingCount.toDouble()) {
            val i = floor(nextT).toInt()
            val frac = nextT - i.toDouble()
            val left = interp(pendingL[i], pendingL[i + 1], frac)
            val right = interp(pendingR[i], pendingR[i + 1], frac)
            appendSample(left)
            appendSample(right)
            nextT += step
        }
        val drop = floor(nextT).toInt()
        if (drop > 0) {
            val remain = pendingCount - drop
            if (remain > 0) {
                System.arraycopy(pendingL, drop, pendingL, 0, remain)
                System.arraycopy(pendingR, drop, pendingR, 0, remain)
            }
            pendingCount = max(0, remain)
            nextT -= drop.toDouble()
        }
    }

    private fun interp(a: Short, b: Short, frac: Double): Int {
        val value = a.toDouble() + (b.toDouble() - a.toDouble()) * frac
        return value.roundToInt().coerceIn(-32768, 32767)
    }

    private fun appendSample(value: Int) {
        if (stagingLen + 2 > staging.size) {
            staging = staging.copyOf(max(4096, staging.size * 2))
        }
        staging[stagingLen++] = (value and 0xFF).toByte()
        staging[stagingLen++] = ((value shr 8) and 0xFF).toByte()
        emitFullChunks()
    }

    private fun appendBytes(data: ByteArray, offset: Int, length: Int) {
        if (stagingLen + length > staging.size) {
            staging = staging.copyOf(max(4096, stagingLen + length))
        }
        System.arraycopy(data, offset, staging, stagingLen, length)
        stagingLen += length
        emitFullChunks()
    }

    private fun emitFullChunks() {
        while (stagingLen >= PCM_CHUNK_BYTES) {
            val chunk = staging.copyOfRange(0, PCM_CHUNK_BYTES)
            val remain = stagingLen - PCM_CHUNK_BYTES
            if (remain > 0) System.arraycopy(staging, PCM_CHUNK_BYTES, staging, 0, remain)
            stagingLen = remain
            enqueue(chunk)
        }
    }

    private fun enqueue(chunk: ByteArray) {
        synchronized(lock) {
            if (!allowOutput) return
            if (queue.size >= MAX_QUEUED_CHUNKS) queue.removeFirst()
            queue.addLast(chunk)
            lock.notifyAll()
        }
    }

    private fun sample16(data: ByteArray, offset: Int): Short {
        val lo = data[offset].toInt() and 0xFF
        val hi = data[offset + 1].toInt()
        return ((hi shl 8) or lo).toShort()
    }

    fun setOutputAllowedForTest(allowed: Boolean) = setOutputAllowed(allowed)

    private fun startWorker() {
        if (worker != null) return
        worker = Thread({ writerLoop() }, "diplay-ipod-pcm-writer").apply {
            isDaemon = true
            start()
        }
    }

    private fun writerLoop() {
        var fd: FileDescriptor? = null
        while (!closed) {
            val chunk: ByteArray
            synchronized(lock) {
                while (!closed && (queue.isEmpty() || !allowOutput)) {
                    if (!allowOutput) queue.clear()
                    lock.wait(100)
                }
                if (closed) break
                chunk = queue.first()
            }
            if (fd == null) {
                fd = openFifo()
                if (fd == null) {
                    Thread.sleep(10)
                    continue
                }
            }
            val ok = writeChunk(fd, chunk)
            if (ok) {
                synchronized(lock) {
                    if (queue.isNotEmpty()) queue.removeFirst()
                }
            } else {
                runCatching { fd?.let(Os::close) }
                fd = null
                Thread.sleep(5)
            }
        }
        runCatching { fd?.let(Os::close) }
    }

    private fun openFifo(): FileDescriptor? = runCatching {
        Os.open(FIFO_PATH, OsConstants.O_WRONLY or OsConstants.O_NONBLOCK, 0)
    }.getOrNull()

    private fun writeChunk(fd: FileDescriptor, chunk: ByteArray): Boolean {
        var offset = 0
        val deadline = SystemClock.elapsedRealtime() + 250
        while (offset < chunk.size) {
            if (!allowOutput || closed) return false
            try {
                val written = Os.write(fd, chunk, offset, chunk.size - offset)
                if (written > 0) {
                    offset += written
                    continue
                }
            } catch (error: ErrnoException) {
                if (error.errno != OsConstants.EAGAIN) return false
            }
            if (SystemClock.elapsedRealtime() >= deadline) return false
            Thread.sleep(2)
        }
        return true
    }

    init { startWorker() }

    private companion object {
        const val PCM_RATE = 44100
        const val PCM_CHUNK_BYTES = 4800
        const val MAX_QUEUED_CHUNKS = 8
        const val FIFO_PATH = "/data/local/tmp/diplay-ipod/pcm.fifo"
    }
}


/** Tails the append-only event file written by the native iPod hooks. */
private class IpodEventTailer {
    private val lock = Any()
    private var thread: Thread? = null
    @Volatile private var running = false
    private var offset = 0L

    fun start(context: Context, onLine: (String) -> Unit) {
        synchronized(lock) {
            if (running) return
            running = true
            val file = File(EVENTS_PATH)
            offset = if (file.isFile) file.length() else 0L
            thread = Thread({ loop(context, file, onLine) }, "diplay-ipod-events").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            running = false
            thread?.interrupt()
            thread = null
        }
    }

    private fun loop(context: Context, file: File, onLine: (String) -> Unit) {
        val pending = StringBuilder()
        while (running) {
            try {
                if (!file.isFile) {
                    Thread.sleep(200)
                    continue
                }
                val length = file.length()
                if (length < offset) {
                    offset = 0L
                    pending.setLength(0)
                }
                if (length > offset) {
                    val max = min(64 * 1024L, length - offset).toInt()
                    val bytes = ByteArray(max)
                    RandomAccessFile(file, "r").use { raf ->
                        raf.seek(offset)
                        val count = raf.read(bytes)
                        if (count > 0) {
                            offset += count
                            pending.append(String(bytes, 0, count, Charsets.UTF_8))
                        }
                    }
                    while (true) {
                        val end = pending.indexOf("\n")
                        if (end < 0) break
                        val line = pending.substring(0, end).trim()
                        pending.delete(0, end + 1)
                        if (line.isNotEmpty()) runCatching { onLine(line) }
                    }
                    if (pending.length > 8192) pending.delete(0, pending.length - 8192)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            } catch (_: Throwable) {
                // Keep tailing after a transient permission or truncated-file error.
                pioneerLog(context, "iPod channel: event tail retry")
            }
            try { Thread.sleep(150) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return }
        }
    }

    private fun pioneerLog(context: Context, message: String) {
        runCatching { PioneerDebugRuntime.log(context, message) }
    }

    private companion object {
        const val EVENTS_PATH = "/data/local/tmp/diplay-ipod/events.log"
    }
}
