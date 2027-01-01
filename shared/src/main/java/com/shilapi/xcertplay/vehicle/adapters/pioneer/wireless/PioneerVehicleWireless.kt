package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.content.Context
import android.os.SystemClock
import java.io.Closeable
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean
import com.shilapi.xcertplay.network.WirelessStartupException
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream

/** This backend never replaces a standard Bluetooth path unless explicitly selected. */
object PioneerVehicleWireless {
    private const val BOOT_SYNC_GRACE_MILLIS = 30_000L
    private const val TARGET_CONNECT_TIMEOUT_MILLIS = 25_000L
    private const val ROLLBACK_CONNECT_TIMEOUT_MILLIS = 15_000L

    data class Phone(val name: String, val address: String, val connected: Boolean = false)

    sealed class SwitchResult {
        object AlreadyConnected : SwitchResult()
        object Switched : SwitchResult()
        data class Failed(val rolledBack: Boolean) : SwitchResult()
    }

    fun connectedIphone(): Phone? = if (supported()) PioneerBluetoothSnapshot().connectedIphone() else null
    fun supported(): Boolean = com.shilapi.xcertplay.pioneer.CamryAdaptation.enabled()
    /** Passive diagnostic snapshot: no adapter initialization, native callbacks or recovery. */
    fun diagnosticSnapshot(target: String?): String {
        if (!supported()) return "Camry adaptation disabled"
        return PioneerBluetoothSnapshot.diagnosticReport(target)
    }
    fun phones(): List<Phone> {
        PioneerBlueforceNative.verifyRuntime()
        check(supported()) { "Camry A-navigation adaptation is disabled" }
        return PioneerBluetoothSnapshot().phones()
    }
    fun preflight(context: Context, target: String?, cancelled: AtomicBoolean, log: (String) -> Unit, waiting: () -> Unit = {}, initialState: (Boolean) -> Unit = {}) {
        check(supported()) { "Camry A-navigation adaptation is disabled" }
        com.shilapi.xcertplay.media.PioneerNativeOpusEncoder.configure(context)
        PioneerBlueforceNative.verifyRuntime()
        synchronized(lock) { leases.prepare { it.close() } }
        // VALIDATION BUILD: profile recovery is intentionally disabled.
        // val recovery=PioneerBootProfileRecovery(context,cancelled,log)
        // val reconnect=PioneerAudioReconnect(context,cancelled,log)
        // Register before querying, and remain passive until the OEM has connected
        // the selected phone. Broadcasts only wake the read-only snapshot query.
        val snapshot=PioneerBluetoothSnapshot(log)
        val startedAt=SystemClock.elapsedRealtime()
        val bluetoothDeadline = startedAt + PioneerBluetoothWait.TIMEOUT_MILLIS
        var selectedAddress: String?=null
        var firstRead=true
        var announced=false
        fun noteInitial(connected: Boolean) {
            if (firstRead) { firstRead=false;runCatching { initialState(connected) } }
            if (!connected && !announced) { announced=true;waiting() }
        }
        fun awaitOemConnection() {
            PioneerBluetoothWait.await(context,{
                selectedAddress=snapshot.connectedAddress(target)
                log("Pioneer preflight target=${target ?: "<auto>"} connectedAddress=${selectedAddress ?: "<none>"}")
                if(firstRead) { firstRead=false;runCatching { initialState(selectedAddress!=null) } }
                selectedAddress!=null
            },cancelled::get,waiting,log,deadlineMillis=bluetoothDeadline)
        }
        if (target.isNullOrBlank()) {
            awaitOemConnection()
            // A journal is not permission to interfere with boot auto-connect. Restore
            // only after ordinary HFP/A2DP is present; retain it on any recovery failure.
            // VALIDATION BUILD: do not replay or validate any old rollback journal.
            // if(!reconnect.recoverIfNeeded(snapshot) || !recovery.recoverIfNeeded(snapshot))
            //     throw com.shilapi.xcertplay.network.WirelessStartupException(
            //         com.shilapi.xcertplay.network.WirelessStartupFailure.BLUETOOTH_NOT_CONNECTED,
            //         "蓝牙连接已变化，请连接后重试")
            // connectProfile can change the connection state even during rollback.
            awaitOemConnection()
        } else {
            // A selected iPhone is not necessarily the one the head unit connects on boot:
            // wait for the paired list, then actively sync the vehicle Bluetooth profiles
            // to the selected phone instead of waiting for the OEM auto-connect to fail.
            val deadline=startedAt+BOOT_SYNC_GRACE_MILLIS
            while (!cancelled.get() && !Thread.currentThread().isInterrupted) {
                val phones=runCatching { snapshot.phones() }.getOrNull().orEmpty()
                val selected=phones.firstOrNull { PioneerBlueforceNative.sameAddress(it.address,target) }
                when (PioneerPhoneSwitchPolicy.bootSyncAction(
                    selectedPaired=selected!=null,
                    selectedConnected=selected?.connected==true,
                    pairedCount=phones.size,
                    waitedMillis=SystemClock.elapsedRealtime()-startedAt,
                    graceMillis=BOOT_SYNC_GRACE_MILLIS,
                )) {
                    PioneerPhoneSwitchPolicy.BootSyncAction.ALREADY_CONNECTED -> {
                        noteInitial(true);selectedAddress=target;break
                    }
                    PioneerPhoneSwitchPolicy.BootSyncAction.SYNC_SELECTED -> {
                        noteInitial(false)
                        val other=phones.firstOrNull {
                            !PioneerBlueforceNative.sameAddress(it.address,target) && it.connected
                        }
                        log("WIRELESS_SEGMENT name=bt_boot_sync start pairedCount=${phones.size} otherConnected=${other!=null}")
                        val result=switchPhone(target,other?.address,log) { cancelled.get() }
                        if (cancelled.get()) throw InterruptedIOException("Vehicle Bluetooth boot sync cancelled")
                        when (result) {
                            is SwitchResult.Switched, SwitchResult.AlreadyConnected -> selectedAddress=target
                            is SwitchResult.Failed -> throw WirelessStartupException(
                                WirelessStartupFailure.BLUETOOTH_NOT_CONNECTED,
                                if (result.rolledBack)
                                    "所选 iPhone 蓝牙未连接，已恢复另一部手机；请确认所选 iPhone 在车内且蓝牙开启后重试"
                                else "所选 iPhone 蓝牙未连接；请确认所选 iPhone 在车内且蓝牙开启后重试")
                        }
                        break
                    }
                    PioneerPhoneSwitchPolicy.BootSyncAction.WAIT_FOR_PAIRED_LIST -> {
                        noteInitial(false)
                        if (SystemClock.elapsedRealtime()>=deadline) throw WirelessStartupException(
                            WirelessStartupFailure.BLUETOOTH_NOT_CONNECTED,
                            "未找到所选 iPhone 的车机蓝牙配对；请在原厂蓝牙设置中配对后重试")
                        Thread.sleep(250)
                    }
                    PioneerPhoneSwitchPolicy.BootSyncAction.SELECTED_NOT_PAIRED -> throw WirelessStartupException(
                        WirelessStartupFailure.BLUETOOTH_NOT_CONNECTED,
                        "未找到所选 iPhone 的车机蓝牙配对；请在原厂蓝牙设置中配对后重试")
                }
            }
            if (cancelled.get()) throw InterruptedIOException("Vehicle Bluetooth boot sync cancelled")
        }
        log("WIRELESS_SEGMENT name=bt_oem_wait durMs=${SystemClock.elapsedRealtime()-startedAt} result=connected")
        val adapter=PioneerAdapter().apply { initialize() }
        // Single readiness definition: Binder snapshot + vendor SDK must agree. Waits out the
        // HFP-first/A2DP-later transition instead of failing with "Bluetooth not connected".
        val selected=PioneerBluetoothReadiness.await(
            adapter,checkNotNull(selectedAddress),cancelled::get,log)
        val selectedProfiles=PioneerBinder(log).output(80,selected.handle)
        log("Pioneer preflight ready target=${selected.address} profiles=${selectedProfiles ?: "<unknown>"}")
        PioneerBlueforceNative.verifyRuntime()
        val baseline=PioneerCallbackRepair(context,cancelled,log).audit()
        val active=baseline.ports.filter { it.connected || it.lowerStatus!=0 }
        if(active.isNotEmpty()) {
            check(active.size==1 && active.single().index==0 && active.single().connected &&
                active.single().lowerStatus==0 && PioneerBlueforceNative.sameAddress(active.single().address,selected.address) &&
                PioneerCallbackRepair.ownsPreviousPort(context,selected.address,active.single().uuid)) {
                "Vehicle serial port is already in use by an unconfirmed owner"
            }
            // Actual disconnect is performed by prepareBaseline, after all ownership checks.
        }
    }

