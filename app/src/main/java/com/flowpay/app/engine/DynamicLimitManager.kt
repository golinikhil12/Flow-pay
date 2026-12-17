package com.flowpay.app.engine

data class OfflineLimitPolicy(
    val perTxnLimit: Double = 500.0,
    val cumulativeOfflineLimit: Double = 2000.0
)

data class LimitCheckOutcome(
    val allowed: Boolean,
    val remainingCumulative: Double,
    val reason: String
)

/**
 * Enforces Dynamic Offline Spending Limits according to authorized protocol rules.
 */
class DynamicLimitManager(
    private val policy: OfflineLimitPolicy = OfflineLimitPolicy()
) {
    fun check(amount: Double, currentlyReserved: Double): LimitCheckOutcome {
        val remaining = (policy.cumulativeOfflineLimit - currentlyReserved).coerceAtLeast(0.0)
        if (amount <= 0.0) {
            return LimitCheckOutcome(false, remaining, "Enter an amount greater than ₹0.")
        }
        if (amount > policy.perTxnLimit) {
            return LimitCheckOutcome(
                false,
                remaining,
                "Amount exceeds per-transaction offline limit of ₹${"%.0f".format(policy.perTxnLimit)}."
            )
        }
        if (currentlyReserved + amount > policy.cumulativeOfflineLimit) {
            return LimitCheckOutcome(
                false,
                remaining,
                "Amount exceeds remaining offline allowance (₹${"%.2f".format(remaining)} left)."
            )
        }
        return LimitCheckOutcome(true, remaining - amount, "Within offline spending limits.")
    }
}
