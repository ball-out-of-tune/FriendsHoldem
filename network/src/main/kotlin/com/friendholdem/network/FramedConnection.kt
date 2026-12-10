package com.friendholdem.network

import com.friendholdem.protocol.FrameCodec
import com.friendholdem.protocol.WireMessage
import java.io.Closeable
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class FramedConnection(
    private val socket: Socket,
    private val codec: FrameCodec = FrameCodec(),
) : Closeable {
    private val writeMutex = Mutex()

    val remoteAddress: String get() = socket.remoteSocketAddress.toString()
    val isOpen: Boolean get() = !socket.isClosed

    suspend fun read(): WireMessage = withContext(Dispatchers.IO) {
        codec.read(socket.getInputStream())
    }

    suspend fun send(message: WireMessage) = writeMutex.withLock {
        withContext(Dispatchers.IO) { codec.write(socket.getOutputStream(), message) }
    }

    fun setReadTimeoutMillis(timeoutMillis: Int) {
        require(timeoutMillis >= 0)
        socket.soTimeout = timeoutMillis
    }

    override fun close() = socket.close()
}
