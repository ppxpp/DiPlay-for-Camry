package com.shilapi.xcertplay.vehicle.adapters.pioneer

import com.shilapi.xcertplay.pioneer.PioneerDebugRuntime
import com.shilapi.xcertplay.vehicle.api.MediaCommand
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Registration has its own worker: a slow vendor Binder cannot hold HUD or audio workers. */
internal class PioneerDirectSteering(
    private val send: (Any, MediaCommand) -> Boolean,
    private val report: (String) -> Unit,
    private val client: PioneerKeyManagerClient = PioneerKeyManagerClient(),
) : Closeable {
    @Volatile private var owner: Any? = null
    @Volatile private var closed = false
    @Volatile private var readyState = false
    private val revision = AtomicLong()
    private var registration: Closeable? = null // Access only on registrationWorker.
    private val commandCount = AtomicLong()
    private val router = PioneerSteeringKeyRouter { command ->
        val token = owner
        val accepted = !closed && token != null && send(token, command)
        if (accepted) commandCount.incrementAndGet()
        report("Vehicle: direct wheel command=$command accepted=$accepted")
        accepted
    }

    init { status("idle") }

    /** True only after this session's key_manager registration succeeds and before it is lost or closed. */
    val ready: Boolean get() = readyState

    fun sessionChanged(token: Any?) {
        if (closed) return
        readyState = false
        owner = token
        val version = revision.incrementAndGet()
        router.setEnabled(false)
        status(if (token == null) "stopped" else "registering")
        registrationWorker.execute {
            // A stale task must not unregister a newer owner's listener.
            if (!current(version, token)) return@execute
            releaseRegistration()
            if (token == null) return@execute
            try {
                val created = client.register(onKey = { event ->
                    router.onKey(event) { current(version, token) }
                }, onLost = {
                    if (current(version, token) && revision.compareAndSet(version, version + 1)) {
                        readyState = false
                        router.setEnabled(false)
                        status("failed", "原车按键服务已断开，请重新连接 CarPlay")
                    }
                })
                if (!current(version, token)) { created.close(); return@execute }
                registration = created
                router.setEnabled(true)
                readyState = true
                status("registered")
            } catch (error: Exception) {
                if (current(version, token)) {
                    readyState = false
                    router.setEnabled(false)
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
            .put("commands", commandCount.get()).put("error", error ?: JSONObject.NULL).toString()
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
        router.setEnabled(false)
        status("closed")
        registrationWorker.execute { releaseRegistration() }
    }

    companion object {
        private val registrationWorker = Executors.newSingleThreadExecutor { task ->
            Thread(task, "diplay-pioneer-wheel-registration").apply { isDaemon = true }
        }
    }
}
