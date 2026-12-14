package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.content.Context
import android.os.SystemClock
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream

/** Owns the Pioneer serial connection used during Bluetooth bootstrap. */
internal class PioneerSerialConnection(
    private val context: Context,
    private val adapter: PioneerAdapter,
    private val cancelled: AtomicBoolean,
    private val log: (String) -> Unit,
    private val device: PairedDevice,
) : Closeable {
    private val adaptationAuthorized=com.shilapi.xcertplay.pioneer.CamryAdaptation.enabled()
    private val binder=PioneerBinder(log)
    private val repair=PioneerCallbackRepair(context,cancelled,log)
    private val serialJournal=context.getSharedPreferences("pioneer-wireless-serial-lease",Context.MODE_PRIVATE)
    private var owned=false
    private var bootstrapReleased=false
    private var released=false
    private var closed=false
    private var stream: BlockingDuplexByteStream?=null
    private fun idle()=(0..8).all { binder.query(134,it)==listOf(0,0) }
    private fun selected(device: PairedDevice)=PioneerBlueforceNative.sameAddress(PioneerBlueforceNative.address(),device.address)
    fun connect(): BlockingDuplexByteStream {
        PioneerBlueforceNative.configure(context,log)
        PioneerBlueforceNative.verifyRuntime()
        repair.prepareBaseline(device,binder)
        check(serialJournal.edit().putString("phone",device.address).putString("boot",PioneerCallbackRepair.boot()).commit()) { "Cannot persist serial ownership" }
        check(PioneerBlueforceNative.open()=="OK")
        try {
            check(idle()) { "存在占用串口；仅允许从全部端口空闲开始" }
            check(adapter.paired().any { it.handle == device.handle && it.address == device.address }) {
                "目标配对已变化"
            }
            val current = binder.output(81, device.handle) ?: error("无法读取目标配置")
            if (current and APPLE_SERIAL_PROFILE == 0) {
                check((binder.output(79, device.handle) ?: 0) and APPLE_SERIAL_PROFILE != 0) {
                    "目标不支持 0x80 配置位"
                }
                val requested = current or APPLE_SERIAL_PROFILE
                log("为所选 iPhone 启用 Apple 串口：原配置=$current 请求配置=$requested")
                owned = true
                check(adapter.connectProfiles(device, requested)) { "所选 iPhone 的 connectProfile 未受理" }
                Thread.sleep(2000)
                waitFor("所选 iPhone 串口配置完成", 30000) {
                    binder.output(81, device.handle) == requested && adapter.query("isConnecting") == false
                }
                // The OEM configuration call can open a port on a different UUID index.
                // Release it before requesting the iAP2 connection through index0.
                if (!idle()) {
                    check(selected(device)) { "配置阶段连接的设备与所选 iPhone 不符" }
                    check(binder.stopCandidate() == listOf(0)) { "配置阶段串口断开未受理" }
                    waitFor("配置阶段串口释放", 10000) { idle() }
                }
                owned = false
            }
            check(adapter.query("getSppEnableApple") == true) { "系统 Apple 串口开关关闭；未修改全局开关" }
            check(idle()) { "连接前串口已被占用" }
            check(!cancelled.get()) { "测试已停止" }
            log("连接前回调统计 ${PioneerBlueforceNative.stats()}；清空旧流，避免配置阶段残留字节")
            check(PioneerBlueforceNative.close() == 0) { "连接前注销失败" }
            check(PioneerBlueforceNative.open() == "OK") { "连接前重新注册失败" }
            owned = true // Even a timed-out/rejected IPC may have changed the server.
            check(binder.startCandidate() == listOf(0)) { "index0 连接未受理；-109 表示选择阶段没有目标" }
            val cacheReady = runCatching {
                waitFor("index0 连接", 20000) { binder.query(134, 0) == listOf(0, 1) }
            }
            if (cancelled.get()) error("测试已停止")
            val audited = repair.audit()
            val port = audited.ports.single { it.index == 0 }
            check(audited.registered && port.connected && port.lowerStatus == 0 &&
                PioneerBlueforceNative.sameAddress(port.address,device.address)) {
                "index0 底层连接未确认：cache=${port.cached} native=${port.connected}/${port.lowerStatus} target=${port.address}；${cacheReady.exceptionOrNull()?.message}"
            }
            check(port.uuid.replace("-", "").equals("00000000DECAFADEDECADEAFDECACAFE",true)) {
                "底层串口 UUID 不符：${port.uuid}；禁止发送"
            }
            if (cacheReady.isFailure) log("上层状态未更新；已核对底层目标、UUID、连接标志。继续一次真实 iAP2 验证，不把该状态当作成功")
            check(selected(device)) { "串口地址与所选 iPhone 不符，禁止发送" }
            log("index0 已连接，地址=${PioneerBlueforceNative.address()}；开始 DiPlay iAP2 链路验证")

            return PioneerBlueforceNative.stream(device.address,cancelled,log).also { stream=it }
        } catch (failure: Throwable) {
            runCatching { close() }.onFailure { failure.addSuppressed(it) }
            throw failure
        }
    }
    @Synchronized fun closeBootstrap() {
        if(bootstrapReleased) { return }
        stream?.close()
        val cleanupRepair=PioneerCallbackRepair(context,AtomicBoolean(false),log,cleanupAuthorized=adaptationAuthorized)
        released=!owned
        try {
            if(owned) {
                var port=cleanupRepair.audit().ports.single { it.index==0 }
                if(port.connected || port.lowerStatus!=0) {
                    check(PioneerSerialOwnership.matchesPort(device.address,port.address,port.uuid,port.index)) {
                        "Pioneer port identity changed; not disconnecting"
                    }
                    check(binder.stopCandidate()==listOf(0)) { "Pioneer disconnect rejected" }
                    waitFor("Pioneer native disconnect",8000,true) {
                        port=cleanupRepair.audit().ports.single { it.index==0 }
                        !port.connected && port.lowerStatus==0
                    }
                }
                if(!idle()) cleanupRepair.clearIdle()
                waitFor("Pioneer disconnect",8000,true) { idle() }
            }
            released=idle() && adapter.query("isConnecting")==false
            check(released) { "Pioneer serial release unconfirmed" }
            check(serialJournal.edit().remove("phone").commit()) { "Cannot retire serial ownership" }
            bootstrapReleased=true
        } finally { PioneerBlueforceNative.close() }
    }
    @Synchronized override fun close() {
        if(closed)return
        try {
            closeBootstrap()
            closed=true
        } finally { PioneerBlueforceNative.close() }
    }
    private fun waitFor(description: String, timeout: Long, cleanup: Boolean=false, ready: () -> Boolean) {
        val end=SystemClock.elapsedRealtime()+timeout
        while(true) {
            check(cleanup || !cancelled.get()) { "Pioneer connection cancelled" }
            if(ready())return
            check(SystemClock.elapsedRealtime()<end) { "$description timed out" }
            Thread.sleep(250)
        }
    }

    private companion object {
        const val APPLE_SERIAL_PROFILE = 0x80
    }
}
