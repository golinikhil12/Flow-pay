package com.flowpay.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.flowpay.app.data.local.dao.GroupPaymentDao
import com.flowpay.app.data.local.dao.NotificationDao
import com.flowpay.app.data.local.dao.RecipientDao
import com.flowpay.app.data.local.dao.SecurityAuditDao
import com.flowpay.app.data.local.dao.TokenDao
import com.flowpay.app.data.local.dao.TransactionDao
import com.flowpay.app.data.local.dao.TrustedDeviceDao
import com.flowpay.app.data.local.dao.UserDao
import com.flowpay.app.data.local.entity.GroupPaymentEntity
import com.flowpay.app.data.local.entity.NotificationEntity
import com.flowpay.app.data.local.entity.RecipientEntity
import com.flowpay.app.data.local.entity.SecurityAuditEntity
import com.flowpay.app.data.local.entity.TokenEntity
import com.flowpay.app.data.local.entity.TransactionEntity
import com.flowpay.app.data.local.entity.TrustedDeviceEntity
import com.flowpay.app.data.local.entity.UserEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Database(
    entities = [
        UserEntity::class,
        TransactionEntity::class,
        TokenEntity::class,
        NotificationEntity::class,
        TrustedDeviceEntity::class,
        RecipientEntity::class,
        GroupPaymentEntity::class,
        SecurityAuditEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class FlowPayDatabase : RoomDatabase() {

    abstract fun userDao(): UserDao
    abstract fun transactionDao(): TransactionDao
    abstract fun tokenDao(): TokenDao
    abstract fun notificationDao(): NotificationDao
    abstract fun trustedDeviceDao(): TrustedDeviceDao
    abstract fun recipientDao(): RecipientDao
    abstract fun groupPaymentDao(): GroupPaymentDao
    abstract fun securityAuditDao(): SecurityAuditDao

    companion object {
        @Volatile
        private var INSTANCE: FlowPayDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN idempotencyKey TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE transactions ADD COLUMN nonce TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE transactions ADD COLUMN deviceId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE transactions ADD COLUMN providerRef TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE transactions ADD COLUMN receiptSignature TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE transactions ADD COLUMN isMerchantTx INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS trusted_devices (
                        deviceId TEXT NOT NULL PRIMARY KEY,
                        userId TEXT NOT NULL,
                        deviceName TEXT NOT NULL,
                        publicKeyEncoded TEXT NOT NULL,
                        trustStatus TEXT NOT NULL,
                        integrityStatus TEXT NOT NULL,
                        registeredAt INTEGER NOT NULL,
                        lastVerifiedAt INTEGER NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS recipients (
                        upiId TEXT NOT NULL PRIMARY KEY,
                        userId TEXT NOT NULL,
                        name TEXT NOT NULL,
                        isIdentityLocked INTEGER NOT NULL,
                        identityLockHash TEXT NOT NULL,
                        isEmergencyTrusted INTEGER NOT NULL,
                        lastPaidAt INTEGER NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS group_payments (
                        groupId TEXT NOT NULL PRIMARY KEY,
                        creatorUserId TEXT NOT NULL,
                        title TEXT NOT NULL,
                        totalAmount REAL NOT NULL,
                        membersJson TEXT NOT NULL,
                        status TEXT NOT NULL,
                        createdAt INTEGER NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS security_audit_logs (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        userId TEXT NOT NULL,
                        deviceId TEXT NOT NULL,
                        eventType TEXT NOT NULL,
                        severity TEXT NOT NULL,
                        details TEXT NOT NULL,
                        timestamp INTEGER NOT NULL
                    )"""
                )
            }
        }

        fun getDatabase(context: Context): FlowPayDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    FlowPayDatabase::class.java,
                    "flowpay_database"
                )
                .addMigrations(MIGRATION_1_2)
                .addCallback(DatabaseCallback())
                .build()
                INSTANCE = instance
                instance
            }
        }

        private class DatabaseCallback : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                INSTANCE?.let { database ->
                    CoroutineScope(Dispatchers.IO).launch {
                        seedDatabase(database)
                    }
                }
            }
        }

        suspend fun seedDatabase(database: FlowPayDatabase) {
            val userDao = database.userDao()
            val transactionDao = database.transactionDao()
            val notificationDao = database.notificationDao()

            if (userDao.getUserById("user_1") == null) {
                val user1 = UserEntity(
                    id = "user_1",
                    name = "Nikhil",
                    phone = "9876543210",
                    upiId = "nikhil@flowpay",
                    bankName = "State Bank of India",
                    accountNumber = "1234567890",
                    ifscCode = "SBIN0001234",
                    walletBalance = 50000.0,
                    offlineQuota = 5000.0,
                    pin = "1234",
                    kycStatus = "Verified",
                    email = "nikhil@example.com"
                )
                val user2 = UserEntity(
                    id = "user_2",
                    name = "Rahul",
                    phone = "9123456780",
                    upiId = "rahul@flowpay",
                    bankName = "HDFC Bank",
                    accountNumber = "9876543210",
                    ifscCode = "HDFC0005678",
                    walletBalance = 30000.0,
                    offlineQuota = 5000.0,
                    pin = "1234",
                    kycStatus = "Verified",
                    email = "rahul@example.com"
                )
                userDao.insertAll(listOf(user1, user2))

                // Seed welcome transactions
                val welcomeTxn = TransactionEntity(
                    txnId = "TXN_INIT_001",
                    senderUpi = "system@flowpay",
                    senderName = "FlowPay Welcome Bonus",
                    receiverUpi = "nikhil@flowpay",
                    receiverName = "Nikhil",
                    amount = 50000.0,
                    timestamp = System.currentTimeMillis() - 86400000L,
                    status = "DEMO_SUCCESS",
                    mode = "ONLINE",
                    token = "WELCOME_TOKEN_NIKHIL",
                    paymentMethod = "State Bank of India",
                    note = "Initial Deposit",
                    category = "Transfer"
                )
                transactionDao.insertTransaction(welcomeTxn)

                notificationDao.insertNotification(
                    NotificationEntity(
                        userId = "user_1",
                        title = "Welcome to FlowPay!",
                        message = "Your offline UPI payment account is active. Balance: ₹50,000.",
                        type = "INFO"
                    )
                )
                notificationDao.insertNotification(
                    NotificationEntity(
                        userId = "user_2",
                        title = "Welcome to FlowPay!",
                        message = "Your offline UPI payment account is active. Balance: ₹30,000.",
                        type = "INFO"
                    )
                )
            }
        }
    }
}
