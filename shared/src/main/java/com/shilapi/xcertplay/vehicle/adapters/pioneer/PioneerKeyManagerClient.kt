package com.shilapi.xcertplay.vehicle.adapters.pioneer

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.view.KeyEvent
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/** Wire protocol recovered from the working APK, not Android's MediaSession protocol. */
internal class PioneerKeyManagerClient(
    private val findService: () -> IBinder? = {
        Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "key_manager") as? IBinder
    },
) {
    fun register(onKey: (KeyEvent) -> Boolean, onLost: () -> Unit): Closeable {
        val service = checkNotNull(findService()) { "原车 key_manager 按键服务不可用" }
        val callback = KeyCallback(onKey)
        val closed = AtomicBoolean()
        val death = IBinder.DeathRecipient { callback.active = false; onLost() }
        val registration = Closeable {
            if (closed.compareAndSet(false, true)) {
                callback.active = false
                runCatching { service.unlinkToDeath(death, 0) }
                transact(service, 2, callback, null)
            }
        }
        try {
            service.linkToDeath(death, 0)
            transact(service, 1, callback, 5)
            callback.active = true
            check(service.isBinderAlive) { "原车按键服务在注册期间断开" }
            return registration
        } catch (error: Exception) {
            runCatching { registration.close() }.onFailure { error.addSuppressed(it) }
            throw error
        }
    }

    private class KeyCallback(private val onKey: (KeyEvent) -> Boolean) : Binder() {
        @Volatile var active = false
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) { reply?.writeString(LISTENER); return true }
            if (code !in 1..3) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(LISTENER)
            if (reply == null) return false
            val result = when (code) {
                1 -> runCatching {
                    val event = if (data.readInt() != 0) KeyEvent.CREATOR.createFromParcel(data) else null
                    if (active && event != null && onKey(event)) 1 else 0
                }.getOrDefault(0)
                2 -> 1
                else -> Process.myPid()
            }
            reply.writeNoException()
            reply.writeInt(result)
            return true
        }
    }

    private fun transact(service: IBinder, code: Int, callback: IBinder, mode: Int?) {
        val request = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            request.writeInterfaceToken(SERVICE)
            request.writeStrongBinder(callback)
            if (mode != null) request.writeInt(mode)
            // The field-tested reference client ignores the reply body; the system service may write none.
            check(service.transact(code, request, reply, 0)) { "原车按键事务未处理: $code" }
        } finally { reply.recycle(); request.recycle() }
    }

    companion object {
        private const val SERVICE = "jp.pioneer.ceam.KeyManager.IKeyManager"
        private const val LISTENER = "jp.pioneer.ceam.KeyManager.IKeyManagerListener"
    }
}
