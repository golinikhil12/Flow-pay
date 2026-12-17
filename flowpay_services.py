"""Modular core services for FlowPay: payment status lifecycle, authorized offline
provider gating, anti-duplicate shield, digital receipts, limits, and i18n.
"""

import hashlib
import hmac
import os
import re
from datetime import datetime, timezone
from decimal import Decimal

UPI_PATTERN = re.compile(r"^[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}$")

PAYMENT_STATUS_LABELS = {
    "initiated": "Payment Request",
    "payment_request": "Payment Request",
    "offline_recorded": "Offline Transaction Recorded",
    "pending_reconciliation": "Pending Reconciliation",
    "pending_settlement": "Pending Settlement",
    "provider_confirmed": "Provider-Confirmed Successful",
    "settled": "Provider-Confirmed Successful",
    "failed": "Failed Transaction",
}

SUPPORTED_LANGUAGES = ("en", "hi", "te", "ta")

TRANSLATIONS = {
    "en": {
        "app_tagline": "Offline-first digital payments",
        "mode_online": "Payment Mode: Online UPI",
        "mode_offline_ready": "Payment Mode: Offline NFC Payment",
        "mode_offline_unavailable": "Offline Payment Unavailable",
        "scan_and_pay": "Scan & Pay",
        "tap_to_pay": "Tap to Pay",
        "voice_to_pay": "Voice-to-Pay",
        "emergency_pay": "Emergency Pay",
        "group_pay": "Group Pay",
        "merchant_hub": "Merchant Hub",
        "awaiting_confirmation": "Awaiting Confirmation",
        "offline_unavailable_desc": "No authorized offline payment integration (such as UPI Lite X) is provisioned. Online UPI remains available when connected.",
    },
    "hi": {
        "app_tagline": "ऑफ़लाइन-प्रथम डिजिटल भुगतान",
        "mode_online": "भुगतान मोड: ऑनलाइन UPI",
        "mode_offline_ready": "भुगतान मोड: ऑफ़लाइन NFC भुगतान",
        "mode_offline_unavailable": "ऑफ़लाइन भुगतान अनुपलब्ध",
        "scan_and_pay": "स्कैन और भुगतान करें",
        "tap_to_pay": "टैप टू पे",
        "voice_to_pay": "आवाज़ से भुगतान",
        "emergency_pay": "आपातकालीन भुगतान",
        "group_pay": "समूह भुगतान",
        "merchant_hub": "व्यापारी डैशबोर्ड",
        "awaiting_confirmation": "पुष्टि की प्रतीक्षा में",
        "offline_unavailable_desc": "कोई अधिकृत ऑफ़लाइन भुगतान एकीकरण (जैसे UPI Lite X) उपलब्ध नहीं है। इंटरनेट होने पर ऑनलाइन UPI उपलब्ध है।",
    },
    "te": {
        "app_tagline": "ఆఫ్‌లైన్-మొదటి డిజిటల్ చెల్లింపులు",
        "mode_online": "చెల్లింపు మోడ్: ఆన్‌లైన్ UPI",
        "mode_offline_ready": "చెల్లింపు మోడ్: ఆఫ్‌లైన్ NFC చెల్లింపు",
        "mode_offline_unavailable": "ఆఫ్‌లైన్ చెల్లింపు అందుబాటులో లేదు",
        "scan_and_pay": "స్కాన్ & పే",
        "tap_to_pay": "ట్యాప్ టు పే",
        "voice_to_pay": "వాయిస్-టు-పే",
        "emergency_pay": "అత్యవసర చెల్లింపు",
        "group_pay": "గ్రూప్ చెల్లింపు",
        "merchant_hub": "వ్యాపారి డాష్‌బోర్డ్",
        "awaiting_confirmation": "నిర్ధారణ కోసం వేచి ఉంది",
        "offline_unavailable_desc": "అధికారిక ఆఫ్‌లైన్ చెల్లింపు ఇంటిగ్రేషన్ (UPI Lite X వంటివి) అందుబాటులో లేదు. ఇంటర్నెట్ ఉన్నప్పుడు ఆన్‌లైన్ UPI అందుబాటులో ఉంటుంది.",
    },
    "ta": {
        "app_tagline": "ஆஃப்லைன்-முதல் டிஜிட்டல் கட்டணங்கள்",
        "mode_online": "கட்டண முறை: ஆன்லைன் UPI",
        "mode_offline_ready": "கட்டண முறை: ஆஃப்லைன் NFC கட்டணம்",
        "mode_offline_unavailable": "ஆஃப்லைன் கட்டணம் கிடைக்கவில்லை",
        "scan_and_pay": "ஸ்கேன் & பே",
        "tap_to_pay": "டேப் டு பே",
        "voice_to_pay": "குரல் மூலம் கட்டணம்",
        "emergency_pay": "அவசர கட்டணம்",
        "group_pay": "குழு கட்டணம்",
        "merchant_hub": "வணிகர் டாஷ்போர்டு",
        "awaiting_confirmation": "உறுதிப்படுத்தலுக்காக காத்திருக்கிறது",
        "offline_unavailable_desc": "அங்கீகரிக்கப்பட்ட ஆஃப்லைன் கட்டண ஒருங்கிணைப்பு (UPI Lite X போன்றவை) இல்லை. இணையம் உள்ளபோது ஆன்லைன் UPI கிடைக்கும்.",
    },
}