    /**
     * Actively switches the vehicle Bluetooth profiles to [targetAddress].
     *
     * The vendor firmware keeps Apple-serial candidates for every paired phone, so a switch
     * must first request the target phone's connect mask, wait for HFP/A2DP to come up and
     * roll back to [previousAddress] when the target never connects.
     */
    fun switchPhone(
        targetAddress: String,
        previousAddress: String?,
        log: (String) -> Unit,
        cancelled: () -> Boolean = { false },
    ): SwitchResult = synchronized(lock) {
        check(supported()) { "Camry A-navigation adaptation is disabled" }
        PioneerBlueforceNative.verifyRuntime()
        val startedAt=SystemClock.elapsedRealtime()
        val snapshot=PioneerBluetoothSnapshot(log)
        val adapter=PioneerAdapter().apply { initialize() }
        val binder=PioneerBinder(log)
        val paired=adapter.paired()
        val target=paired.singleOrNull { PioneerBlueforceNative.sameAddress(it.address,targetAddress) }
            ?: return SwitchResult.Failed(false)
        val others=paired.filter { !PioneerBlueforceNative.sameAddress(it.address,targetAddress) }
        val other=others.firstOrNull { snapshot.connectedAddress(it.address)!=null }
            ?: previousAddress?.let { previous -> others.firstOrNull { PioneerBlueforceNative.sameAddress(it.address,previous) } }
        if (snapshot.connectedAddress(targetAddress)!=null && other==null) {
            log("SWITCH_SEGMENT result=already-connected durMs=0")
            return SwitchResult.AlreadyConnected
        }
        val previousConfigured=other?.let { binder.output(81,it.handle) }
        val targetConfigured=binder.output(81,target.handle) ?: 0
        val supportedMask=binder.output(79,target.handle) ?: 0
        val requested=PioneerPhoneSwitchPolicy.requestedMask(targetConfigured,previousConfigured,supportedMask)
        log("SWITCH_SEGMENT targetConfigured=$targetConfigured previousConfigured=$previousConfigured " +
            "supported=$supportedMask requested=$requested")
        if (requested==0) {
            log("SWITCH_SEGMENT result=failed reason=no-connectable-profile")
            return SwitchResult.Failed(false)
        }
        val accepted=try { adapter.connectProfiles(target,requested) } catch (failure: Throwable) {
            log("SWITCH_SEGMENT switch threw ${failure.javaClass.simpleName}: ${failure.message}")
            false
        }
        if (accepted && awaitPhoneConnected(snapshot,adapter,targetAddress,TARGET_CONNECT_TIMEOUT_MILLIS,log,cancelled)) {
            log("SWITCH_SEGMENT result=switched durMs=${SystemClock.elapsedRealtime()-startedAt}")
            return SwitchResult.Switched
        }
        var rolledBack=false
        if (accepted) {
            if (other==null || previousConfigured==null) {
                // A cancelled switch must not race the next generation's boot-sync IPCs.
                if (cancelled()) {
                    log("SWITCH_SEGMENT rollback skipped reason=cancelled")
                } else {
                    runCatching { adapter.connectProfiles(target,targetConfigured and 0xFF) }
                    log("SWITCH_SEGMENT result=rollback-target-only requested=${targetConfigured and 0xFF}")
                }
            } else {
                if (requested.inv() and targetConfigured and 0x7F != 0 && !cancelled()) {
                    runCatching { adapter.connectProfiles(target,targetConfigured and 0xFF) }
                }
                val rollback=PioneerPhoneSwitchPolicy.rollbackMask(previousConfigured)
                if (cancelled()) {
                    log("SWITCH_SEGMENT rollback skipped reason=cancelled")
                } else {
                    log("SWITCH_SEGMENT result=rollback requested=$rollback")
                    rolledBack=try { adapter.connectProfiles(other,rollback) } catch (failure: Throwable) {
                        log("SWITCH_SEGMENT rollback threw ${failure.javaClass.simpleName}: ${failure.message}")
                        false
                    }
                    if (rolledBack && !cancelled()) {
                        awaitPhoneConnected(snapshot,adapter,other.address,ROLLBACK_CONNECT_TIMEOUT_MILLIS,log,cancelled)
                    }
                }
            }
        }
        log("SWITCH_SEGMENT result=failed rolledBack=$rolledBack durMs=${SystemClock.elapsedRealtime()-startedAt}")
        SwitchResult.Failed(rolledBack)
    }

