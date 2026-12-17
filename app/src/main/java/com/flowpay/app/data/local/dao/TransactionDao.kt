package com.flowpay.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.flowpay.app.data.local.entity.TransactionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionDao {
    @Query("SELECT * FROM transactions WHERE senderUpi = :upiId OR receiverUpi = :upiId ORDER BY timestamp DESC")
    fun getTransactionsForUserFlow(upiId: String): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE senderUpi = :upiId OR receiverUpi = :upiId ORDER BY timestamp DESC")
    suspend fun getTransactionsForUser(upiId: String): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE senderUpi = :upiId AND status = 'OFFLINE_PENDING' ORDER BY timestamp ASC")
    suspend fun getPendingOfflineTransactions(upiId: String): List<TransactionEntity>

    @Query("SELECT COALESCE(SUM(amount), 0) FROM transactions WHERE senderUpi = :upiId AND status IN ('OFFLINE_PENDING', 'AWAITING_RECONCILIATION')")
    suspend fun getReservedOfflineAmount(upiId: String): Double

    @Query("SELECT * FROM transactions WHERE senderUpi = :upiId AND status IN ('OFFLINE_PENDING', 'AWAITING_RECONCILIATION') ORDER BY timestamp ASC")
    fun getPendingOfflineTransactionsFlow(upiId: String): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE txnId = :txnId LIMIT 1")
    suspend fun getTransactionById(txnId: String): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE senderUpi = :senderUpi AND receiverUpi = :receiverUpi AND amount = :amount AND timestamp >= :sinceTimestamp LIMIT 1")
    suspend fun findRecentDuplicate(senderUpi: String, receiverUpi: String, amount: Double, sinceTimestamp: Long): TransactionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransaction(transaction: TransactionEntity)

    @Update
    suspend fun updateTransaction(transaction: TransactionEntity)

    @Query("UPDATE transactions SET status = :newStatus WHERE txnId = :txnId")
    suspend fun updateStatus(txnId: String, newStatus: String)

    @Query("DELETE FROM transactions")
    suspend fun deleteAll()
}
