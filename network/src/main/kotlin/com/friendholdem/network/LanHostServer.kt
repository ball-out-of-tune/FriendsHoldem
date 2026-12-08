package com.friendholdem.network

import com.friendholdem.protocol.WireMessage
import java.io.Closeable
import java.net.ServerSocket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

class LanHostServer(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : Closeable {
    data class Incoming(val connectionId: String, val message: WireMessage)

    private val serverSocket = ServerSocket(0)
    private val connections = ConcurrentHashMap<String, FramedConnection>()
    private val _incoming = MutableSharedFlow<Incoming>(extraBufferCapacity = 64)
    val incoming: SharedFlow<Incoming> = _incoming
    val port: Int get() = serverSocket.localPort
    private var acceptJob: Job? = null

    fun start() {
        check(acceptJob == null) { "Server already started" }
        acceptJob = scope.launch {
            while (!serverSocket.isClosed) {
                try {
                    val connection = FramedConnection(serverSocket.accept().apply {
                        tcpNoDelay = true
                        keepAlive = true
                    })
                    val id = UUID.randomUUID().toString()
                    connections[id] = connection
                    launch { readLoop(id, connection) }
                } catch (error: SocketException) {
                    if (!serverSocket.isClosed) throw error
                }
            }
        }
    }

    private suspend fun readLoop(id: String, connection: FramedConnection) {
        try {
            while (connection.isOpen) _incoming.emit(Incoming(id, connection.read()))
        } finally {
            connections.remove(id)?.close()
        }
    }

    suspend fun send(connectionId: String, message: WireMessage): Boolean {
        val connection = connections[connectionId] ?: return false
        return runCatching { connection.send(message); true }.getOrDefault(false)
    }

    suspend fun broadcast(message: WireMessage) {
        connections.keys.toList().forEach { send(it, message) }
    }

    override fun close() {
        serverSocket.close()
        connections.values.forEach(FramedConnection::close)
        connections.clear()
        scope.cancel()
    }
}
