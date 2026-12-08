package com.friendholdem.protocol

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class FrameCodec(
    private val json: Json = Json {
        classDiscriminator = "type"
        ignoreUnknownKeys = true
        encodeDefaults = true
    },
) {
    fun encode(message: WireMessage): ByteArray =
        json.encodeToString<WireMessage>(message).toByteArray(Charsets.UTF_8).also {
            require(it.size in 1..Protocol.MAX_FRAME_BYTES) { "Invalid frame size: ${it.size}" }
        }

    fun decode(payload: ByteArray): WireMessage {
        require(payload.size in 1..Protocol.MAX_FRAME_BYTES) { "Invalid frame size: ${payload.size}" }
        return json.decodeFromString<WireMessage>(payload.toString(Charsets.UTF_8))
    }

    fun write(output: OutputStream, message: WireMessage) {
        val payload = encode(message)
        DataOutputStream(output).apply {
            writeInt(payload.size)
            write(payload)
            flush()
        }
    }

    @Throws(EOFException::class)
    fun read(input: InputStream): WireMessage {
        val data = DataInputStream(input)
        val size = data.readInt()
        require(size in 1..Protocol.MAX_FRAME_BYTES) { "Invalid frame size: $size" }
        val payload = ByteArray(size)
        data.readFully(payload)
        return decode(payload)
    }
}
