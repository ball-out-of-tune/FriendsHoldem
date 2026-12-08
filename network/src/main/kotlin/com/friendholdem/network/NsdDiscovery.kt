package com.friendholdem.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.friendholdem.protocol.Protocol
import java.io.Closeable
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

private const val TXT_INVITE = "invite"
private const val TXT_ROOM_ID = "rid"
private const val TXT_PROTOCOL_VERSION = "v"
private const val TXT_RUN_STATE = "state"
private const val MAX_SERVICE_NAME_BYTES = 63
private const val MAX_TXT_VALUE_BYTES = 255

internal fun safeServiceName(value: String): String {
    val clean = value.filterNot(Char::isISOControl).trim().ifBlank { "Friends Holdem" }
    val result = StringBuilder()
    for (character in clean) {
        val candidate = result.toString() + character
        if (candidate.toByteArray(StandardCharsets.UTF_8).size > MAX_SERVICE_NAME_BYTES) break
        result.append(character)
    }
    return result.toString().ifBlank { "Friends Holdem" }
}

class NsdAdvertiser(context: Context) : Closeable {
    private val manager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var listener: NsdManager.RegistrationListener? = null
    private var desired: Registration? = null
    private var registered = false
    private var stopRequested = false
    private var unregistering = false

    fun register(
        displayName: String,
        port: Int,
        inviteCode: String = "",
        roomId: String = "",
        protocolVersion: Int = Protocol.MAJOR,
        runState: String = "",
        onRegistered: (String) -> Unit = {},
    ) {
        val registration = Registration(
            displayName = displayName,
            port = port,
            inviteCode = inviteCode,
            roomId = roomId,
            protocolVersion = protocolVersion,
            runState = runState,
            onRegistered = onRegistered,
        )
        validate(registration)
        synchronized(this) {
            desired = registration
            if (listener == null) {
                startDesiredRegistration()
            } else {
                stopRequested = true
                if (registered && !unregistering) unregisterCurrent()
            }
        }
    }

    override fun close() {
        synchronized(this) {
            desired = null
            stopRequested = true
            if (registered && !unregistering) unregisterCurrent()
        }
    }

    private fun validate(registration: Registration) {
        require(registration.port in 1..65535) { "Invalid port" }
        require(registration.protocolVersion >= 0) { "Invalid protocol version" }
        listOf(registration.inviteCode, registration.roomId, registration.runState).forEach {
            require(it.toByteArray(StandardCharsets.UTF_8).size <= MAX_TXT_VALUE_BYTES) {
                "TXT attribute is too long"
            }
        }
    }

    // All state transitions are made while synchronized on this advertiser. A replacement is
    // not registered until Android has acknowledged unregistration of the previous service.
    private fun startDesiredRegistration() {
        val registration = desired ?: return
        desired = null
        registered = false
        stopRequested = false
        lateinit var callback: NsdManager.RegistrationListener
        callback = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                synchronized(this@NsdAdvertiser) {
                    if (listener !== callback) return
                    registered = true
                    registration.onRegistered(info.serviceName)
                    if (stopRequested && !unregistering) unregisterCurrent()
                }
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                synchronized(this@NsdAdvertiser) {
                    if (listener !== callback) return
                    listener = null
                    registered = false
                    stopRequested = false
                    unregistering = false
                    startDesiredRegistrationSafely()
                }
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {
                synchronized(this@NsdAdvertiser) { finishUnregistration(callback) }
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                synchronized(this@NsdAdvertiser) { finishUnregistration(callback) }
            }
        }
        listener = callback
        unregistering = false
        try {
            manager.registerService(registration.toServiceInfo(), NsdManager.PROTOCOL_DNS_SD, callback)
        } catch (failure: RuntimeException) {
            listener = null
            registered = false
            stopRequested = false
            throw failure
        }
    }

    private fun startDesiredRegistrationSafely() {
        runCatching { startDesiredRegistration() }
            .onFailure {
                listener = null
                registered = false
                stopRequested = false
                unregistering = false
            }
    }

    private fun unregisterCurrent() {
        val callback = listener ?: return
        unregistering = true
        try {
            manager.unregisterService(callback)
        } catch (_: RuntimeException) {
            finishUnregistration(callback)
        }
    }

    private fun finishUnregistration(callback: NsdManager.RegistrationListener) {
        if (listener !== callback) return
        listener = null
        registered = false
        stopRequested = false
        unregistering = false
        startDesiredRegistrationSafely()
    }

    private data class Registration(
        val displayName: String,
        val port: Int,
        val inviteCode: String,
        val roomId: String,
        val protocolVersion: Int,
        val runState: String,
        val onRegistered: (String) -> Unit,
    ) {
        fun toServiceInfo() = NsdServiceInfo().apply {
            serviceName = safeServiceName(displayName)
            serviceType = Protocol.SERVICE_TYPE
            setPort(port)
            setAttribute(TXT_INVITE, inviteCode)
            setAttribute(TXT_ROOM_ID, roomId)
            setAttribute(TXT_PROTOCOL_VERSION, protocolVersion.toString())
            setAttribute(TXT_RUN_STATE, runState)
        }
    }
}

