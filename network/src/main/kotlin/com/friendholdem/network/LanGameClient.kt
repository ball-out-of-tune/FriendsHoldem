package com.friendholdem.network

import com.friendholdem.protocol.WireMessage
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface GameConnection : Closeable {
    suspend fun send(message: WireMessage)
    suspend fun read(): WireMessage
    fun setReadTimeoutMillis(timeoutMillis: Int) = Unit
}

class LanGameClient private constructor(private val connection: FramedConnection) : GameConnection {
    override suspend fun send(message: WireMessage) = connection.send(message)
    override suspend fun read(): WireMessage = connection.read()
    override fun setReadTimeoutMillis(timeoutMillis: Int) = connection.setReadTimeoutMillis(timeoutMillis)
    override fun close() = connection.close()

    companion object {
        suspend fun connect(
            host: String,
            port: Int,
            timeoutMillis: Int = 8_000,
            sslContext: SSLContext? = null,
        ): LanGameClient = withContext(Dispatchers.IO) {
            require(port in 1..65535) { "Invalid port" }
            val socket = sslContext?.socketFactory?.createSocket() ?: Socket()
            try {
                socket.connect(InetSocketAddress(host, port), timeoutMillis)
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.soTimeout = 10_000
                if (socket is SSLSocket) {
                    socket.enabledProtocols = arrayOf("TLSv1.3")
                    socket.useClientMode = true
                    socket.startHandshake()
                }
                LanGameClient(FramedConnection(socket))
            } catch (error: Throwable) {
                runCatching { socket.close() }
                throw error
            }
        }
    }
}
