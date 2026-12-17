package com.flowpay.app.engine

import com.flowpay.app.data.local.entity.TransactionEntity
import java.security.MessageDigest

data class OfflineDigitalReceipt(
    val txnId: String,
    val senderUpi: String,
    val receiverUpi: String,
    val receiverName: String,
    val amount: Double,
    val timestamp: Long,
    val status: PaymentStatus,
    val receiptHash: String,
    val isProviderVerified: Boolean
)

/**
 * Creates and verifies tamper-evident Offline Digital Receipts.
 */
class DigitalReceiptManager {

    fun buildReceipt(txn: TransactionEntity): OfflineDigitalReceipt {
        val status = PaymentStatus.fromCode(txn.status)
        val canonical = "${txn.txnId}|${txn.senderUpi.lowercase()}|${txn.receiverUpi.lowercase()}|${"%.2f".format(java.util.Locale.US, txn.amount)}|${txn.timestamp}|${txn.nonce}"
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return OfflineDigitalReceipt(
            txnId = txn.txnId,
            senderUpi = txn.senderUpi,
            receiverUpi = txn.receiverUpi,
            receiverName = txn.receiverName,
            amount = txn.amount,
            timestamp = txn.timestamp,
            status = status,
            receiptHash = txn.receiptSignature.ifBlank { hash },
            isProviderVerified = status == PaymentStatus.PROVIDER_CONFIRMED_SUCCESSFUL
        )
    }
}
