package com.flowpay.app.engine

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.SecureRandom

/**
 * Hardware-backed AES256-GCM encrypted key-value storage for sensitive session tokens.
 */
class EncryptedTokenVault(context: Context) {
    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val prefs = EncryptedSharedPreferences.create(
        context,
        "flowpay_secure_vault",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun putSecret(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    fun getSecret(key: String): String? = prefs.getString(key, null)

    fun clearAll() {
        prefs.edit().clear().apply()
    }
}

/**
 * Guards against wrong-recipient payments with session verification codes and high-amount warnings.
 */
object PaymentSafetyGuard {
    private val random = SecureRandom()

    fun generateSessionCode(): String = "%04d".format(random.nextInt(10000))

    fun requiresExtraConfirmation(amount: Double, isTrustedRecipient: Boolean): Boolean {
        return amount >= 2000.0 || !isTrustedRecipient
    }
}
