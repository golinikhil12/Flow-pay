package com.flowpay.app.engine

/**
 * Integration specification and adapter for authorized offline payment infrastructure
 * (e.g. NPCI UPI Lite X via a sponsor bank / PSP SDK).
 *
 * Genuine offline transfers remain disabled until a certified provider SDK is integrated.
 */
data class ProviderIntegrationSpec(
    val protocolName: String,
    val requiresSponsorBankOrPsp: Boolean,
    val requiresNfcHceOrSecureElement: Boolean,
    val requiresProvisionedFunds: Boolean,
    val requiresHardwareAttestation: Boolean,
    val maxPerTxnLimitInr: Double,
    val maxCumulativeOfflineLimitInr: Double
)

data class OfflineTransferRequest(
    val txnId: String,
    val idempotencyKey: String,
    val senderUpi: String,
    val receiverUpi: String,
    val receiverName: String,
    val amount: Double,
    val nonce: String,
    val timestamp: Long,
    val deviceId: String
)

sealed class OfflineTransferOutcome {
    data class Recorded(
        val providerRef: String,
        val receiptSignature: String,
        val status: PaymentStatus = PaymentStatus.OFFLINE_TRANSACTION_RECORDED
    ) : OfflineTransferOutcome()

    data class Unavailable(val reason: String) : OfflineTransferOutcome()
    data class Rejected(val reason: String) : OfflineTransferOutcome()
}

interface OfflinePaymentProvider {
    val isAuthorizedIntegrationAvailable: Boolean
    val providerName: String
    val integrationSpec: ProviderIntegrationSpec

    suspend fun getProvisionedOfflineBalance(userId: String): Double?
    suspend fun executeAuthorizedOfflineTransfer(request: OfflineTransferRequest): OfflineTransferOutcome
    suspend fun reconcileWithProvider(txnId: String, providerRef: String?): PaymentStatus
}

/**
 * Default safe placeholder when no NPCI UPI Lite X / sponsor-bank PSP SDK is configured.
 * Never simulates money movement or deducts fake wallet balances.
 */
class UnprovisionedUpiLiteXProvider : OfflinePaymentProvider {
    override val isAuthorizedIntegrationAvailable: Boolean = false
    override val providerName: String = "UPI Lite X (Integration Required)"

    override val integrationSpec = ProviderIntegrationSpec(
        protocolName = "NPCI UPI Lite X / Certified Offline PSP",
        requiresSponsorBankOrPsp = true,
        requiresNfcHceOrSecureElement = true,
        requiresProvisionedFunds = true,
        requiresHardwareAttestation = true,
        maxPerTxnLimitInr = 500.0,
        maxCumulativeOfflineLimitInr = 2000.0
    )

    override suspend fun getProvisionedOfflineBalance(userId: String): Double? = null

    override suspend fun executeAuthorizedOfflineTransfer(request: OfflineTransferRequest): OfflineTransferOutcome {
        return OfflineTransferOutcome.Unavailable(
            "Offline Payment Unavailable: No authorized UPI Lite X or sponsor-bank PSP integration is active on this device."
        )
    }

    override suspend fun reconcileWithProvider(txnId: String, providerRef: String?): PaymentStatus {
        return PaymentStatus.PENDING_RECONCILIATION
    }
}

/**
 * Simulated Demo Offline NFC provider for two-device presentation with Demo Balances.
 * Clearly labeled as Demo / Simulated — never represents real bank money or NPCI UPI Lite X.
 */
class DemoNfcOfflineProvider(
    private val userDao: com.flowpay.app.data.local.dao.UserDao,
    private val transactionDao: com.flowpay.app.data.local.dao.TransactionDao
) : OfflinePaymentProvider {
    override val isAuthorizedIntegrationAvailable: Boolean = true
    override val providerName: String = "Demo Offline NFC (Simulated)"

    override val integrationSpec = ProviderIntegrationSpec(
        protocolName = "FlowPay Demo NFC / Offline Ledger (Simulated)",
        requiresSponsorBankOrPsp = false,
        requiresNfcHceOrSecureElement = false,
        requiresProvisionedFunds = true,
        requiresHardwareAttestation = false,
        maxPerTxnLimitInr = 5000.0,
        maxCumulativeOfflineLimitInr = 10000.0
    )

    override suspend fun getProvisionedOfflineBalance(userId: String): Double? {
        return userDao.getUserById(userId)?.walletBalance
    }

    override suspend fun executeAuthorizedOfflineTransfer(request: OfflineTransferRequest): OfflineTransferOutcome {
        val sender = userDao.getUserByUpi(request.senderUpi)
            ?: return OfflineTransferOutcome.Rejected("Sender demo account not found.")
        if (sender.walletBalance < request.amount) {
            return OfflineTransferOutcome.Rejected("Insufficient Demo Balance (₹${"%.2f".format(sender.walletBalance)} available).")
        }
        val reserved = transactionDao.getReservedOfflineAmount(sender.upiId)
        val limitCheck = DynamicLimitManager(
            OfflineLimitPolicy(perTxnLimit = 5000.0, cumulativeOfflineLimit = 10000.0)
        ).check(request.amount, reserved)
        if (!limitCheck.allowed) {
            return OfflineTransferOutcome.Rejected(limitCheck.reason)
        }
        userDao.debitBalance(sender.upiId, request.amount)
        val receiver = userDao.getUserByUpi(request.receiverUpi)
        if (receiver != null) {
            userDao.creditBalance(receiver.upiId, request.amount)
        }
        return OfflineTransferOutcome.Recorded(
            providerRef = "DEMO-NFC-${request.nonce.take(8).uppercase()}",
            receiptSignature = request.idempotencyKey.take(32),
            status = PaymentStatus.OFFLINE_TRANSACTION_RECORDED
        )
    }

    override suspend fun reconcileWithProvider(txnId: String, providerRef: String?): PaymentStatus {
        return PaymentStatus.PENDING_RECONCILIATION
    }
}
