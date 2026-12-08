package com.lanholdem.core.history

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object HistoryJson {
    val format: Json = Json {
        classDiscriminator = "payloadType"
        encodeDefaults = true
        ignoreUnknownKeys = false
    }

    fun encode(event: HandEventEnvelope): String = format.encodeToString(event)
    fun decode(value: String): HandEventEnvelope = format.decodeFromString(value)
    fun encode(events: List<HandEventEnvelope>): String = format.encodeToString(events)
    fun decodeEvents(value: String): List<HandEventEnvelope> = format.decodeFromString(value)
}
