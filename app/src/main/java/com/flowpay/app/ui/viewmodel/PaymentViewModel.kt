package com.flowpay.app.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.flowpay.app.data.local.FlowPayDatabase
import com.flowpay.app.data.local.entity.NotificationEntity
import com.flowpay.app.data.local.entity.TransactionEntity
import com.flowpay.app.data.local.entity.UserEntity
import com.flowpay.app.data.repository.UserPreferencesRepository
import com.flowpay.app.engine.DemoNfcOfflineProvider
import com.flowpay.app.engine.OfflinePaymentProvider
import com.flowpay.app.engine.OfflineTransferOutcome
import com.flowpay.app.engine.OfflineTransferRequest
import com.flowpay.app.engine.PaymentStatus
import com.flowpay.app.engine.PaymentTokenEngine
import com.flowpay.app.engine.UnprovisionedUpiLiteXProvider
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.room.withTransaction
import java.util.UUID

sealed class PaymentResult {
    object Idle : PaymentResult()
    data class Success(val transaction: TransactionEntity) : PaymentResult()
    data class PendingOffline(val transaction: TransactionEntity) : PaymentResult()
    data class OnlinePaymentReady(val transaction: TransactionEntity, val upiUri: String) : PaymentResult()
    data class Failed(val reason: String) : PaymentResult()
}

class PaymentViewModel(application: Application) : AndroidViewModel(application) {

    private val db = FlowPayDatabase.getDatabase(application)
    private val userDao = db.userDao()
    private val transactionDao = db.transactionDao()
    private val notificationDao = db.notificationDao()
    private val tokenDao = db.tokenDao()

    val tokenEngine = PaymentTokenEngine(tokenDao)
    val offlineProvider: OfflinePaymentProvider = DemoNfcOfflineProvider(userDao, transactionDao)
    private val prefsRepo = UserPreferencesRepository(application)

    private val _offlineProviderAvailable = MutableStateFlow(offlineProvider.isAuthorizedIntegrationAvailable)
    val offlineProviderAvailable: StateFlow<Boolean> = _offlineProviderAvailable.asStateFlow()

    private val _recipientUpi = MutableStateFlow("")
    val recipientUpi: StateFlow<String> = _recipientUpi.asStateFlow()

    private val _recipientName = MutableStateFlow("")
    val recipientName: StateFlow<String> = _recipientName.asStateFlow()

    private val _amount = MutableStateFlow("")
    val amount: StateFlow<String> = _amount.asStateFlow()

    private val _note = MutableStateFlow("FlowPay Transfer")
    val note: StateFlow<String> = _note.asStateFlow()

    private val _paymentResult = MutableStateFlow<PaymentResult>(PaymentResult.Idle)
    val paymentResult: StateFlow<PaymentResult> = _paymentResult.asStateFlow()

    private val _isProcessing = MutableStateFlow(false)
    val isProcessing: StateFlow<Boolean> = _isProcessing.asStateFlow()

    fun setRecipient(upi: String, name: String) {
        _recipientUpi.value = upi
        _recipientName.value = name
    }

    fun setAmount(value: String) {
        _amount.value = value
    }

    fun setNote(value: String) {
        _note.value = value
    }

    /**
     * Parses standard UPI URI string (e.g. upi://pay?pa=rahul@flowpay&pn=Rahul&am=500)
     */
    fun parseQrCode(qrData: String): Boolean {
        return try {
            if (qrData.startsWith("flowpay://", ignoreCase = true)) {
                val uri = Uri.parse(qrData)
                val pa = uri.getQueryParameter("pa") ?: return false
                val pn = uri.getQueryParameter("pn") ?: pa.substringBefore("@")
                val kind = uri.getQueryParameter("kind")
                val am = uri.getQueryParameter("am").orEmpty()
                if (!uri.host.equals("pay", true) || kind != "offline-demo" ||
                    !pa.matches(Regex("[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}")) ||
                    (am.isNotEmpty() && (am.toBigDecimalOrNull() == null || am.toBigDecimal() <= java.math.BigDecimal.ZERO))) return false
                _recipientUpi.value = pa
                _recipientName.value = pn
                _amount.value = am
                true
            } else if (qrData.startsWith("upi://", ignoreCase = true)) {
                val uri = Uri.parse(qrData)
                if (!uri.scheme.equals("upi", ignoreCase = true) || !uri.host.equals("pay", ignoreCase = true)) return false
                val pa = uri.getQueryParameter("pa") ?: ""
                val pn = uri.getQueryParameter("pn") ?: pa.substringBefore("@")
                val am = uri.getQueryParameter("am") ?: ""
                val currency = uri.getQueryParameter("cu") ?: "INR"
                if (!pa.matches(Regex("[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}")) || !currency.equals("INR", true)) return false
                if (am.isNotEmpty() && (am.toBigDecimalOrNull() == null || am.toBigDecimal() <= java.math.BigDecimal.ZERO)) return false
                if (pa.isNotEmpty()) {
                    _recipientUpi.value = pa
                    _recipientName.value = if (pn.isNotEmpty()) pn else pa
                    _amount.value = am
                    return true
                }
            } else if (qrData.trim().matches(Regex("[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}"))) {
                _recipientUpi.value = qrData.trim()
                _recipientName.value = qrData.trim().substringBefore("@").replaceFirstChar { it.uppercase() }
                _amount.value = ""
                return true
            }
            false
        } catch (e: Exception) {
            false
        }
    }

