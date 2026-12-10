package com.friendholdem.lan.network

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.friendholdem.auth.AccountCredentials
import com.friendholdem.protocol.AuthIntent
import com.friendholdem.protocol.Hello
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class SavedAuthorityProfile(
    val authority: String,
    val username: String,
    val accountId: String,
    val authToken: String,
    val lastRoomId: String? = null,
)

/** Keystore-encrypted client tokens. Passwords are intentionally never accepted by this store. */
class SecureAccountStore(context: Context) {
    @Serializable private data class Profiles(val values: List<SavedAuthorityProfile> = emptyList())
    private val blob = EncryptedAtomicJson(context, "client_profiles.bin", "friends_holdem_client_accounts_aes")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Synchronized fun profile(authority: String, username: String): SavedAuthorityProfile? =
        read().values.firstOrNull { it.authority == authority && it.username == username }

    @Synchronized fun save(profile: SavedAuthorityProfile) {
        val current = read().values.filterNot {
            it.authority == profile.authority && it.username == profile.username
        }
        blob.write(json.encodeToString(Profiles.serializer(), Profiles(current + profile)).toByteArray())
    }

    @Synchronized fun clear(authority: String, username: String) {
        val remaining = read().values.filterNot { it.authority == authority && it.username == username }
        blob.write(json.encodeToString(Profiles.serializer(), Profiles(remaining)).toByteArray())
    }

    @Synchronized fun clearAll() {
        blob.write(json.encodeToString(Profiles.serializer(), Profiles()).toByteArray())
    }

    private fun read(): Profiles = blob.read()?.let {
        runCatching { json.decodeFromString(Profiles.serializer(), it.toString(Charsets.UTF_8)) }.getOrNull()
    } ?: Profiles()
}

internal data class LocalAuthenticatedAccount(val accountId: String, val username: String, val token: String)
internal data class LocalAuthResult(
    val account: LocalAuthenticatedAccount? = null,
    val errorCode: String? = null,
)

/** Android-hosted LAN authority account database, encrypted at rest with Android Keystore. */
class LanAccountAuthorityStore(context: Context) {
    @Serializable private data class TokenRecord(val hash: String, val expiresAt: Long)
    @Serializable private data class AccountRecord(
        val id: String,
        val username: String,
        val passwordHash: String,
        val tokens: List<TokenRecord> = emptyList(),
    )
    @Serializable private data class Accounts(val values: List<AccountRecord> = emptyList())

    private val blob = EncryptedAtomicJson(context, "lan_accounts.bin", "friends_holdem_lan_accounts_aes")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val random = SecureRandom()
    private val failures = mutableMapOf<String, Pair<Long, Int>>()

