package com.friendholdem.auth

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import java.util.Locale
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

/** Shared password policy and Argon2id verifier used by JVM and Android authorities. */
object AccountCredentials {
    private const val MEMORY_KIB = 32 * 1024
    private const val ITERATIONS = 3
    private const val PARALLELISM = 1
    private const val SALT_BYTES = 16
    private const val HASH_BYTES = 32
    private val random = SecureRandom()
    private val base64 = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun normalizeUsername(value: String): String {
        val normalized = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
        require(normalized.length in 3..24) { "USERNAME_LENGTH" }
        require(normalized.all { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }) {
            "USERNAME_CHARACTERS"
        }
        return normalized
    }

    fun validatePassword(password: CharArray) {
        require(password.isNotEmpty() && password.size <= 128) { "PASSWORD_LENGTH" }
    }

    fun isValidPassword(password: String): Boolean = password.isNotEmpty() && password.length <= 128

    fun hash(password: CharArray): String {
        validatePassword(password)
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val result = derive(password, salt, MEMORY_KIB, ITERATIONS, PARALLELISM, HASH_BYTES)
        return "$PREFIX\$m=$MEMORY_KIB,t=$ITERATIONS,p=$PARALLELISM\$${base64.encodeToString(salt)}\$${base64.encodeToString(result)}"
    }

    fun verify(password: CharArray, encoded: String): Boolean = runCatching {
        val parts = encoded.split('$')
        require(parts.size == 6 && parts[1] == "fhargon2id" && parts[2] == "v=19")
        val params = parts[3].split(',').associate {
            val (key, value) = it.split('=', limit = 2)
            key to value.toInt()
        }
        val memory = params.getValue("m")
        val iterations = params.getValue("t")
        val parallelism = params.getValue("p")
        require(memory in 8 * 1024..128 * 1024 && iterations in 1..10 && parallelism in 1..4)
        val salt = decoder.decode(parts[4])
        val expected = decoder.decode(parts[5])
        require(salt.size in 16..32 && expected.size in 16..64)
        val actual = derive(password, salt, memory, iterations, parallelism, expected.size)
        MessageDigest.isEqual(expected, actual)
    }.getOrDefault(false)

    private fun derive(
        password: CharArray,
        salt: ByteArray,
        memory: Int,
        iterations: Int,
        parallelism: Int,
        outputBytes: Int,
    ): ByteArray {
        val passwordBytes = String(password).toByteArray(StandardCharsets.UTF_8)
        return try {
            val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(memory)
                .withIterations(iterations)
                .withParallelism(parallelism)
                .withSalt(salt)
                .build()
            ByteArray(outputBytes).also { output ->
                Argon2BytesGenerator().apply { init(parameters) }
                    .generateBytes(passwordBytes, output)
            }
        } finally {
            passwordBytes.fill(0)
        }
    }

    private const val PREFIX = "\$fhargon2id\$v=19"
}
