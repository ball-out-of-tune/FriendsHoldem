package com.friendholdem.server

import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CountDownLatch

private data class Options(
    val host: String = "127.0.0.1",
    val port: Int = 7777,
    val rawTcpEnabled: Boolean = true,
    val wsHost: String = "127.0.0.1",
    val wsPort: Int = 7778,
    val wsPath: String = "/ws",
    val admissionToken: String? = null,
    val dataDirectory: Path = Path.of("data"),
    val nodeId: String = UUID.randomUUID().toString(),
    val actionTimeoutMillis: Long = 20_000,
    val nextHandDelayMillis: Long = 8_000,
)

fun main(arguments: Array<String>) {
    val options = parseOptions(arguments)
    val server = HoldemServer(
        host = options.host,
        requestedPort = options.port,
        dataDirectory = options.dataDirectory,
        nodeId = options.nodeId,
        wsHost = options.wsHost,
        requestedWsPort = options.wsPort,
        wsPath = options.wsPath,
        rawTcpEnabled = options.rawTcpEnabled,
        admissionToken = options.admissionToken,
        actionTimeoutMillis = options.actionTimeoutMillis,
        nextHandDelayMillis = options.nextHandDelayMillis,
    )
    val stopped = CountDownLatch(1)
    Runtime.getRuntime().addShutdownHook(Thread {
        server.close()
        stopped.countDown()
    })
    val listeners = buildList {
        if (options.rawTcpEnabled) add("tcp://${options.host}:${server.port}")
        add("ws://${options.wsHost}:${server.webSocketPort}${options.wsPath}")
    }
    println("READY ${listeners.joinToString(" ")}")
    System.out.flush()
    stopped.await()
}

private fun parseOptions(arguments: Array<String>): Options {
    var options = Options()
    var index = 0
    while (index < arguments.size) {
        val name = arguments[index++]
        fun value(): String = arguments.getOrNull(index++) ?: error("Missing value for $name")
        fun port(): Int = value().toInt().also { require(it in 0..65535) }
        options = when (name) {
            "--host" -> options.copy(host = value())
            "--port" -> options.copy(port = port())
            "--disable-raw-tcp", "--no-raw-tcp" -> options.copy(rawTcpEnabled = false)
            "--ws-host" -> options.copy(wsHost = value())
            "--ws-port" -> options.copy(wsPort = port())
            "--ws-path" -> options.copy(wsPath = value().also { require(it.startsWith('/')) })
            "--admission-token" -> options.copy(admissionToken = value().also { require(it.isNotEmpty()) })
            "--data-dir" -> options.copy(dataDirectory = Path.of(value()))
            "--node-id", "node-id" -> options.copy(nodeId = value().also { require(it.matches(Regex("[A-Za-z0-9._-]{1,80}"))) })
            "--action-timeout-ms" -> options.copy(actionTimeoutMillis = value().toLong().also { require(it > 0) })
            "--next-hand-delay-ms" -> options.copy(nextHandDelayMillis = value().toLong().also { require(it >= 0) })
            "--help", "-h" -> {
                println(
                    "Usage: lanholdem-server [--host HOST] [--port PORT] [--disable-raw-tcp] " +
                        "[--ws-host HOST] [--ws-port PORT] [--ws-path PATH] [--admission-token TOKEN] " +
                        "[--data-dir PATH] [--node-id ID] [--action-timeout-ms MILLIS] [--next-hand-delay-ms MILLIS]",
                )
                return options
            }
            else -> error("Unknown argument: $name")
        }
    }
    return options
}