    @Synchronized internal fun authenticate(hello: Hello): LocalAuthResult {
        val intent = hello.authIntent ?: return LocalAuthResult(errorCode = "AUTH_INTENT_REQUIRED")
        val username = runCatching {
            AccountCredentials.normalizeUsername(hello.username ?: hello.nickname)
        }.getOrNull() ?: return LocalAuthResult(errorCode = "INVALID_USERNAME")
        if (isRateLimited(username)) return LocalAuthResult(errorCode = "RATE_LIMITED")
        val mutable = read().values.toMutableList()
        val index = mutable.indexOfFirst { it.username == username }
        val existing = mutable.getOrNull(index)
        val now = System.currentTimeMillis()
        val account = when (intent) {
            AuthIntent.REGISTER -> {
                if (existing != null) return LocalAuthResult(errorCode = "ACCOUNT_EXISTS")
                val password = hello.password ?: return LocalAuthResult(errorCode = "INVALID_PASSWORD")
                val chars = password.toCharArray()
                val verifier = try { AccountCredentials.hash(chars) } catch (_: IllegalArgumentException) {
                    return LocalAuthResult(errorCode = "INVALID_PASSWORD")
                } finally { chars.fill('\u0000') }
                AccountRecord(UUID.randomUUID().toString(), username, verifier)
            }
            AuthIntent.PASSWORD_LOGIN -> {
                val found = existing ?: return invalidCredentials(username)
                val password = hello.password ?: return invalidCredentials(username)
                val chars = password.toCharArray()
                val valid = try { AccountCredentials.verify(chars, found.passwordHash) } finally { chars.fill('\u0000') }
                if (!valid) return invalidCredentials(username)
                found
            }
            AuthIntent.TOKEN_LOGIN -> {
                val found = existing ?: return LocalAuthResult(errorCode = "TOKEN_INVALID")
                val provided = hello.authToken ?: return LocalAuthResult(errorCode = "TOKEN_INVALID")
                val tokenHash = hashToken(provided)
                if (found.tokens.none { it.expiresAt >= now && constantEquals(it.hash, tokenHash) }) {
                    return LocalAuthResult(errorCode = "TOKEN_INVALID")
                }
                found
            }
        }
        failures.remove(username)
        val token = ByteArray(32).also(random::nextBytes).let {
            Base64.getUrlEncoder().withoutPadding().encodeToString(it)
        }
        val updated = account.copy(
            tokens = (account.tokens.filter { it.expiresAt >= now } +
                TokenRecord(hashToken(token), now + TOKEN_TTL_MILLIS)).takeLast(5),
        )
        if (index >= 0) mutable[index] = updated else mutable += updated
        blob.write(json.encodeToString(Accounts.serializer(), Accounts(mutable)).toByteArray())
        return LocalAuthResult(LocalAuthenticatedAccount(updated.id, updated.username, token))
    }

    private fun read(): Accounts = blob.read()?.let {
        runCatching { json.decodeFromString(Accounts.serializer(), it.toString(Charsets.UTF_8)) }.getOrNull()
    } ?: Accounts()

    private fun isRateLimited(username: String): Boolean {
        val (start, count) = failures[username] ?: return false
        if (System.currentTimeMillis() - start > FAILURE_WINDOW_MILLIS) {
            failures.remove(username)
            return false
        }
        return count >= 8
    }

    private fun invalidCredentials(username: String): LocalAuthResult {
        recordFailure(username)
        return LocalAuthResult(errorCode = "INVALID_CREDENTIALS")
    }

    private fun recordFailure(username: String) {
        val now = System.currentTimeMillis()
        val current = failures[username]
        failures[username] = if (current == null || now - current.first > FAILURE_WINDOW_MILLIS) {
            now to 1
        } else current.first to current.second + 1
    }

    private fun hashToken(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).let { Base64.getEncoder().encodeToString(it) }
    private fun constantEquals(left: String, right: String): Boolean = MessageDigest.isEqual(
        left.toByteArray(Charsets.US_ASCII), right.toByteArray(Charsets.US_ASCII),
    )

    private companion object {
        const val TOKEN_TTL_MILLIS = 30L * 24 * 60 * 60 * 1_000
        const val FAILURE_WINDOW_MILLIS = 5L * 60 * 1_000
    }
}

private class EncryptedAtomicJson(context: Context, filename: String, private val alias: String) {
    private val file = AtomicFile(context.applicationContext.filesDir.resolve(filename))
    private val key: SecretKey by lazy(::loadOrCreateKey)

    fun read(): ByteArray? {
        if (!file.baseFile.exists()) return null
        return runCatching {
            val payload = file.openRead().use { it.readBytes() }
            require(payload.isNotEmpty())
            val nonceSize = payload[0].toInt() and 0xff
            require(nonceSize in 12..16 && payload.size > nonceSize + 1)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(128, payload.copyOfRange(1, nonceSize + 1)),
            )
            cipher.doFinal(payload.copyOfRange(nonceSize + 1, payload.size))
        }.getOrNull()
    }

    fun write(plaintext: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val payload = byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + cipher.doFinal(plaintext)
        val output = file.startWrite()
        try {
            output.write(payload)
            output.flush()
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
    }

    private fun loadOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }
}
