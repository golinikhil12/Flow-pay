package com.flowpay.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "trusted_devices")
data class TrustedDeviceEntity(
    @PrimaryKey
    val deviceId: String,
    val userId: String,
    val deviceName: String,
    val publicKeyEncoded: String,
    val trustStatus: String = "TRUSTED", // TRUSTED, PENDING, REVOKED
    val integrityStatus: String = "VERIFIED", // VERIFIED, FLAGGED
    val registeredAt: Long = System.currentTimeMillis(),
    val lastVerifiedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "recipients")
data class RecipientEntity(
    @PrimaryKey
    val upiId: String,
    val userId: String,
    val name: String,
    val isIdentityLocked: Boolean = false,
    val identityLockHash: String = "",
    val isEmergencyTrusted: Boolean = false,
    val lastPaidAt: Long = 0L
)

@Entity(tableName = "group_payments")
data class GroupPaymentEntity(
    @PrimaryKey
    val groupId: String,
    val creatorUserId: String,
    val title: String,
    val totalAmount: Double,
    val membersJson: String,
    val status: String = "PAYMENT_REQUEST",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "security_audit_logs")
data class SecurityAuditEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val userId: String,
    val deviceId: String,
    val eventType: String,
    val severity: String = "INFO", // INFO, WARNING, CRITICAL
    val details: String,
    val timestamp: Long = System.currentTimeMillis()
)
