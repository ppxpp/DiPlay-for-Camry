package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.content.Context
import android.os.SystemClock
import android.system.Os
import java.io.File
import java.util.UUID

/** Fixed root actions of the Pioneer hostapd + DHCP hotspot. */
enum class HotspotProbeAction { PREPARE, START, FIREWALL, STATUS, STOP }

/** Fixed hostapd/DHCP actions; prewarm only runs the non-radio PREPARE action. */
class RootCommand(private val context: Context, private val token: String,
    private val cancelled: () -> Boolean, private val log: (String) -> Unit,
    private val onTiming: (String, Long, String) -> Unit = { _, _, _ -> }) {
    @Volatile private var publishedAssets: Pair<File, File>? = null
    fun run(action: HotspotProbeAction, cleanup: Boolean = false): String {
        check(cleanup || !cancelled()) { "Vehicle hotspot cancelled" }
        val started = SystemClock.elapsedRealtime()
        val (runner, dhcp) = assets()
        val payload = org.json.JSONObject().put("action", action.name).put("token", token)
            .put("runner", runner.canonicalPath).put("dhcp", dhcp.canonicalPath)
        val result = HotspotRootWorker.execute(context, payload) { cleanup || !cancelled() }.getString("text")
        check(cleanup || !cancelled()) { "Vehicle hotspot cancelled" }
        if (!cleanup) HotspotHelperMetrics.parse(result).forEach { metric ->
            runCatching { onTiming("hotspot_${action.name.lowercase()}_${metric.phase}", metric.millis, metric.result) }
        }
        check(result.endsWith("RESULT: OK\n")) {
            "Vehicle hotspot $action failed: ${result.lineSequence().lastOrNull { it.startsWith("ERROR ") } ?: "helper did not report success"}"
        }
        result.lineSequence().filter { it.startsWith("localOnly=") }.forEach(log)
        log("Vehicle hotspot action=$action completed elapsedMs=${SystemClock.elapsedRealtime() - started}")
        return result
    }

    private fun assets(): Pair<File, File> = publishedAssets ?: synchronized(this) {
        publishedAssets ?: (publish("pioneer-command-runner") to publish("pioneer-dhcp"))
            .also { publishedAssets = it }
    }

    private fun publish(name: String): File {
        val target = File(context.codeCacheDir, name)
        val temp = File(context.codeCacheDir, "$name-${UUID.randomUUID()}")
        try {
            context.assets.open(name).use { source -> temp.outputStream().use { source.copyTo(it) } }
            Os.chmod(temp.path, 448)
            check(temp.renameTo(target)) { "Cannot publish hotspot asset $name" }
        } finally {
            temp.delete()
        }
        return target
    }
}
