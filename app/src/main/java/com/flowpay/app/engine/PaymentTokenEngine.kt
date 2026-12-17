package com.flowpay.app.engine

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.flowpay.app.data.local.dao.TokenDao
import com.flowpay.app.data.local.entity.TokenEntity
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

/** Device-local demo signing. This key is not issued or trusted by a bank or PSP. */
class PaymentTokenEngine(private val tokenDao: TokenDao) {
    private val alias = "flowpay_demo_signing_key"

    fun generateToken(
        senderUpi: String,
        receiverUpi: String,
        amount: Double,
        timestamp: Long,
        nonce: String = UUID.randomUUID().toString()
    ): String {
        require(amount.isFinite() && amount > 0) { "Enter a valid amount." }
        val payload = listOf(
            "FlowPay-DEMO-v1", senderUpi.lowercase(), receiverUpi.lowercase(),
            "%.2f".format(java.util.Locale.US, amount), timestamp.toString(), nonce
        ).joinToString("|")
        val keys = signingKeyPair()
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.update(payload.toByteArray(Charsets.UTF_8))
        return listOf(
            encode(payload.toByteArray(Charsets.UTF_8)),
            encode(signer.sign()),
            encode(keys.public.encoded)
        ).joinToString(".")
    }

    fun verifyToken(token: String): Boolean {
        return try {
            val parts = token.split(".")
            if (parts.size != 3) false else {
                val publicKey = java.security.KeyFactory.getInstance("EC").generatePublic(
                    java.security.spec.X509EncodedKeySpec(Base64.decode(parts[2], Base64.URL_SAFE or Base64.NO_WRAP))
                )
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(publicKey)
                    update(Base64.decode(parts[0], Base64.URL_SAFE or Base64.NO_WRAP))
                    verify(Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP))
                }
            }
        } catch (_: Exception) { false }
    }

    suspend fun validateAndRegisterToken(
        tokenHash: String,
        txnId: String,
        senderUpi: String,
        receiverUpi: String,
        amount: Double
    ): Boolean {
        require(verifyToken(tokenHash)) { "Could not verify this device's demo signature." }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(tokenHash.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        check(tokenDao.getToken(digest) == null) { "Duplicate payment reference detected." }
        tokenDao.insertToken(
            TokenEntity(digest, txnId, senderUpi, receiverUpi, amount, System.currentTimeMillis(), true)
        )
        return true
    }

    suspend fun isTokenUsed(tokenHash: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(tokenHash.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return tokenDao.getToken(digest) != null
    }

    private fun signingKeyPair(): java.security.KeyPair {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(alias, null)
        if (existing != null) {
            val certificate = store.getCertificate(alias)
            return java.security.KeyPair(certificate.publicKey, existing as java.security.PrivateKey)
        }
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        generator.initialize(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
        )
        return generator.generateKeyPair()
    }

    private fun encode(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
}