    private fun awaitPhoneConnected(
        snapshot: PioneerBluetoothSnapshot,
        adapter: PioneerAdapter,
        address: String,
        timeoutMillis: Long,
        log: (String) -> Unit,
        cancelled: () -> Boolean,
    ): Boolean {
        val deadline=SystemClock.elapsedRealtime()+timeoutMillis
        while (true) {
            val remaining=deadline-SystemClock.elapsedRealtime()
            if (remaining<=0 || cancelled()) return false
            if (snapshot.connectedAddress(address)!=null) {
                val ready=runCatching {
                    PioneerBluetoothReadiness.await(adapter,address,cancelled,log,minOf(remaining,3_000L))
                }.isSuccess
                if (ready) return true
                if (SystemClock.elapsedRealtime()>=deadline) return false
            }
            Thread.sleep(100)
        }
    }

    internal fun localBluetoothAddress(): String {
        check(supported()) { "Camry adaptation is disabled" }
        val adapter = PioneerAdapter().apply { initialize() }
        return requireLocalAddress(adapter)
    }

    private fun requireLocalAddress(adapter: PioneerAdapter): String {
        val address = (adapter.query("getAddress") as? String).orEmpty()
        check(address.matches(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}")) &&
            address != "02:00:00:00:00:00" && address != "00:00:00:00:00:00") {
            "Invalid vehicle Bluetooth address"
        }
        return address
    }

