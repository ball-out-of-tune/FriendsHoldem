package com.friendholdem.transport.jvm

import com.friendholdem.protocol.FrameCodec
import com.friendholdem.protocol.WireMessage
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/** Transport-neutral, blocking message connection used by the server room logic. */
interface MessageConnection : AutoCloseable {
    val remoteAddress: String
    val isClosed: Boolean

    fun receive(): WireMessage
    fun send(message: WireMessage)
    override fun close()
}

/** A raw TCP connection using the protocol's four-byte length prefix. */
class FramedConnection(
    private val socket: Socket,
    private val codec: FrameCodec = FrameCodec(),
) : MessageConnection {
    private val closed = AtomicBoolean(false)
    private val writeLock = Any()

    override val remoteAddress: String get() = socket.remoteSocketAddress.toString()
    override val isClosed: Boolean get() = closed.get() || socket.isClosed

    override fun receive(): WireMessage = codec.read(socket.getInputStream())

    override fun send(message: WireMessage) {
        check(!isClosed) { "Connection is closed" }
        synchronized(writeLock) {
            check(!isClosed) { "Connection is closed" }
            codec.write(socket.getOutputStream(), message)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { socket.shutdownInput() }
            runCatching { socket.shutdownOutput() }
            runCatching { socket.close() }
        }
    }
}
