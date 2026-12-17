package com.flowpay.app.engine

enum class FlowPayLanguage(val code: String, val nativeLabel: String) {
    ENGLISH("en", "English"),
    HINDI("hi", "हिन्दी"),
    TELUGU("te", "తెలుగు"),
    TAMIL("ta", "தமிழ்")
}

object LocalizationManager {
    private val strings = mapOf(
        FlowPayLanguage.ENGLISH to mapOf(
            "mode_online" to "Payment Mode: Online UPI",
            "mode_offline" to "Payment Mode: Offline NFC Payment",
            "mode_offline_unavail" to "Offline Payment Unavailable",
            "scan_pay" to "Scan & Pay",
            "tap_pay" to "Tap to Pay",
            "voice_pay" to "Voice-to-Pay",
            "emergency_pay" to "Emergency Mode",
            "group_pay" to "Group Payments",
            "merchant_hub" to "Merchant Dashboard"
        ),
        FlowPayLanguage.HINDI to mapOf(
            "mode_online" to "भुगतान मोड: ऑनलाइन UPI",
            "mode_offline" to "भुगतान मोड: ऑफ़लाइन NFC भुगतान",
            "mode_offline_unavail" to "ऑफ़लाइन भुगतान अनुपलब्ध",
            "scan_pay" to "स्कैन और भुगतान",
            "tap_pay" to "टैप टू पे",
            "voice_pay" to "आवाज़ से भुगतान",
            "emergency_pay" to "आपातकालीन मोड",
            "group_pay" to "समूह भुगतान",
            "merchant_hub" to "व्यापारी डैशबोर्ड"
        ),
        FlowPayLanguage.TELUGU to mapOf(
            "mode_online" to "చెల్లింపు మోడ్: ఆన్‌లైన్ UPI",
            "mode_offline" to "చెల్లింపు మోడ్: ఆఫ్‌లైన్ NFC చెల్లింపు",
            "mode_offline_unavail" to "ఆఫ్‌లైన్ చెల్లింపు అందుబాటులో లేదు",
            "scan_pay" to "స్కాన్ & పే",
            "tap_pay" to "ట్యాప్ టు పే",
            "voice_pay" to "వాయిస్-టు-పే",
            "emergency_pay" to "అత్యవసర మోడ్",
            "group_pay" to "గ్రూప్ చెల్లింపులు",
            "merchant_hub" to "వ్యాపారి డాష్‌బోర్డ్"
        ),
        FlowPayLanguage.TAMIL to mapOf(
            "mode_online" to "கட்டண முறை: ஆன்லைன் UPI",
            "mode_offline" to "கட்டண முறை: ஆஃப்லைன் NFC கட்டணம்",
            "mode_offline_unavail" to "ஆஃப்லைன் கட்டணம் கிடைக்கவில்லை",
            "scan_pay" to "ஸ்கேன் & பே",
            "tap_pay" to "டேப் டு பே",
            "voice_pay" to "குரல் கட்டணம்",
            "emergency_pay" to "அவசர முறை",
            "group_pay" to "குழு கட்டணங்கள்",
            "merchant_hub" to "வணிகர் டாஷ்போர்டு"
        )
    )

    fun text(language: FlowPayLanguage, key: String): String {
        return strings[language]?.get(key) ?: strings[FlowPayLanguage.ENGLISH]?.get(key) ?: key
    }
}
