package com.flowpay.app.engine

/**
 * Canonical 6-state payment lifecycle for FlowPay.
 * Never marks a transaction as Provider-Confirmed Successful without trusted provider confirmation.
 */
enum class PaymentStatus(val code: String, val label: String) {
    PAYMENT_REQUEST("PAYMENT_REQUEST", "Payment Request"),
    OFFLINE_TRANSACTION_RECORDED("OFFLINE_TRANSACTION_RECORDED", "Offline Transaction Recorded"),
    PENDING_RECONCILIATION("PENDING_RECONCILIATION", "Pending Reconciliation"),
    PENDING_SETTLEMENT("PENDING_SETTLEMENT", "Pending Settlement"),
    PROVIDER_CONFIRMED_SUCCESSFUL("PROVIDER_CONFIRMED_SUCCESSFUL", "Provider-Confirmed Successful"),
    FAILED_TRANSACTION("FAILED_TRANSACTION", "Failed Transaction");

    companion object {
        fun fromCode(raw: String?): PaymentStatus = when (raw?.uppercase()) {
            "PAYMENT_REQUEST", "INITIATED", "AWAITING_CONFIRMATION" -> PAYMENT_REQUEST
            "OFFLINE_TRANSACTION_RECORDED", "OFFLINE_PENDING", "OFFLINE_RECORDED" -> OFFLINE_TRANSACTION_RECORDED
            "PENDING_RECONCILIATION", "AWAITING_RECONCILIATION" -> PENDING_RECONCILIATION
            "PENDING_SETTLEMENT" -> PENDING_SETTLEMENT
            "PROVIDER_CONFIRMED_SUCCESSFUL", "PROVIDER_CONFIRMED", "SETTLED", "DEMO_SUCCESS" -> PROVIDER_CONFIRMED_SUCCESSFUL
            "FAILED_TRANSACTION", "FAILED", "REJECTED", "CONFLICT" -> FAILED_TRANSACTION
            else -> PAYMENT_REQUEST
        }
    }
}
