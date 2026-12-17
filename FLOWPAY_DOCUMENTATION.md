# FlowPay — Complete Application & Technical Documentation

**Version:** 2.0  
**Theme:** Offline-First Digital Payments (`#123B70` Blue & `#FFFFFF` White)  
**Platforms:** Flask + Supabase PWA Web Application & Native Android (Kotlin / Jetpack Compose / Room)

---

## 1. Application Overview & Architecture

FlowPay is an **offline-first digital payment platform** designed to support digital payments in areas with unreliable internet connectivity while keeping online UPI payments available when connected.

### Technology Stack
- **Web PWA Backend (`app.py`, `flowpay_services.py`, `flowpay_ai.py`)**: Python 3.13, Flask 3, Jinja2, Supabase Auth, Supabase PostgREST, Service Worker (`static/service-worker.js`).
- **Database (`supabase/schema.sql`)**: PostgreSQL with Row Level Security (RLS), `SECURITY DEFINER` RPCs, and atomic row locking (`FOR UPDATE`).
- **Native Android Client (`app/`)**: Kotlin, Jetpack Compose, Material 3, Room (`FlowPayDatabase` v2), Android Keystore, `EncryptedSharedPreferences`, NFC (`NfcAdapter`, `HostApduService`), CameraX + ML Kit Barcode Scanning.

---

## 2. All Application Options & Features

### Core Payment & Transfer Options
1. **Scan & Pay (`/pay`, `ScanQrScreen.kt`)**: Scans UPI QR codes (`upi://pay?...`) or FlowPay QR codes, pre-fills recipient & amount, and launches installed UPI apps with status kept as `Payment Request` (`Awaiting Confirmation`).
2. **Tap to Pay (`/tap-to-pay`, `NfcTapToTransferManager.kt`, `FlowPayHceService.kt`)**:
   - **Web**: Uses Web NFC (`NDEFReader`) where supported plus active nearby radar (`/api/offline/beacon`), **Verify to Send** (Fingerprint / 4-digit App PIN), AI Fraud Check, and the **FlowPay Sonar** transfer animation.
   - **Android**: Uses Host Card Emulation (`FlowPayHceService`, AID `F0464C4F57504159`) and ISO-DEP / NDEF exchange gated by `OfflinePaymentProvider`.
3. **Send & Receive Money (`/pay`, `/wallet`, `ReceiveMoneyScreen.kt`)**: Direct UPI handoff, copy/share UPI ID, and live receiver celebration overlay (`#flowpay-received-overlay`) when credited.
4. **Recharge & Bills (`/bills`)**: Mobile recharge, DTH, Electricity, Water, Gas, Broadband, Credit Card, and FASTag bill payments.
5. **Payment History (`/history`)**: Shows both **Sent (`- ₹`)** and **Received (`+ ₹`)** transactions with search, date/amount/status filters, CSV export, and printable PDF view.

### Offline-First & Safety Tools
6. **Nearby Devices (`/nearby`, `NearbyDiscoveryManager.kt`)**: Active proximity discovery and verified nearby contacts.
7. **Emergency Pay (`/emergency`)**: One-tap priority access to locked trusted family/emergency contacts (`is_emergency_trusted`).
8. **Group Pay (`/groups`)**: Create and track split group payment requests.
9. **Reconcile (`/reconcile`, `OfflineSyncManager.kt`)**: Syncs and tracks pending offline records when connectivity returns.
10. **Merchant Hub (`/merchant`)**: Merchant account setup, payment request QR/URI generation, and merchant records.
11. **User Guidelines & Flowchart (`/guide`)**: Visual step-by-step flowchart of online/offline routing, limits, and sync.
12. **App Settings (`/settings`) & Security/Support (`/support`)**: Offline limit customization, alert preferences, Device Trust registration, Tamper Check, and authorized provider status.
13. **Local Language Assistant**: Supports **English (`en`)**, **Hindi (`hi`)**, **Telugu (`te`)**, and **Tamil (`ta`)**.

### FlowPay AI Suite (`flowpay_ai.py`)
14. **AI Voice Payment Assistant (`/ai/voice`)**: Parses spoken payment/recharge commands into a confirmation draft.
15. **AI Fraud Detection (`/ai/fraud`)**: Scores transfers (`low` / `medium` / `high`) using recipient trust, amount anomalies (>3x average), and transfer velocity.
16. **AI Smart Expense Tracker (`/ai/expenses`)**: Categorizes real transactions (`Recharge & Bills`, `Food & Dining`, `Transport`, `Transfers & UPI`) with visual breakdowns.
17. **FlowPay AI Chatbot (`/ai/chat`)**: Answers questions about wallet balance, expenses, offline readiness, and fraud safety.
18. **AI Smart Offline Assistant (`/ai/offline`)**: Computes an offline readiness score (`0–100`) and advises on top-ups and pending syncs.

---

## 3. Proximity & Communication Techniques