def get_offline_provider_status():
    """Return authorized offline payment integration status without inventing credentials."""
    provider_enabled = os.environ.get("FLOWPAY_AUTHORIZED_OFFLINE_PROVIDER", "").strip().lower() == "enabled"
    provider_name = os.environ.get("FLOWPAY_OFFLINE_PROVIDER_NAME", "UPI Lite X (Not Provisioned)").strip()
    return {
        "available": provider_enabled,
        "provider_name": provider_name if provider_enabled else "None (Authorized PSP/Bank Integration Required)",
        "mode_label": "Offline NFC Payment" if provider_enabled else "Offline Payment Unavailable",
        "requirements": {
            "bank_or_psp_partnership": "NPCI-certified Sponsor Bank / TPAP onboarding required",
            "protocol": "UPI Lite X / Certified Offline NFC Protocol",
            "device_hardware": "Android NFC with HCE / Secure Element or TEE",
            "provisioning": "Pre-provisioned on-device offline funds from linked bank",
            "security": "Hardware key attestation, replay protection, and online reconciliation",
        },
    }


def status_label(status_code: str) -> str:
    return PAYMENT_STATUS_LABELS.get((status_code or "").lower(), "Payment Request")


def compute_idempotency_key(user_id: str, recipient_upi: str, amount: Decimal, nonce: str) -> str:
    raw = f"{user_id}|{recipient_upi.lower()}|{amount:.2f}|{nonce}".encode("utf-8")
    return hashlib.sha256(raw).hexdigest()


def compute_identity_lock_hash(recipient_name: str, recipient_upi: str) -> str:
    raw = f"{recipient_name.strip().lower()}|{recipient_upi.strip().lower()}".encode("utf-8")
    return hashlib.sha256(raw).hexdigest()[:24]


def generate_receipt_hash(txn_id: str, sender_upi: str, recipient_upi: str, amount: str, status: str, secret: str) -> str:
    payload = f"{txn_id}|{sender_upi.lower()}|{recipient_upi.lower()}|{amount}|{status}".encode("utf-8")
    return hmac.new(secret.encode("utf-8"), payload, hashlib.sha256).hexdigest()


def validate_offline_limits(amount: Decimal, per_txn_limit: Decimal, daily_used: Decimal, daily_limit: Decimal):
    if amount > per_txn_limit:
        return False, f"Amount exceeds per-transaction offline limit of ₹{per_txn_limit:.2f}."
    if daily_used + amount > daily_limit:
        return False, f"Amount exceeds daily offline limit of ₹{daily_limit:.2f}."
    return True, "Within authorized offline limits."


def get_translations(lang: str) -> dict:
    code = (lang or "en").lower()
    if code not in TRANSLATIONS:
        code = "en"
    return {"language": code, "strings": TRANSLATIONS[code]}


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat()
