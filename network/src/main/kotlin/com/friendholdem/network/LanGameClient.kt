package com.friendholdem.network

import com.friendholdem.protocol.WireMessage
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface GameConnection : Closeable {
    suspend fun send(message: WireMessage)
    suspend fun read(): WireMessage
}

class LanGameClient private constructor(private val connection: FramedConnection) : GameConnection {
    override suspend fun send(message: WireMessage) = connection.send(message)
    override suspend fun read(): WireMessage = connection.read()
    override fun close() = connection.close()

    companion object {
        suspend fun connect(host: String, port: Int, timeoutMillis: Int = 8_000): LanGameClient =
            withContext(Dispatchers.IO) {
                require(port in 1..65535) { "Invalid port" }
                val socket = Socket().apply {
                    connect(InetSocketAddress(host, port), timeoutMillis)
                    tcpNoDelay = true
                    keepAlive = true
                }
                LanGameClient(FramedConnection(socket))
            }
    }
}
