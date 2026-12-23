package com.shilapi.xcertplay.network

import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import com.shilapi.xcertplay.orchestration.ConnectionDiagnosticLines
import com.shilapi.xcertplay.transport.EthernetIpv6Codec
import com.shilapi.xcertplay.transport.NcmUsbBridge
import com.shilapi.xcertplay.transport.UsbNeighborDiscovery
import java.io.Closeable
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/**
 * Moves IPv6 packets between an Android VpnService tun and the iPhone NCM Ethernet link.
 *
 * NCM carries Ethernet frames while the tun is a layer-3 device, so this bridge strips and
 * restores the Ethernet II header. Solicitations for our USB address are answered on the
 * Ethernet side. On one MT6580/Android 8.1 unit, multicast routing through Wi-Fi coincided
 * with failed USB neighbor discovery.
 */
internal interface Ipv6NcmTransport : Closeable {
    /** The shared USB descriptor and endpoints for the Pioneer native VPN path. */
    val usbFd: Int get() = -1
    val inEndpointAddress: Int get() = 0
    val outEndpointAddress: Int get() = 0
    fun recv(timeoutMillis: Long): ByteArray?
    fun send(frame: ByteArray, timeoutMillis: Int): Boolean
    fun sendMeasured(frame: ByteArray, timeoutMillis: Int): NcmUsbBridge.WriteResult =
        if (send(frame, timeoutMillis)) {
            NcmUsbBridge.WriteResult(frame.size, frame.size, NcmUsbBridge.WriteFailure.NONE, 0, 0)
        } else {
            NcmUsbBridge.WriteResult(0, frame.size, NcmUsbBridge.WriteFailure.UNKNOWN, 0, 0)
        }
    fun trySendAdvertisement(frame: ByteArray, timeoutMillis: Int): Boolean
}

private class UsbIpv6NcmTransport(private val bridge: NcmUsbBridge) : Ipv6NcmTransport {
    override val usbFd: Int get() = bridge.usbFd
    override val inEndpointAddress: Int get() = bridge.inEndpointAddress
    override val outEndpointAddress: Int get() = bridge.outEndpointAddress
    override fun recv(timeoutMillis: Long) = bridge.recv(timeoutMillis)
    override fun send(frame: ByteArray, timeoutMillis: Int) = bridge.send(frame, timeoutMillis)
    override fun sendMeasured(frame: ByteArray, timeoutMillis: Int) = bridge.sendMeasured(frame, timeoutMillis)
    override fun trySendAdvertisement(frame: ByteArray, timeoutMillis: Int) =
        bridge.trySendAdvertisement(frame, timeoutMillis)
    override fun close() = bridge.close()
}

internal interface Ipv6Tun : Closeable {
    /** The tun descriptor for the Pioneer native VPN path. */
    val fd: Int get() = -1
    fun input(): InputStream
    fun output(): OutputStream
}

private class DescriptorIpv6Tun(private val descriptor: ParcelFileDescriptor) : Ipv6Tun {
    override val fd: Int get() = descriptor.fd
    override fun input(): InputStream = FileInputStream(descriptor.fileDescriptor)
    override fun output(): OutputStream = FileOutputStream(descriptor.fileDescriptor)
    override fun close() = descriptor.close()
}

