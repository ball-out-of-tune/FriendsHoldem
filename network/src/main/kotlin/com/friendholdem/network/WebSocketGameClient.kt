package com.friendholdem.network

import com.friendholdem.protocol.FrameCodec
import com.friendholdem.protocol.Protocol
import com.friendholdem.protocol.WireMessage
import java.io.EOFException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

class WebSocketGameClient private constructor(
    private val socket: WebSocket,
    private val incoming: Channel<WireMessage>,
    private val codec: FrameCodec,
) : GameConnection {
    override suspend fun send(message: WireMessage) {
        check(socket.send(codec.encode(message).toByteString())) { "WebSocket send failed" }
    }

    override suspend fun read(): WireMessage = incoming.receiveCatching().getOrNull()
        ?: throw EOFException("WebSocket closed")

    override fun close() {
        socket.close(1000, "client closed")
        incoming.close()
    }

    companion object {
        private val http = OkHttpClient.Builder().retryOnConnectionFailure(true).build()

        suspend fun connect(url: String, timeoutMillis: Long = 8_000): WebSocketGameClient {
            require(url.startsWith("wss://") || url.startsWith("ws://")) { "Expected ws:// or wss:// URL" }
            val codec = FrameCodec()
            val opened = CompletableDeferred<WebSocket>()
            val incoming = Channel<WireMessage>(capacity = 64)
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { opened.complete(webSocket) }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val payload = bytes.toByteArray()
                    if (payload.size !in 1..Protocol.MAX_FRAME_BYTES) {
                        webSocket.close(1009, "message too large")
                        incoming.close(IllegalArgumentException("Invalid WebSocket message size"))
                        return
                    }
                    runCatching { codec.decode(payload) }
                        .onSuccess { incoming.trySend(it) }
                        .onFailure {
                            webSocket.close(1003, "invalid message")
                            incoming.close(it)
                        }
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    webSocket.close(1003, "binary messages required")
                    incoming.close(IllegalArgumentException("Text WebSocket message rejected"))
                }
                override fun onFailure(webSocket: WebSocket, error: Throwable, response: Response?) {
                    opened.completeExceptionally(error)
                    incoming.close(error)
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { incoming.close() }
            }
            val socket = http.newWebSocket(Request.Builder().url(url).build(), listener)
            return try {
                withTimeout(timeoutMillis) { opened.await() }
                WebSocketGameClient(socket, incoming, codec)
            } catch (error: Throwable) {
                socket.cancel()
                throw error
            }
        }
    }
}