    fun executePayment(hasInternetConnection: Boolean) {
        viewModelScope.launch {
            _isProcessing.value = true
            try {
                val activeId = prefsRepo.activeUserIdFlow.first()
                val sender = userDao.getUserById(activeId)
                if (sender == null) {
                    _paymentResult.value = PaymentResult.Failed("Could not load your FlowPay profile. Please try again.")
                    return@launch
                }

                val amountText = _amount.value.trim()
                val amount = amountText.toBigDecimalOrNull()
                if (amount == null || amount <= java.math.BigDecimal.ZERO || amount.scale() > 2) {
                    _paymentResult.value = PaymentResult.Failed("Please enter a valid amount.")
                    return@launch
                }

                val targetUpi = _recipientUpi.value.trim()
                val targetName = _recipientName.value.trim().ifBlank { targetUpi.substringBefore("@") }
                if (!targetUpi.matches(Regex("[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}"))) {
                    _paymentResult.value = PaymentResult.Failed("Enter a valid recipient UPI ID.")
                    return@launch
                }
                if (targetUpi.equals(sender.upiId, ignoreCase = true)) {
                    _paymentResult.value = PaymentResult.Failed("You cannot send a payment to your own account.")
                    return@launch
                }

                val timestamp = System.currentTimeMillis()
                val amountValue = amount.setScale(2, java.math.RoundingMode.UNNECESSARY).toDouble()

                // Anti-Duplicate Payment Shield: block identical payment within 20 seconds
                val duplicate = transactionDao.findRecentDuplicate(
                    sender.upiId, targetUpi, amountValue, timestamp - 20_000L
                )
                if (duplicate != null) {
                    _paymentResult.value = PaymentResult.Failed(
                        "Duplicate payment blocked by Anti-Duplicate Payment Shield (Ref: ${duplicate.txnId})."
                    )
                    return@launch
                }

                val nonce = UUID.randomUUID().toString()
                val txnId = "FP-${UUID.randomUUID()}"
                val idempotencyKey = MessageDigest.getInstance("SHA-256")
                    .digest("${sender.upiId}|$targetUpi|$amountValue|$nonce".toByteArray())
                    .joinToString("") { "%02x".format(it) }

                if (!hasInternetConnection) {
                    if (!offlineProvider.isAuthorizedIntegrationAvailable) {
                        _paymentResult.value = PaymentResult.Failed(
                            "Offline Payment Unavailable: No authorized UPI Lite X or sponsor-bank PSP integration is active on this device."
                        )
                        return@launch
                    }
                    val outcome = offlineProvider.executeAuthorizedOfflineTransfer(
                        OfflineTransferRequest(
                            txnId = txnId,
                            idempotencyKey = idempotencyKey,
                            senderUpi = sender.upiId,
                            receiverUpi = targetUpi,
                            receiverName = targetName,
                            amount = amountValue,
                            nonce = nonce,
                            timestamp = timestamp,
                            deviceId = android.os.Build.MODEL ?: "AndroidDevice"
                        )
                    )
                    when (outcome) {
                        is OfflineTransferOutcome.Unavailable -> {
                            _paymentResult.value = PaymentResult.Failed(outcome.reason)
                        }
                        is OfflineTransferOutcome.Rejected -> {
                            _paymentResult.value = PaymentResult.Failed(outcome.reason)
                        }
                        is OfflineTransferOutcome.Recorded -> {
                            val offlineTxn = TransactionEntity(
                                txnId = txnId,
                                senderUpi = sender.upiId,
                                senderName = sender.name,
                                receiverUpi = targetUpi,
                                receiverName = targetName,
                                amount = amountValue,
                                timestamp = timestamp,
                                status = PaymentStatus.OFFLINE_TRANSACTION_RECORDED.code,
                                mode = "OFFLINE_NFC",
                                token = nonce,
                                paymentMethod = offlineProvider.providerName,
                                note = _note.value.trim().ifBlank { "FlowPay Offline NFC" },
                                idempotencyKey = idempotencyKey,
                                nonce = nonce,
                                providerRef = outcome.providerRef,
                                receiptSignature = outcome.receiptSignature
                            )
                            transactionDao.insertTransaction(offlineTxn)
                            _paymentResult.value = PaymentResult.PendingOffline(offlineTxn)
                        }
                    }
                    return@launch
                }

                val paymentNote = _note.value.trim().ifBlank { "FlowPay payment" }
                val upiUri = Uri.Builder()
                    .scheme("upi")
                    .authority("pay")
                    .appendQueryParameter("pa", targetUpi)
                    .appendQueryParameter("pn", targetName)
                    .appendQueryParameter("am", amount.toPlainString())
                    .appendQueryParameter("cu", "INR")
                    .appendQueryParameter("tr", txnId)
                    .appendQueryParameter("tn", paymentNote.take(80))
                    .build()
                    .toString()
                val transaction = TransactionEntity(
                    txnId = txnId,
                    senderUpi = sender.upiId,
                    senderName = sender.name,
                    receiverUpi = targetUpi,
                    receiverName = targetName,
                    amount = amountValue,
                    timestamp = timestamp,
                    status = PaymentStatus.PAYMENT_REQUEST.code,
                    mode = "ONLINE",
                    token = txnId,
                    paymentMethod = "External UPI app",
                    note = paymentNote,
                    idempotencyKey = idempotencyKey,
                    nonce = nonce
                )
                transactionDao.insertTransaction(transaction)
                _paymentResult.value = PaymentResult.OnlinePaymentReady(transaction, upiUri)

            } catch (e: Exception) {
                _paymentResult.value = PaymentResult.Failed("Payment could not be started. Please try again.")
            } finally {
                _isProcessing.value = false
            }
        }
    }

    fun resetState() {
        _paymentResult.value = PaymentResult.Idle
        _amount.value = ""
        _recipientUpi.value = ""
        _recipientName.value = ""
    }

    fun setPaymentLaunchError() {
        _paymentResult.value = PaymentResult.Failed(
            "No UPI app is available on this device. Install or update a UPI app, then try again."
        )
    }
}
