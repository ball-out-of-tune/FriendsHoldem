package com.friendholdem.transport.jvm

import com.friendholdem.protocol.FrameCodec
import com.friendholdem.protocol.Protocol
import com.friendholdem.protocol.WireMessage
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.send
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** Ktor CIO WebSocket listener. One binary WebSocket message is one FrameCodec payload. */
class WebSocketServer(
    val host: String = "127.0.0.1",
    requestedPort: Int,
    val path: String = "/ws",
    private val sessionHandler: (MessageConnection) -> Unit,
) : AutoCloseable {
    private val running = AtomicBoolean(true)
    private val sessions = ConcurrentHashMap.newKeySet<WebSocketMessageConnection>()
    private val engine = embeddedServer(CIO, host = host, port = requestedPort) {
        install(WebSockets) {
            maxFrameSize = Protocol.MAX_FRAME_BYTES.toLong()
        }
        routing {
            webSocket(path) {
                val connection = WebSocketMessageConnection(this)
                sessions += connection
                try {
                    withContext(Dispatchers.IO) { sessionHandler(connection) }
                } finally {
                    sessions -= connection
                    connection.close()
                }
            }
        }
    }.start(wait = false)

    val port: Int = runBlocking { engine.engine.resolvedConnectors().single().port }
    val isRunning: Boolean get() = running.get()

    init {
        require(path.startsWith('/')) { "WebSocket path must start with /" }
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        sessions.forEach { it.close() }
        engine.stop(500, 2_000)
    }
}

private class WebSocketMessageConnection(
    private val session: WebSocketSession,
    private val codec: FrameCodec = FrameCodec(),
) : MessageConnection {
    private val closed = AtomicBoolean(false)
    private val writeLock = Any()

    override val remoteAddress: String = "websocket"
    override val isClosed: Boolean get() = closed.get()

    override fun receive(): WireMessage {
        check(!isClosed) { "Connection is closed" }
        val payload = ArrayList<Byte>()
        while (true) {
            val frame = runBlocking { session.incoming.receiveCatching().getOrNull() } ?: throw EOFException()
            when (frame) {
                is Frame.Binary -> {
                    if (payload.size + frame.data.size > Protocol.MAX_FRAME_BYTES) {
                        reject(CloseReason.Codes.TOO_BIG, "Binary message exceeds 64 KiB")
                    }
                    frame.data.forEach(payload::add)
                    if (frame.fin) return codec.decode(payload.toByteArray())
                }
                is Frame.Text -> reject(CloseReason.Codes.CANNOT_ACCEPT, "Text messages are not supported")
                is Frame.Close -> {
                    closed.set(true)
                    throw EOFException()
                }
                is Frame.Ping, is Frame.Pong -> Unit
            }
        }
    }

    override fun send(message: WireMessage) {
        check(!isClosed) { "Connection is closed" }
        val payload = codec.encode(message)
        synchronized(writeLock) {
            check(!isClosed) { "Connection is closed" }
            runBlocking { session.send(Frame.Binary(fin = true, data = payload)) }
        }
    }

    private fun reject(code: CloseReason.Codes, message: String): Nothing {
        closeWith(CloseReason(code, message))
        throw IOException(message)
    }

    override fun close() = closeWith(CloseReason(CloseReason.Codes.NORMAL, "Connection closed"))

    private fun closeWith(reason: CloseReason) {
        if (closed.compareAndSet(false, true)) runCatching { runBlocking { session.close(reason) } }
    }
}
