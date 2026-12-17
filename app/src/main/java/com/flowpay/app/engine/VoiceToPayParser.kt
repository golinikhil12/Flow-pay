package com.flowpay.app.engine

data class VoicePaymentDraft(
    val amount: String,
    val recipientQuery: String,
    val rawTranscript: String
)

/**
 * Parses spoken payment instructions into a draft that MUST be confirmed by the user.
 */
object VoiceToPayParser {
    private val amountRegex = Regex("""(\d+(?:\.\d{1,2})?)""")
    private val upiRegex = Regex("""([A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,})""")

    fun parse(transcript: String): VoicePaymentDraft? {
        val cleaned = transcript.trim()
        if (cleaned.isEmpty()) return null
        val amount = amountRegex.find(cleaned)?.groupValues?.get(1) ?: ""
        val upi = upiRegex.find(cleaned)?.groupValues?.get(1)
        val recipient = upi ?: cleaned
            .replace(amountRegex, "")
            .replace(Regex("""\b(pay|send|transfer|rupees|rs|inr|to|భారత|చెల్లించు|भेजें|भुगतान|அனுப்பு)\b""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (amount.isEmpty() && recipient.isEmpty()) return null
        return VoicePaymentDraft(amount = amount, recipientQuery = recipient, rawTranscript = cleaned)
    }
}