internal class Ipv6NcmBridge(
    private val ncm: Ipv6NcmTransport,
    private val tun: Ipv6Tun,
    private val hostMac: ByteArray,
    private val hostAddress: ByteArray,
    /** Runs first on each pump thread; a failure leaves that thread at its default priority. */
    private val raisePumpPriority: () -> Unit = ::raiseToAudioPriority,
    /** The scheduling priority the calling thread really has, read after the raise for the report. */
    private val pumpPriority: () -> Int = ::currentThreadPriority,
    /** Takes one report line per pump thread when it starts; it must not block. */
    private val onDiagnostic: (String) -> Unit = {},
    private val onError: (Throwable) -> Unit,
) : Closeable {
    constructor(
        ncm: NcmUsbBridge,
        tun: ParcelFileDescriptor,
        hostMac: ByteArray,
        hostAddress: ByteArray,
        onError: (Throwable) -> Unit,
    ) : this(
        UsbIpv6NcmTransport(ncm), DescriptorIpv6Tun(tun), hostMac, hostAddress,
        onDiagnostic = ncm::diagnostic, onError = onError,
    )

    init {
        require(hostMac.size == EthernetIpv6Codec.MAC_BYTES) { "hostMac must be 6 bytes" }
        require(hostAddress.size == 16) { "hostAddress must be IPv6" }
    }

    @Volatile
    private var peerMac: ByteArray? = null
    private var loggedInbound = false
    private var loggedOutbound = false
    private var loggedWaitingForPeer = false
    private var inboundLogBudget = 16
    private var inboundTcpLogBudget = 16
    private var outboundLogBudget = 24
    private val running = AtomicBoolean(false)
    private var nativeHandle = 0L
    private val nativePackets get() = com.shilapi.xcertplay.pioneer.PioneerVpnPacketNative
    private lateinit var ncmToTunThread: Thread
    private lateinit var tunToNcmThread: Thread

    fun start() {
        check(running.compareAndSet(false, true)) { "bridge is already started" }
        try {
            if (com.shilapi.xcertplay.pioneer.PioneerUsbPolicy.matchesDevice()) {
                com.shilapi.xcertplay.pioneer.PioneerConnectionTasks.update("buffers", "RUNNING")
                nativeHandle = nativePackets.create(tun.fd, hostMac, hostAddress)
                check(nativeHandle != 0L) { "VPN native packet context unavailable; no fallback" }
                check(nativePackets.prepareUsbContext(
                    nativeHandle, ncm.usbFd, ncm.inEndpointAddress, ncm.outEndpointAddress,
                ) == 0) { "VPN native USBFS context initialization failed" }
                val ownerSession = com.shilapi.xcertplay.pioneer.PioneerWiredSession.sessionId
                val snapshot = {
                    synchronized(this) {
                        check(nativeHandle != 0L && com.shilapi.xcertplay.pioneer.PioneerWiredSession.isCurrent(ownerSession)) {
                            "VPN native session already closed"
                        }
                        nativePackets.snapshotJson(nativeHandle)
                    }
                }
                publishActiveSnapshot(snapshot)
                com.shilapi.xcertplay.pioneer.PioneerDebugRuntime.vpnNativeSnapshot = snapshot
                com.shilapi.xcertplay.pioneer.PioneerDebugRuntime.vpnEnableBatching = {
                    synchronized(this) {
                        nativeHandle != 0L && com.shilapi.xcertplay.pioneer.PioneerWiredSession.isCurrent(ownerSession) &&
                            nativePackets.enableBatching(nativeHandle) == 0
                    }
                }
                diagnostic("VPN_DATAPATH native USB receiveRequests=4 sendRequests=2 batchPackets=8; no batch wait")
            }
            ncmToTunThread = Thread({
                if (nativeHandle == 0L) runNcmToTun()
                else runNativeUrbReceiver()
            }, "ncm-ipv6-in").apply { isDaemon = true }
            tunToNcmThread = Thread({
                if (nativeHandle == 0L) runTunToNcm()
                else runNativeUrbSender()
            }, "ncm-ipv6-out").apply { isDaemon = true }
            ncmToTunThread.start()
            tunToNcmThread.start()
        } catch (error: Throwable) {
            runCatching { close() }.onFailure(error::addSuppressed)
            throw error
        }
    }

    @Synchronized override fun close() {
        if (!running.getAndSet(false) && nativeHandle == 0L) return
        publishActiveSnapshot(null)
        com.shilapi.xcertplay.pioneer.PioneerDebugRuntime.vpnNativeSnapshot = null
        com.shilapi.xcertplay.pioneer.PioneerDebugRuntime.vpnEnableBatching = null
        if (nativeHandle != 0L) {
            nativePackets.stop(nativeHandle)
            // Native workers must cancel/reap their URBs while the shared USB FD is still open.
            if (::ncmToTunThread.isInitialized) join(ncmToTunThread)
            if (::tunToNcmThread.isInitialized) join(tunToNcmThread)
            check((!::ncmToTunThread.isInitialized || !ncmToTunThread.isAlive) &&
                (!::tunToNcmThread.isInitialized || !tunToNcmThread.isAlive)) { "VPN URBs did not quiesce; USB context retained" }
            ncm.close()
            nativePackets.close(nativeHandle)
            nativeHandle = 0L
            tun.close()
        } else {
            // Stop TUN writes before closing NCM. One MT6580 unit panicked during USB teardown;
            // the capture suggests a race but does not establish its complete cause.
            try {
                tun.close()
            } finally {
                if (::tunToNcmThread.isInitialized) join(tunToNcmThread)
                try {
                    ncm.close()
                } finally {
                    if (::ncmToTunThread.isInitialized) join(ncmToTunThread)
                }
            }
        }
    }

    private fun runNativeUrbReceiver() {
        try {
            val result = nativePackets.runUsbReceiver(
                nativeHandle,
                ncm.usbFd,
                ncm.inEndpointAddress,
                ncm.outEndpointAddress,
                com.shilapi.xcertplay.pioneer.PioneerVpnIoPolicy.RECEIVE_REQUESTS,
            )
            if (running.get() && result < 0) {
                onError(IOException("VPN_NATIVE_URB_RX_FAILED rc=$result"))
            }
        } catch (error: Exception) { if (running.get()) onError(error) }
    }

    private fun runNativeUrbSender() {
        try {
            // Idempotent promotion only: startup must never overwrite a concurrent
            // first-frame callback by lowering its already-enabled batch limit.
            if (com.shilapi.xcertplay.pioneer.PioneerWiredSession.current?.firstFrame == true)
                check(nativePackets.enableBatching(nativeHandle) == 0)
            val result = nativePackets.runUsbSender(
                nativeHandle,
                ncm.usbFd,
                ncm.outEndpointAddress,
                com.shilapi.xcertplay.pioneer.PioneerVpnIoPolicy.SEND_REQUESTS,
            )
            if (running.get() && result < 0) {
                onError(IOException("VPN_NATIVE_URB_TX_FAILED rc=$result"))
            }
        } catch (error: Exception) { if (running.get()) onError(error) }
    }

    private fun runNcmToTun() {
        raiseAndReportPriority("in")
        val output = tun.output()
        try {
            while (running.get()) {
                val frame = ncm.recv(READ_TIMEOUT_MILLIS) ?: continue
                val ipv6 = EthernetIpv6Codec.parseIpv6View(frame) ?: continue
                peerMac = ipv6.sourceMac
                if (!loggedInbound) {
                    loggedInbound = true
                    diagnostic(
                        "ncm first inbound ipv6 bytes=${ipv6.payloadLength} " +
                            "peer=${ipv6.sourceMac.macString()}",
                    )
                }
                if (inboundLogBudget > 0) {
                    inboundLogBudget--
                    diagnostic("ncm inbound ${frame.summary(ipv6.payloadOffset)}")
                }
                if (ipv6.payloadLength >= 60 && frame[ipv6.payloadOffset + 6].toInt() and 255 == 6 && inboundTcpLogBudget > 0) {
                    inboundTcpLogBudget--
                    diagnostic("NCM_TCP ${frame.summary(ipv6.payloadOffset)} flags=0x${(frame[ipv6.payloadOffset + 53].toInt() and 255).toString(16)}")
                }
                // Avoid allocating an extra packet copy for video/audio/TCP traffic.
                val advertisement = if (ipv6.payloadLength >= 64 &&
                    frame[ipv6.payloadOffset + 6].toInt() == 58 &&
                    (frame[ipv6.payloadOffset + 40].toInt() and 0xff) == 135
                ) {
                    UsbNeighborDiscovery.advertisement(
                        frame.copyOfRange(ipv6.payloadOffset, ipv6.payloadOffset + ipv6.payloadLength),
                        hostAddress,
                        hostMac,
                    )
                } else null
                if (advertisement != null) {
                    if (ncm.trySendAdvertisement(
                            EthernetIpv6Codec.build(hostMac, ipv6.sourceMac, advertisement),
                            ADVERTISEMENT_WRITE_TIMEOUT_MILLIS,
                        )
                    ) {
                        Log.i(TAG, "ncm answered USB neighbor solicitation directly")
                        continue
                    }
                } else {
                    // Pioneer firmware previously sent its NS through the TUN, whose kernel never answered.
                    // Keep the Camry fallback only where the standard advertisement declined the packet.
                    val neighborReply = PioneerNcmNeighborDiscovery.reply(frame, hostAddress, hostMac)
                    if (neighborReply != null && ncm.trySendAdvertisement(
                            neighborReply, ADVERTISEMENT_WRITE_TIMEOUT_MILLIS,
                        )
                    ) {
                        diagnostic("PIONEER_NDP_REPLY neighbor advertisement submitted bytes=${neighborReply.size}")
                        continue
                    }
                }
                output.write(frame, ipv6.payloadOffset, ipv6.payloadLength)
            }
        } catch (error: IOException) {
            if (running.get()) onError(error)
        } catch (error: RuntimeException) {
            if (running.get()) onError(error)
        }
    }

    private fun runTunToNcm() {
        raiseAndReportPriority("out")
        val input = tun.input()
        val buffer = ByteArray(TUN_READ_BYTES)
        try {
            while (running.get()) {
                val length = input.read(buffer)
                if (length == -1) {
                    if (running.get()) onError(IOException("NCM IPv6 tunnel closed"))
                    return
                }
                // Android's TUN fd may transiently report a zero-byte read while its network is
                // being registered. It is neither EOF (-1) nor an IPv6 packet.
                if (length == 0) {
                    LockSupport.parkNanos(ZERO_READ_BACKOFF_NANOS)
                    continue
                }
                val tunPacket = buffer.copyOf(length)
                val ipv6 = EthernetIpv6Codec.addNeighborAdvertisementTargetMac(tunPacket, hostMac)
                if (ipv6.size != tunPacket.size) {
                    diagnostic("ncm added target-link-layer option to neighbor advertisement")
                }
                if (outboundLogBudget > 0) {
                    outboundLogBudget--
                    diagnostic("ncm outbound ${ipv6.summary(0)}")
                }
                val multicastMac = EthernetIpv6Codec.multicastDestinationMac(ipv6)
                val mac = multicastMac ?: peerMac
                if (mac == null) {
                    if (!loggedWaitingForPeer) {
                        loggedWaitingForPeer = true
                        diagnostic("ncm deferred outbound unicast bytes=$length until peer MAC is learned")
                    }
                    continue
                }
                if (!loggedOutbound) {
                    loggedOutbound = true
                    diagnostic(
                        "ncm first outbound ipv6 bytes=$length destination=${mac.macString()} multicast=${multicastMac != null}",
                    )
                }
                val frame = EthernetIpv6Codec.build(hostMac, mac, ipv6)
                sendFrame(frame)
            }
        } catch (error: IOException) {
            if (running.get()) onError(error)
        } catch (error: RuntimeException) {
            if (running.get()) onError(error)
        }
    }

    private fun sendFrame(frame: ByteArray) {
        // A failed ioctl may have delivered a prefix without reporting its length. Retain no
        // silent drops and never blindly replay UDP/control packets with uncertain delivery.
        requireCompleteWrite(ncm.sendMeasured(frame, WRITE_TIMEOUT_MILLIS))
    }

    /**
     * A refused raise leaves no other trace, and a report then reads "priority did not help" for a change that
     * never applied (#1177). Nothing here may throw into the pump.
     */
    private fun raiseAndReportPriority(pump: String) {
        val refused = runCatching(raisePumpPriority).exceptionOrNull()
        runCatching {
            val nice = runCatching(pumpPriority).getOrNull()
            val refusedBy = refused?.javaClass?.simpleName?.ifEmpty { "Throwable" }
            onDiagnostic(ConnectionDiagnosticLines.ncmPumpPriority(pump, nice, refusedBy))
        }
    }

    private fun join(thread: Thread) {
        if (thread === Thread.currentThread()) return
        try {
            thread.join(JOIN_TIMEOUT_MILLIS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        if (thread.isAlive) thread.interrupt()
    }

    private fun diagnostic(message: String) {
        Log.i(TAG, message)
        runCatching { onDiagnostic(message) }
    }

    private fun ByteArray.macString(): String =
        joinToString(":") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun ByteArray.summary(offset: Int): String {
        val payloadBytes = size - offset
        if (payloadBytes < 40) return "truncated bytes=$payloadBytes"
        val source = InetAddress.getByAddress(copyOfRange(offset + 8, offset + 24)).hostAddress
        val destination = InetAddress.getByAddress(copyOfRange(offset + 24, offset + 40)).hostAddress
        val nextHeader = this[offset + 6].toInt() and 0xff
        val detail = when {
            nextHeader == 6 && payloadBytes >= 44 -> " tcp=${u16(offset + 40)}->${u16(offset + 42)}"
            nextHeader == 17 && payloadBytes >= 44 -> " udp=${u16(offset + 40)}->${u16(offset + 42)}"
            nextHeader == 58 && payloadBytes >= 41 -> " icmp6=${this[offset + 40].toInt() and 0xff}"
            else -> ""
        }
        return "bytes=$payloadBytes src=$source dst=$destination next=$nextHeader$detail"
    }

    private fun ByteArray.u16(offset: Int): Int =
        ((this[offset].toInt() and 0xff) shl 8) or (this[offset + 1].toInt() and 0xff)

    companion object {
        @Synchronized fun prepare() {
            com.shilapi.xcertplay.pioneer.PioneerConnectionTasks.update("components", "RUNNING")
            com.shilapi.xcertplay.pioneer.PioneerVpnPacketNative.prepare()
            com.shilapi.xcertplay.pioneer.PioneerConnectionTasks.update("components", "COMPLETE")
        }
        @Volatile
        var activeSnapshot: (() -> org.json.JSONObject)? = null
            private set

        private fun publishActiveSnapshot(snapshot: (() -> org.json.JSONObject)?) {
            activeSnapshot = snapshot
        }

        internal fun requireCompleteWrite(result: NcmUsbBridge.WriteResult) {
            if (!result.completed) throw IOException("VPN_NCM_WRITE_FAILED failure=${result.failure} " +
                "transferred=${result.transferred} expected=${result.expected}; delivery unconfirmed, reconnect required")
        }

        const val TAG = "xcertplay-usb"
        const val READ_TIMEOUT_MILLIS = 1_000L
        const val WRITE_TIMEOUT_MILLIS = 2_000
        const val ADVERTISEMENT_WRITE_TIMEOUT_MILLIS = 50
        const val TUN_READ_BYTES = 4_096
        const val ZERO_READ_BACKOFF_NANOS = 1_000_000L
        const val JOIN_TIMEOUT_MILLIS = 2_000L
    }
}

/**
 * Every wired packet passes through the two pump threads: the audio that the receive thread waits for at audio
 * priority (#737), and the TCP acknowledgements without which the iPhone stops sending video. At the default
 * priority they ran below the audio threads they feed. Whether that is what holds the picture back behind a
 * 360° camera is not established (#1177). On a working link both threads block on USB or on the tunnel between
 * packets, so neither holds a core at this priority.
 */
private fun raiseToAudioPriority() = Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)

private fun currentThreadPriority(): Int = Process.getThreadPriority(Process.myTid())
