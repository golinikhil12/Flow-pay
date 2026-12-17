package com.flowpay.app.engine

import com.flowpay.app.data.local.dao.NotificationDao
import com.flowpay.app.data.local.dao.TransactionDao
import com.flowpay.app.data.local.dao.UserDao
import com.flowpay.app.data.local.entity.NotificationEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class OfflineSyncManager(
    private val transactionDao: TransactionDao,
    private val userDao: UserDao,
    private val notificationDao: NotificationDao
) {

    /** Marks local demo requests as ready for a future authorized-provider reconciliation.
     * Connectivity alone cannot settle an offline request, so no receiver credit is created here.
     */
    suspend fun syncPendingTransactions(
        senderUpi: String,
        provider: OfflinePaymentProvider = UnprovisionedUpiLiteXProvider()
    ): Int = withContext(Dispatchers.IO) {
        val pendingList = transactionDao.getPendingOfflineTransactions(senderUpi)
        if (pendingList.isEmpty()) return@withContext 0

        var syncedCount = 0
        for (txn in pendingList) {
            try {
                val sender = userDao.getUserByUpi(txn.senderUpi)
                val nextStatus = if (provider.isAuthorizedIntegrationAvailable) {
                    provider.reconcileWithProvider(txn.txnId, txn.providerRef.ifBlank { null }).code
                } else {
                    PaymentStatus.PENDING_RECONCILIATION.code
                }
                transactionDao.updateStatus(txn.txnId, nextStatus)
                syncedCount++

                // Notify Sender
                if (sender != null) {
                    notificationDao.insertNotification(
                        NotificationEntity(
                            userId = sender.id,
                            title = "Reconciliation status updated",
                            message = "₹${txn.amount} to ${txn.receiverName} is ${PaymentStatus.fromCode(nextStatus).label}.",
                            type = "RECONCILIATION_PENDING"
                        )
                    )
                }

            } catch (e: Exception) {
                // Keep the request reserved and visible for manual review; never infer settlement.
            }
        }

        syncedCount
    }
}
