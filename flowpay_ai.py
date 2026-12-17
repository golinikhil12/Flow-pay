"""Local & offline-capable AI modules for FlowPay:
1. AI Voice Payment Assistant
2. AI Fraud Detection
3. AI Smart Expense Tracker
4. FlowPay AI Chatbot
5. AI Smart Offline Assistant
"""

import re
from collections import defaultdict
from decimal import Decimal

CATEGORY_KEYWORDS = {
    "Recharge & Bills": ("recharge", "dth", "electricity", "water", "gas", "broadband", "fastag", "credit card", "bill"),
    "Food & Dining": ("food", "lunch", "dinner", "coffee", "tea", "cafe", "hotel", "kirana", "grocery", "snack"),
    "Transport": ("cab", "auto", "uber", "ola", "bus", "train", "metro", "petrol", "fuel", "ticket"),
    "Tap to Pay": ("tap", "nfc", "airdrop", "offline"),
}


def parse_voice_intent(transcript: str) -> dict:
    """Parse spoken payment command into structured draft requiring user confirmation."""
    text = (transcript or "").strip()
    if not text:
        return {"understood": False, "message": "No speech captured."}

    amt_match = re.search(r"(\d+(?:\.\d{1,2})?)", text)
    upi_match = re.search(r"([A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,})", text)
    amount = amt_match.group(1) if amt_match else ""
    upi = upi_match.group(1) if upi_match else ""

    cleaned = re.sub(r"\d+(?:\.\d{1,2})?", "", text)
    if upi:
        cleaned = cleaned.replace(upi, "")
    cleaned = re.sub(
        r"\b(pay|send|transfer|rupees|rs|inr|to|for|please|flowpay|recharge|bill)\b",
        "",
        cleaned,
        flags=re.IGNORECASE,
    ).strip(" ,.-")

    intent = "recharge" if any(k in text.lower() for k in ("recharge", "bill", "electricity", "dth")) else "transfer"
    return {
        "understood": bool(amount or upi or cleaned),
        "intent": intent,
        "amount": amount,
        "recipient_upi": upi,
        "recipient_name": cleaned.title() if cleaned else (upi.split("@")[0].title() if upi else ""),
        "raw_transcript": text,
    }


def analyze_payment_risk(
    amount: Decimal,
    recipient_upi: str,
    recent_transactions: list,
    is_trusted_recipient: bool = False,
) -> dict:
    """Score payment risk using amount anomalies, velocity, and recipient trust."""
    score = 10
    reasons = []

    if not is_trusted_recipient:
        score += 20
        reasons.append("Recipient is not in your locked/trusted contacts yet.")

    if amount >= Decimal("5000"):
        score += 30
        reasons.append("High-value transfer (₹5,000+): verify recipient name carefully.")
    elif amount >= Decimal("2000"):
        score += 15
        reasons.append("Above-average offline/quick transfer amount.")

    same_recipient_count = sum(
        1 for tx in recent_transactions
        if str(tx.get("recipient_upi", "")).lower() == recipient_upi.lower()
    )
    if same_recipient_count >= 3:
        score += 20
        reasons.append("Multiple recent payments to this same UPI ID.")

    amounts = []
    for tx in recent_transactions:
        try:
            amounts.append(Decimal(str(tx.get("amount", 0))))
        except Exception:
            pass
    if amounts:
        avg = sum(amounts) / len(amounts)
        if avg > 0 and amount > avg * Decimal("3"):
            score += 20
            reasons.append(f"Amount is over 3x your recent average (₹{avg:.2f}).")

    score = min(score, 98)
    if score >= 60:
        level = "high"
        advice = "High Risk Alert: Double-check the recipient's identity lock before confirming."
    elif score >= 35:
        level = "medium"
        advice = "Moderate Caution: Verify name and amount in your confirmation step."
    else:
        level = "low"
        advice = "Low Risk: Looks consistent with your normal FlowPay activity."

    if not reasons:
        reasons.append("No suspicious anomalies detected.")

    return {
        "risk_score": score,
        "risk_level": level,
        "advice": advice,
        "reasons": reasons,
    }