data class DiscoveredRoom(
    val serviceName: String,
    val displayName: String,
    val host: String,
    val port: Int,
    val inviteCode: String?,
    val roomId: String?,
    val protocolVersion: Int?,
    val runState: String?,
) {
    /** Compatibility alias for callers that used the original discovery model. */
    val name: String get() = displayName
}

internal data class NsdTxtMetadata(
    val inviteCode: String?,
    val roomId: String?,
    val protocolVersion: Int?,
    val runState: String?,
)

/** Parses attributes independently, so one malformed or legacy value cannot discard a room. */
internal fun parseNsdTxt(attributes: Map<String, ByteArray>): NsdTxtMetadata {
    fun text(key: String): String? {
        val bytes = attributes[key] ?: return null
        if (bytes.isEmpty() || bytes.size > MAX_TXT_VALUE_BYTES) return null
        val value = runCatching {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        }.getOrNull() ?: return null
        return value.takeIf { it.isNotBlank() && '\u0000' !in it }
    }

    val version = text(TXT_PROTOCOL_VERSION)?.toIntOrNull()?.takeIf { it >= 0 }
    return NsdTxtMetadata(
        inviteCode = text(TXT_INVITE),
        roomId = text(TXT_ROOM_ID),
        protocolVersion = version,
        runState = text(TXT_RUN_STATE),
    )
}

internal fun discoveredRoom(
    serviceName: String,
    host: InetAddress?,
    port: Int,
    attributes: Map<String, ByteArray>,
): DiscoveredRoom? {
    val address = host?.hostAddress ?: return null
    if (serviceName.isBlank() || port !in 1..65535) return null
    val txt = parseNsdTxt(attributes)
    return DiscoveredRoom(
        serviceName = serviceName,
        displayName = serviceName,
        host = address,
        port = port,
        inviteCode = txt.inviteCode,
        roomId = txt.roomId,
        protocolVersion = txt.protocolVersion,
        runState = txt.runState,
    )
}

class NsdRoomDiscovery(context: Context) {
    private val manager = context.getSystemService(Context.NSD_SERVICE) as NsdManager

    fun rooms(): Flow<List<DiscoveredRoom>> = callbackFlow {
        val rooms = linkedMapOf<String, DiscoveredRoom>()
        val presentServices = mutableSetOf<String>()
        val lock = Any()

        fun emitRooms() {
            trySend(synchronized(lock) { rooms.values.toList() })
        }

        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = emitRooms()
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, errorCode: Int) { close() }
            override fun onStopDiscoveryFailed(type: String, errorCode: Int) = Unit

            override fun onServiceLost(info: NsdServiceInfo) {
                synchronized(lock) {
                    presentServices.remove(info.serviceName)
                    rooms.remove(info.serviceName)
                }
                emitRooms()
            }

            override fun onServiceFound(info: NsdServiceInfo) {
                if (info.serviceType != Protocol.SERVICE_TYPE) return
                val serviceName = info.serviceName
                synchronized(lock) { presentServices += serviceName }
                @Suppress("DEPRECATION")
                manager.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val room = discoveredRoom(
                            serviceName = serviceInfo.serviceName,
                            host = serviceInfo.host,
                            port = serviceInfo.port,
                            attributes = serviceInfo.attributes,
                        ) ?: return
                        val shouldEmit = synchronized(lock) {
                            // Ignore a late resolve callback after onServiceLost.
                            if (serviceName !in presentServices) false
                            else {
                                rooms.remove(serviceName)
                                rooms[serviceName] = room
                                true
                            }
                        }
                        if (shouldEmit) emitRooms()
                    }
                })
            }
        }
        manager.discoverServices(Protocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
        awaitClose { runCatching { manager.stopServiceDiscovery(discovery) } }
    }
}