    private val lock=Any()
    private val leases=RetryableLeaseOwner<Connection>()
    fun connect(context: Context, target: String?, cancelled: AtomicBoolean, log: (String) -> Unit): Connection = synchronized(lock) {
        check(supported()) { "Camry A-navigation adaptation is disabled" }
        // A failed close retains ownership. Retrying first retries that same lease,
        // rather than stealing it or permanently blocking every future connection.
        leases.prepare { it.close() }
        val adapter=PioneerAdapter().apply { initialize() }
        val phones=adapter.paired()
        val resolvedTarget=target?.takeIf { it.isNotBlank() }
            ?: PioneerBluetoothSnapshot(log).connectedAddress(null)
        log("Pioneer serial target configured=${target ?: "<auto>"} resolved=${resolvedTarget ?: "<none>"} paired=${phones.joinToString { it.address }}")
        val device=phones.singleOrNull {
            resolvedTarget!=null && PioneerBlueforceNative.sameAddress(it.address,resolvedTarget)
        }
        checkNotNull(device) { "Select an iPhone paired in the original vehicle Bluetooth settings" }
        val verified=PioneerBluetoothReadiness.await(adapter,device.address,cancelled::get,log)
        val verifiedProfiles=PioneerBinder(log).output(80,verified.handle)
        log("Pioneer serial target ready address=${verified.address} profiles=${verifiedProfiles ?: "<unknown>"}")
        val connection=PioneerSerialConnection(context,adapter,cancelled,log,verified)
        val lease=Connection(connection,requireLocalAddress(adapter),verified.address,log)
        leases.claim(lease)
        try { lease.attach(connection.connect());lease }
        catch(failure: Throwable) {
            try { leases.release(lease) { connection.close() } } catch(cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }
    class Connection internal constructor(private val serial: PioneerSerialConnection,
        val bluetoothAddress: String, val phoneAddress: String, private val log: (String) -> Unit) : Closeable {
        private val bootstrapClosed=AtomicBoolean(false)
        private lateinit var source: BlockingDuplexByteStream
        internal fun attach(stream: BlockingDuplexByteStream) { source=stream }
        val stream: BlockingDuplexByteStream = object : BlockingDuplexByteStream {
            override fun send(data: ByteArray) = source.send(data)
            override fun recv(maxBytes: Int,timeoutMillis: Long)=source.recv(maxBytes,timeoutMillis)
            override fun close() {
                if(bootstrapClosed.compareAndSet(false,true)) {
                    source.close()
                    // Never wait for vendor Binder callbacks under the controller's session lock.
                    Thread({ runCatching { serial.closeBootstrap() }.onFailure {
                        log("Pioneer bootstrap release pending: ${it.javaClass.simpleName}")
                    } },"pioneer-wireless-bootstrap-release").apply { isDaemon=true;start() }
                }
            }
        }
        override fun close() = synchronized(lock) {
            leases.release(this) { serial.close() }
        }
    }
}