| Platform | Technique | Range & Behavior |
| :--- | :--- | :--- |
| **Android APK** | **NFC (`IsoDep` / `NDEF` / `HostApduService`)** | `< 4 cm` physical tap; HCE works even when UI is closed (screen unlocked). |
| **Android APK** | **Google Nearby Connections API** | `1–10 m` using BLE + Wi-Fi Direct + Ultrasonic audio with zero internet. |
| **Web PWA** | **Web NFC (`NDEFReader`)** | Works on Android Chrome over `https://` for tap read/write. |
| **Web PWA** | **Ephemeral Presence Beacons (`tap_beacons`)** | 35-second TTL heartbeat (`15s` refresh, cleared on logout) so only currently open devices appear. |

---

## 4. Security Architecture

1. **6-State Payment Lifecycle (`PaymentStatus.kt`, `flowpay_services.py`)**:
   - `Payment Request` → `Offline Transaction Recorded` → `Pending Reconciliation` → `Pending Settlement` → `Provider-Confirmed Successful` / `Failed Transaction`.
   - FlowPay **never** marks an online UPI transfer successful merely because an external UPI app opened.
2. **Anti-Duplicate Payment Shield**:
   - Deterministic `idempotency_key = SHA-256(user_id | recipient_upi | amount | nonce)` enforced by a unique Postgres index (`transactions_user_idempotency_idx`) and a 20-second Room duplicate window (`findRecentDuplicate`).
3. **Recipient Identity Lock**:
   - Computes `identity_lock_hash` over recipient name and UPI ID (`saved_recipients`) to prevent spoofing.
4. **Dynamic Offline Spending Limits (`DynamicLimitManager.kt`, `offline_limits`)**:
   - Default caps: **₹500** per transaction, **₹2,000** daily, **₹5,000** cumulative offline exposure.
5. **Device Trust & Tamper Detection (`TamperDetectionEngine.kt`, `trusted_devices`, `security_audit_logs`)**:
   - Checks for root binaries (`su`), `test-keys` builds, attached debuggers, and emulator environments; flags compromised devices in audit logs.
6. **Android APK Hardening**:
   - `FLAG_SECURE` blocks screenshots, screen recording, and tapjacking overlays (`MainActivity.kt`).
   - `network_security_config.xml` sets `cleartextTrafficPermitted="false"` (HTTPS only).
   - `EncryptedTokenVault` (`EncryptedSharedPreferences` + AES256-GCM `MasterKey`) protects local secrets (`SecurityHardening.kt`).
   - Release builds enable R8/ProGuard (`isMinifyEnabled = true`, `isShrinkResources = true`) and `android:allowBackup="false"`.
7. **Web Security Headers**:
   - `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: strict-origin-when-cross-origin`, HttpOnly/SameSite session cookies, and Supabase RLS on every table.
8. **Zero UPI PIN Storage**: FlowPay never asks for or stores a user's bank UPI PIN.

---

## 5. How Offline Transactions & Synchronization Work in Real Life

### A. Real-World Authorized Infrastructure (NPCI UPI Lite X)
In production banking (such as **NPCI UPI Lite X** in India), genuine offline money transfers require:
1. **Sponsor Bank / PSP Onboarding**: Integration with an NPCI-certified Payment Service Provider (PSP) / TPAP and NPCI Common Library (CL) SDK.
2. **Pre-Provisioned On-Device Wallet**: While online, the user loads funds from their bank account into a hardware-secured on-device wallet stored in a **Trusted Execution Environment (TEE)** or **Secure Element (SE)** — preventing a modified phone from fabricating money.
3. **Offline Cryptographic Exchange**: Sender and receiver exchange signed APDU/NDEF payloads over NFC using hardware-attested keys and monotonic counters (preventing replay/double-spending).
4. **Online Reconciliation & Settlement**: When either device regains internet connectivity, the PSP backend verifies signatures, checks monotonic counters against double-spend, settles funds between sponsor banks, and updates the status to **Provider-Confirmed Successful**.

### B. FlowPay's Synchronization Lifecycle
1. **Offline Recording**: Transactions created offline are stored locally (`Room` on Android, `localStorage` queue on Web) with a unique `idempotency_key`, `nonce`, and timestamp (`Offline Transaction Recorded`).
2. **Reconnection Detection**: `ConnectivityManager.NetworkCallback` (Android) and `window.addEventListener('online', ...)` (Web) detect validated internet return automatically.
3. **Idempotent Sync**: Queued records are submitted to `/api/offline/sync` / `submit_offline_demo_request` or `OfflineSyncManager`. Duplicate submissions with the same reference are safely ignored without double-debiting.
4. **Atomic Ledger Update**: Supabase RPCs (`respond_offline_demo_request`, `instant_tap_demo_transfer`, `process_demo_bill_payment`) lock rows in deterministic order (`FOR UPDATE`), verify available balances, and update sender/receiver balances atomically.
5. **Production Gate (`OfflinePaymentProvider`)**: Genuine bank money transfers remain disabled (`Offline Payment Unavailable`) unless an authorized UPI Lite X / PSP SDK is configured, ensuring FlowPay never misrepresents demo balances as real bank money.
