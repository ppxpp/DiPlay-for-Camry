package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * App side of the hotspot DHCP lease channel. The root-started `pioneer-dhcp` connects here
 * before serving; every ACK is reported as `A <ip> <mac> <host>`. When this process dies the
 * connection breaks and the DHCP server (and the supervisor that stops hostapd) exits by itself.
 */
internal class PioneerDhcpLink(private val path: File, private val onLease: (String, String, String) -> Unit) {
    private val ready = CountDownLatch(1)
    private var holder: LocalSocket? = null
    private var server: LocalServerSocket? = null
    private var peer: LocalSocket? = null
    private var thread: Thread? = null
    @Volatile private var closed = false
    @Volatile var connected: Boolean = false
        private set

    @Synchronized
    fun open() {
        check(!closed) { "DHCP link is closed" }
        check(server == null && holder == null) { "DHCP link is already open" }
        path.parentFile?.mkdirs()
        path.delete()
        val local = LocalSocket()
        try {
            local.bind(LocalSocketAddress(path.path, LocalSocketAddress.Namespace.FILESYSTEM))
            holder = local
            val srv = LocalServerSocket(local.fileDescriptor)
            server = srv
            thread = Thread({ run(srv) }, "pioneer-dhcp-link").apply { isDaemon = true; start() }
        } catch (failure: Throwable) {
            runCatching { server?.close() }
            runCatching { local.close() }
            thread = null
            holder = null
            server = null
            path.delete()
            throw failure
        }
    }

    private fun run(srv: LocalServerSocket) {
        try {
            val client = srv.accept()
            synchronized(this) {
                if (closed) { runCatching { client.close() }; return }
                peer = client
            }
            connected = true
            ready.countDown()
            client.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val parts = line.split(' ', limit = 4)
                    if (parts.size >= 3 && parts[0] == "A") {
                        runCatching { onLease(parts[1], parts[2], parts.getOrElse(3) { "" }) }
                    }
                }
            }
        } catch (_: Exception) {
            // Closed by us, or the DHCP process exited.
        } finally {
            connected = false
        }
    }

    fun awaitReady(timeoutMillis: Long): Boolean =
        ready.await(timeoutMillis, TimeUnit.MILLISECONDS) && connected

    @Synchronized
    fun close() {
        closed = true
        ready.countDown()
        // Shut down both directions before closing so the peer sees EOF immediately.
        runCatching { peer?.shutdownInput() }
        runCatching { peer?.shutdownOutput() }
        runCatching { peer?.close() }
        runCatching { server?.close() }
        runCatching { holder?.close() }
        peer = null
        server = null
        holder = null
        thread = null
        runCatching { path.delete() }
    }
}
