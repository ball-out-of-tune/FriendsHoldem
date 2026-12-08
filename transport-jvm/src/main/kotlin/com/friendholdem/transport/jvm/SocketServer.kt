package com.friendholdem.transport.jvm

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Concurrent TCP acceptor bound to the configured host and port (port 0 is useful in tests). */
class SocketServer(
    val host: String,
    port: Int,
    private val sessionHandler: (MessageConnection) -> Unit,
) : AutoCloseable {
    private val running = AtomicBoolean(true)
    private val serverSocket = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName(host), port))
    }
    private val sessions = ConcurrentHashMap.newKeySet<FramedConnection>()
    private val workers: ExecutorService = Executors.newCachedThreadPool { task ->
        Thread(task, "lanholdem-session").apply { isDaemon = true }
    }
    private val acceptThread = Thread(::acceptLoop, "lanholdem-accept").apply {
        isDaemon = true
        start()
    }

    val port: Int get() = serverSocket.localPort
    val isRunning: Boolean get() = running.get()

    private fun acceptLoop() {
        while (running.get()) {
            try {
                val socket = serverSocket.accept().apply {
                    tcpNoDelay = true
                    keepAlive = true
                }
                val connection = FramedConnection(socket)
                sessions += connection
                workers.execute {
                    try {
                        sessionHandler(connection)
                    } finally {
                        sessions -= connection
                        connection.close()
                    }
                }
            } catch (error: SocketException) {
                if (running.get()) throw error
            }
        }
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket.close() }
        sessions.forEach { it.close() }
        workers.shutdown()
        if (Thread.currentThread() !== acceptThread) acceptThread.join(2_000)
        if (!workers.awaitTermination(2, TimeUnit.SECONDS)) workers.shutdownNow()
    }
}
