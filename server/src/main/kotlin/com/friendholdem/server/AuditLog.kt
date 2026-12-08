package com.friendholdem.server

import com.lanholdem.core.history.HandEventEnvelope
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant

/** Append-only server-authority events. Personalized wire snapshots are deliberately never persisted. */
internal class AuditLog(dataDirectory: Path, private val roomId: String) {
    private val path: Path

    init {
        Files.createDirectories(dataDirectory)
        path = dataDirectory.resolve("audit-$roomId.ndjson")
        if (!Files.exists(path)) Files.createFile(path)
        runCatching {
            Files.setPosixFilePermissions(path, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
        }
    }

    @Synchronized
    fun append(event: String, fields: Map<String, Any?> = emptyMap()) {
        val values = linkedMapOf<String, Any?>("timestamp" to Instant.now().toString(), "roomId" to roomId, "event" to event)
        values.putAll(fields)
        val line = values.entries.joinToString(prefix = "{", postfix = "}\n") { (key, value) ->
            "\"${escape(key)}\":${jsonValue(value)}"
        }
        Files.writeString(path, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
    }

    fun appendHandEvent(event: HandEventEnvelope) {
        append(
            "hand_event",
            mapOf(
                "roomId" to event.roomId,
                "epoch" to event.epoch,
                "handId" to event.handId,
                "sequence" to event.sequence,
                "eventId" to event.eventId,
                "actor" to event.actor,
                "type" to event.type.name,
                "previousHash" to event.previousHash,
                "eventHash" to event.eventHash,
            ),
        )
    }

    private fun jsonValue(value: Any?): String = when (value) {
        null -> "null"
        is Number, is Boolean -> value.toString()
        is Iterable<*> -> value.joinToString(prefix = "[", postfix = "]") { jsonValue(it) }
        else -> "\"${escape(value.toString())}\""
    }

    private fun escape(value: String): String = buildString {
        value.forEach { character ->
            when (character) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (character.code < 0x20) append("\\u%04x".format(character.code)) else append(character)
            }
        }
    }
}