def summarize_expenses(transactions: list) -> dict:
    """Categorize and summarize real transaction records."""
    totals = defaultdict(Decimal)
    count = 0
    grand_total = Decimal("0.00")

    for tx in transactions:
        try:
            amt = Decimal(str(tx.get("amount", 0)))
        except Exception:
            continue
        if amt <= 0:
            continue
        count += 1
        grand_total += amt
        text = f"{tx.get('recipient_name', '')} {tx.get('note', '')} {tx.get('mode', '')}".lower()
        matched = "Transfers & UPI"
        for cat, keywords in CATEGORY_KEYWORDS.items():
            if any(k in text for k in keywords):
                matched = cat
                break
        totals[matched] += amt

    breakdown = []
    for cat, amt in sorted(totals.items(), key=lambda x: x[1], reverse=True):
        pct = float((amt / grand_total) * 100) if grand_total > 0 else 0.0
        breakdown.append({
            "category": cat,
            "amount": float(round(amt, 2)),
            "percent": round(pct, 1),
        })

    top_cat = breakdown[0]["category"] if breakdown else "None yet"
    insight = (
        f"Your top spending category is {top_cat} across {count} transaction(s)."
        if count
        else "No transactions recorded yet. Make a payment or recharge to see smart insights."
    )
    return {
        "total_spent": float(round(grand_total, 2)),
        "transaction_count": count,
        "top_category": top_cat,
        "breakdown": breakdown,
        "insight": insight,
    }


def offline_readiness_advice(wallet_balance: float, pending_count: int, is_online: bool = True) -> dict:
    """Provide smart offline readiness, limit, and reconciliation guidance."""
    tips = []
    if wallet_balance < 500:
        tips.append("Your wallet balance is below ₹500. Add funds while online so offline/Tap-to-Pay transfers don't fail.")
    else:
        tips.append(f"Wallet ready: ₹{wallet_balance:,.2f} available for quick Tap-to-Pay transfers.")

    if pending_count > 0:
        tips.append(f"You have {pending_count} pending record(s). Open Reconcile when connected to sync status.")
    else:
        tips.append("All transactions are synced with zero pending reconciliation items.")

    tips.append("Dynamic offline safety limits: ₹500 per transaction · ₹2,000 daily · ₹5,000 cumulative.")
    return {
        "readiness_score": 95 if wallet_balance >= 500 and pending_count == 0 else 72,
        "status": "Ready for Offline & Tap-to-Pay" if wallet_balance >= 500 else "Top-Up Recommended",
        "tips": tips,
    }


def answer_flowpay_chat(message: str, wallet_balance: float, transactions: list, pending_count: int) -> str:
    """Local intelligent FlowPay AI Chatbot."""
    q = (message or "").strip().lower()
    if not q:
        return "Ask me about your balance, expenses, fraud safety, Tap to Pay, or offline status!"

    if any(w in q for w in ("balance", "wallet", "money", "how much")):
        return f"Your current FlowPay wallet balance is ₹{wallet_balance:,.2f}."

    if any(w in q for w in ("spend", "expense", "summary", "tracker", "report", "category")):
        summary = summarize_expenses(transactions)
        return (
            f"You have {summary['transaction_count']} recorded transaction(s) totaling ₹{summary['total_spent']:,.2f}. "
            f"Top category: {summary['top_category']}."
        )

    if any(w in q for w in ("fraud", "safe", "scam", "risk", "security", "pin")):
        return (
            "FlowPay protects you with AI Fraud Detection, Recipient Identity Lock, Anti-Duplicate Payment Shield, "
            "and never stores your bank UPI PIN."
        )

    if any(w in q for w in ("offline", "reconcile", "sync", "tap", "nfc", "airdrop")):
        advice = offline_readiness_advice(wallet_balance, pending_count)
        return f"{advice['status']} (Score: {advice['readiness_score']}/100). {advice['tips'][0]} {advice['tips'][1]}"

    if any(w in q for w in ("voice", "speak", "mic")):
        return "Tap the Voice-to-Pay button on Home or AI Hub and say e.g. 'Pay 150 to rahul@flowpay'. FlowPay will always ask you to confirm before sending."

    return (
        f"I can help with your FlowPay account (Balance: ₹{wallet_balance:,.2f}, Pending sync: {pending_count}). "
        "Try asking: 'Show my expense summary', 'Am I ready for offline payments?', or 'How does fraud detection work?'"
    )
