package com.shilapi.xcertplay.network

import android.os.ParcelFileDescriptor
import java.net.Socket

internal object TcpLiveness {
    fun configure(socket: Socket, diagnostic: (String) -> Unit): ParcelFileDescriptor? {
        socket.keepAlive = true
        diagnostic("TCP peer health uses system defaults; no short probe or video-idle timeout")
        return null
    }
}
