package com.flowpay.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.flowpay.app.data.local.entity.GroupPaymentEntity
import com.flowpay.app.data.local.entity.RecipientEntity
import com.flowpay.app.data.local.entity.SecurityAuditEntity
import com.flowpay.app.data.local.entity.TrustedDeviceEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TrustedDeviceDao {
    @Query("SELECT * FROM trusted_devices WHERE userId = :userId ORDER BY registeredAt DESC")
    fun getDevicesForUserFlow(userId: String): Flow<List<TrustedDeviceEntity>>

    @Query("SELECT * FROM trusted_devices WHERE deviceId = :deviceId LIMIT 1")
    suspend fun getDevice(deviceId: String): TrustedDeviceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDevice(device: TrustedDeviceEntity)

    @Query("UPDATE trusted_devices SET trustStatus = :status WHERE deviceId = :deviceId")
    suspend fun updateTrustStatus(deviceId: String, status: String)
}

@Dao
interface RecipientDao {
    @Query("SELECT * FROM recipients WHERE userId = :userId ORDER BY isEmergencyTrusted DESC, name ASC")
    fun getRecipientsFlow(userId: String): Flow<List<RecipientEntity>>

    @Query("SELECT * FROM recipients WHERE userId = :userId AND isEmergencyTrusted = 1 ORDER BY name ASC")
    fun getEmergencyRecipientsFlow(userId: String): Flow<List<RecipientEntity>>

    @Query("SELECT * FROM recipients WHERE upiId = :upiId LIMIT 1")
    suspend fun getRecipient(upiId: String): RecipientEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecipient(recipient: RecipientEntity)

    @Query("DELETE FROM recipients WHERE upiId = :upiId")
    suspend fun deleteRecipient(upiId: String)
}

@Dao
interface GroupPaymentDao {
    @Query("SELECT * FROM group_payments WHERE creatorUserId = :userId ORDER BY createdAt DESC")
    fun getGroupPaymentsFlow(userId: String): Flow<List<GroupPaymentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGroupPayment(groupPayment: GroupPaymentEntity)

    @Query("UPDATE group_payments SET status = :status WHERE groupId = :groupId")
    suspend fun updateStatus(groupId: String, status: String)
}

@Dao
interface SecurityAuditDao {
    @Query("SELECT * FROM security_audit_logs WHERE userId = :userId ORDER BY timestamp DESC LIMIT 100")
    fun getAuditLogsFlow(userId: String): Flow<List<SecurityAuditEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: SecurityAuditEntity)
}
