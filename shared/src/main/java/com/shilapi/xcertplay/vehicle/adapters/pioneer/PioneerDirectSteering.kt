package com.shilapi.xcertplay.vehicle.adapters.pioneer

import android.view.KeyEvent
import com.shilapi.xcertplay.pioneer.PioneerDebugRuntime
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Registration has its own worker: a slow vendor Binder cannot hold HUD or audio workers. */
internal class PioneerDirectSteering(
    private val onKey: (Any, KeyEvent) -> Boolean,
    private val report: (String) -> Unit,
    private val actionCount: () -> Long = { 0L },
    private val client: PioneerKeyManagerClient = PioneerKeyManagerClient(),
) : Closeable {
    @Volatile private var owner: Any? = null
    @Volatile private var closed = false
    @Volatile private var readyState = false
    private val revision = AtomicLong()
    private var registration: Closeable? = null // Access only on registrationWorker.

    init { status("idle") }

    /** True only after this session's key_manager registration succeeds and before it is lost or closed. */
    val ready: Boolean get() = readyState

    fun sessionChanged(token: Any?) {
        if (closed) return
        readyState = false
        owner = token
        val version = revision.incrementAndGet()
        status(if (token == null) "stopped" else "registering")
        registrationWorker.execute {
            // A stale task must not unregister a newer owner's listener.
            if (!current(version, token)) return@execute
            releaseRegistration()
            if (token == null) return@execute
            try {
                val created = client.register(onKey = { event ->
                    current(version, token) && onKey(token, event)
                }, onLost = {
                    if (current(version, token) && revision.compareAndSet(version, version + 1)) {
                        readyState = false
                        status("failed", "原车按键服务已断开，请重新连接 CarPlay")
                    }
                })
                if (!current(version, token)) { created.close(); return@execute }
                registration = created
                readyState = true
                status("registered")
            } catch (error: Exception) {
                if (current(version, token)) {
                    readyState = false
                    status("failed", "${error.javaClass.simpleName}: ${error.message}")
                }
            }
        }
    }

    private fun current(version: Long, token: Any?): Boolean =
        !closed && revision.get() == version && owner === token

    private fun status(state: String, error: String? = null) {
        PioneerDebugRuntime.steeringWheelState = JSONObject()
            .put("policy", "DIRECT_KEY_MANAGER").put("state", state)
            .put("commands", actionCount()).put("error", error ?: JSONObject.NULL).toString()
        report("Vehicle: direct wheel state=$state${error?.let { " error=$it" }.orEmpty()}")
    }

    private fun releaseRegistration() {
        val old = registration
        registration = null
        runCatching { old?.close() }.onFailure {
            report("Vehicle: direct wheel unregister failed ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        owner = null
        readyState = false
        revision.incrementAndGet()
        status("closed")
        registrationWorker.execute { releaseRegistration() }
    }

    companion object {
        private val registrationWorker = Executors.newSingleThreadExecutor { task ->
            Thread(task, "diplay-pioneer-wheel-registration").apply { isDaemon = true }
        }
    }
}
