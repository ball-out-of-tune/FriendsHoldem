package com.friendholdem.lan.network

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.util.Base64
import java.util.UUID
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** Stable, account-free identity for this app installation. Private key never leaves Android Keystore. */
object InstallationIdentity {
    private const val PREFS = "installation_identity"
    private const val ID_KEY = "installation_id"
    private const val KEY_ALIAS = "friends_holdem_installation_p256"

    fun id(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getString(ID_KEY, null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString(ID_KEY, it).apply()
        }
    }

    fun publicKeyBase64(): String = Base64.getEncoder().encodeToString(keyPair().public.encoded)

    fun fingerprint(): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(keyPair().public.encoded)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun sign(payload: ByteArray): String {
        val signature = Signature.getInstance("SHA256withECDSA")
        signature.initSign(keyPair().private)
        signature.update(payload)
        return Base64.getEncoder().encodeToString(signature.sign())
    }

    fun tlsServerContext(): SSLContext {
        keyPair()
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(store, null)
        }.keyManagers
        return SSLContext.getInstance("TLS").apply { init(keyManagers, null, java.security.SecureRandom()) }
    }

    fun pinnedTlsClientContext(expectedPublicKeyFingerprint: String): SSLContext {
        require(expectedPublicKeyFingerprint.matches(Regex("[0-9a-fA-F]{64}"))) { "HOST_FINGERPRINT_REQUIRED" }
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {
                val certificate = chain.firstOrNull() ?: throw java.security.cert.CertificateException("EMPTY_CERTIFICATE")
                certificate.checkValidity()
                val digest = java.security.MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded)
                    .joinToString("") { "%02x".format(it) }
                if (!digest.equals(expectedPublicKeyFingerprint, ignoreCase = true)) {
                    throw java.security.cert.CertificateException("HOST_FINGERPRINT_MISMATCH")
                }
            }
        }
        return SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trust), java.security.SecureRandom())
        }
    }

    private fun keyPair(): java.security.KeyPair {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getEntry(KEY_ALIAS, null) as? KeyStore.PrivateKeyEntry
        if (existing != null) return java.security.KeyPair(existing.certificate.publicKey, existing.privateKey)
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        generator.initialize(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(java.security.spec.ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build(),
        )
        return generator.generateKeyPair()
    }
}
