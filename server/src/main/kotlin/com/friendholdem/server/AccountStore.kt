package com.friendholdem.server

import com.friendholdem.auth.AccountCredentials
import com.friendholdem.protocol.AuthIntent
import com.friendholdem.protocol.Hello
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

internal data class AuthenticatedAccount(
    val accountId: String,
    val username: String,
    val token: String,
)

internal data class AccountAuthResult(
    val account: AuthenticatedAccount? = null,
    val errorCode: String? = null,
)

/** Small atomic authority-local account store. Passwords are stored only as Argon2id verifiers. */
internal class AccountStore(private val dataDirectory: Path) {
    private data class Token(val hash: ByteArray, val expiresAt: Long, val devicePublicKey: String?)
    private data class Account(
        val id: String,
        val username: String,
        var passwordHash: String,
        val tokens: MutableList<Token> = mutableListOf(),
    )
    private data class Failure(var windowStart: Long, var count: Int)

    private val path = dataDirectory.resolve("accounts-v1.store")
    private val random = SecureRandom()
    private val accounts = linkedMapOf<String, Account>()
    private val failures = mutableMapOf<String, Failure>()

    init {
        Files.createDirectories(dataDirectory)
        if (Files.isRegularFile(path)) read()
    }

    @Synchronized
    fun authenticate(hello: Hello): AccountAuthResult {
        val intent = hello.authIntent ?: return AccountAuthResult(errorCode = "AUTH_INTENT_REQUIRED")
        val username = runCatching {
            AccountCredentials.normalizeUsername(hello.username ?: hello.nickname)
        }.getOrNull() ?: return AccountAuthResult(errorCode = "INVALID_USERNAME")
        if (rateLimited(username)) return AccountAuthResult(errorCode = "RATE_LIMITED")
        val now = System.currentTimeMillis()
        val existing = accounts[username]
        val account = when (intent) {
            AuthIntent.REGISTER -> {
                if (existing != null) return AccountAuthResult(errorCode = "ACCOUNT_EXISTS")
                val password = hello.password ?: return AccountAuthResult(errorCode = "INVALID_PASSWORD")
                val chars = password.toCharArray()
                val verifier = try { AccountCredentials.hash(chars) } catch (_: IllegalArgumentException) {
                    return AccountAuthResult(errorCode = "INVALID_PASSWORD")
                } finally { chars.fill('\u0000') }
                Account(UUID.randomUUID().toString(), username, verifier).also { accounts[username] = it }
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
                val found = existing ?: return AccountAuthResult(errorCode = "TOKEN_INVALID")
                val provided = hello.authToken ?: return AccountAuthResult(errorCode = "TOKEN_INVALID")
                val tokenHash = sha256(provided)
                val matched = found.tokens.any {
                    it.expiresAt >= now && MessageDigest.isEqual(it.hash, tokenHash)
                }
                if (!matched) return AccountAuthResult(errorCode = "TOKEN_INVALID")
                found // Keep the old token valid so a lost Welcome cannot lock the client out.
            }
        }
        failures.remove(username)
        account.tokens.removeIf { it.expiresAt < now }
        val rawToken = token()
        account.tokens += Token(sha256(rawToken), now + TOKEN_TTL_MILLIS, hello.devicePublicKey)
        while (account.tokens.size > MAX_TOKENS_PER_ACCOUNT) account.tokens.removeAt(0)
        save()
        return AccountAuthResult(AuthenticatedAccount(account.id, account.username, rawToken))
    }

    private fun rateLimited(username: String): Boolean {
        val now = System.currentTimeMillis()
        val failure = failures[username] ?: return false
        if (now - failure.windowStart > FAILURE_WINDOW_MILLIS) {
            failures.remove(username)
            return false
        }
        return failure.count >= MAX_FAILURES_PER_WINDOW
    }

    private fun invalidCredentials(username: String): AccountAuthResult {
        val now = System.currentTimeMillis()
        val failure = failures.getOrPut(username) { Failure(now, 0) }
        if (now - failure.windowStart > FAILURE_WINDOW_MILLIS) {
            failure.windowStart = now
            failure.count = 0
        }
        failure.count++
        return AccountAuthResult(errorCode = "INVALID_CREDENTIALS")
    }

    private fun save() {
        val temporary = Files.createTempFile(dataDirectory, ".accounts-", ".tmp")
        try {
            DataOutputStream(Files.newOutputStream(temporary, StandardOpenOption.TRUNCATE_EXISTING)).use { output ->
                output.writeInt(MAGIC)
                output.writeInt(VERSION)
                output.writeInt(accounts.size)
                accounts.values.forEach { account ->
                    output.writeUTF(account.id)
                    output.writeUTF(account.username)
                    output.writeUTF(account.passwordHash)
                    output.writeInt(account.tokens.size)
                    account.tokens.forEach { token ->
                        output.writeInt(token.hash.size)
                        output.write(token.hash)
                        output.writeLong(token.expiresAt)
                        output.writeBoolean(token.devicePublicKey != null)
                        token.devicePublicKey?.let(output::writeUTF)
                    }
                }
            }
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun read() = DataInputStream(Files.newInputStream(path)).use { input ->
        require(input.readInt() == MAGIC && input.readInt() == VERSION) { "Unsupported account store" }
        repeat(input.readInt()) {
            val account = Account(input.readUTF(), input.readUTF(), input.readUTF())
            repeat(input.readInt()) {
                val hash = ByteArray(input.readInt()).also(input::readFully)
                val expires = input.readLong()
                val deviceKey = if (input.readBoolean()) input.readUTF() else null
                account.tokens += Token(hash, expires, deviceKey)
            }
            accounts[account.username] = account
        }
    }

    private fun token(): String = ByteArray(32).also(random::nextBytes)
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
    private fun sha256(value: String): ByteArray = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))

    private companion object {
        const val MAGIC = 0x4c484143
        const val VERSION = 1
        const val MAX_TOKENS_PER_ACCOUNT = 5
        const val TOKEN_TTL_MILLIS = 30L * 24 * 60 * 60 * 1_000
        const val FAILURE_WINDOW_MILLIS = 5L * 60 * 1_000
        const val MAX_FAILURES_PER_WINDOW = 8
    }
}
