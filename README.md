# FlowPay

FlowPay is an offline-first payment **demo**, with a native Android application in `app/` (Kotlin, Jetpack Compose, Material 3, and Room) and a separate Flask/Supabase web experience. The Android app uses a local simulated ledger and sample accounts. It does not move bank money or connect to a payment provider. The web app has authenticated payment-request history and an untrusted offline request queue; its setup is described below.

## Android demo

The Android project is Kotlin/Compose rather than Flutter. Flutter and Dart were not available in the inspected environment, so the existing Android Studio project is the implemented mobile client. Install Android Studio with Android SDK Platform 34, JDK 17, and Gradle support, open this folder, and run the `app` configuration on an emulator or Android device. The app requests camera permission when the QR scanner is opened; it decodes QR codes on-device. Receive Money creates a FlowPay-specific demo QR. The demo QR can identify only a registered local FlowPay demo user; ordinary UPI QR data remains an online provider request and is never accepted as proof of an offline payment.

Sample sign-in uses the visible **DEMO PIN 1234**. Sample balances and all local ledger entries are fictional. Online demo transfers are marked **DEMO SUCCESS** and update only the local sample ledger. Offline demo payments reserve the sender's sample balance and enforce a cumulative ₹5,000 outstanding allowance. Reconnection moves a queued request to **AWAITING RECONCILIATION**; it does not credit a receiver or claim settlement. NFC/Bluetooth exchange, trusted merchant/device enrollment, provider reconciliation, backend sync from Android, and real UPI, bank, recharge, or bill-payment integrations are not implemented. The signature key is device-local and its public key is self-supplied in the demo payload, so it is not a trusted payment credential and cannot prevent a modified device from double spending. Do not use this prototype for real payments.

The mobile client currently stores sample profiles and transactions in Room. Reset Demo Data restores the sample data. No production wallet or real bank credentials are stored.

## Web demo

The Flask web app uses Supabase Auth and Supabase Postgres for real user accounts and per-user payment-request history. It does not seed users or transactions and has no demo credentials. A clearly labeled sample amount on its wallet screen is not stored, spendable, or connected to a bank.

## Configure Supabase

1. Create a Supabase project.
2. Copy `.env.example` to `.env`. Set `SUPABASE_URL`, `SUPABASE_ANON_KEY`, `APP_BASE_URL`, and a long random `FLASK_SECRET_KEY` from your project and local setup.
3. Run [`supabase/schema.sql`](supabase/schema.sql) once in the Supabase SQL Editor. The schema creates empty profiles on account registration and restricts profile and transaction rows with Row Level Security.
4. In Supabase Auth, add the exact `${APP_BASE_URL}/auth/confirm` URL to the allowed redirect URLs (for the current local server, `http://localhost:5001/auth/confirm`). Update the Confirm Signup email template to link to `{{ .SiteURL }}/auth/confirm?token_hash={{ .TokenHash }}&type=email`, and set the Auth Site URL to the app's base URL. Configure a production SMTP provider before inviting real users.
5. Install requirements and run `python app.py`.

Only the Supabase publishable/anon key belongs in the app environment. Do not add a Supabase service-role key to this web app or commit `.env`.

## UPI payments

On a mobile device with a registered UPI app, a signed-in user can enter a recipient VPA and amount. FlowPay records the request in Supabase and creates a UPI payment intent. The user reviews the recipient and amount and authorizes the payment inside their bank or UPI app; FlowPay never asks for the UPI PIN. This is a direct transfer from the user's bank through the UPI app, not a FlowPay wallet payment.

The browser return from a UPI app is not proof of settlement. FlowPay keeps the request marked **Not verified** and does not claim it was paid or change any balance. Razorpay's standard [Orders and Checkout flow](https://razorpay.com/docs/server-integration/python/test-app/) is for accepting payments against the merchant's order; it does not turn arbitrary user-to-user UPI transfers into app-verified payments. NPCI lists UPI intent as an integration mode and says third-party UPI apps need a sponsor bank onboarding relationship. See [NPCI UPI FAQs](https://www.npci.org.in/what-we-do/upi/faqs) and [Supabase's RLS guidance](https://supabase.com/docs/guides/database/postgres/row-level-security).

This setup enables account registration, sign-in, per-user profiles/history, and UPI-app handoff once Supabase is configured. App-level confirmation for direct UPI transfers requires an authorized PSP/TPAP integration or another bank/PSP confirmation channel; the Razorpay merchant checkout is a different flow.

## Client-side money tools and offline behavior

The dashboard includes a limited assistant that summarizes only the recent payment attempts currently loaded in the page. An attempt is not proof of spending, so check your bank records for actual totals. Bill splits, repayment notes, reminders, savings goals, and saved recipients are stored in this browser under the signed-in email; they are not Supabase records and do not sync to other devices or family members. Clear them from **Money tools → Clear local tools**.

The app can save a payment draft in the current browser tab and cache only static assets plus a standalone offline-request screen. Authenticated pages and API responses are never cached. The offline screen can save a local request and export/import a JSON request file for nearby device sharing. Those files are unverified instructions, not proof of identity or payment. The request is submitted only after internet and the signed-in account are available; the recipient must then review it online. Supabase serializes demo-ledger updates and rejects insufficient balances and repeated request IDs. The offline queue is browser storage and can be cleared or changed by the device owner, so it is never trusted as the source of identity, funds, or settlement.

### Offline demo setup

1. Re-run the updated [`supabase/schema.sql`](supabase/schema.sql) in the Supabase SQL Editor. It adds zero-balance simulated accounts, offline requests, a ledger, row-level read policies, and authenticated RPC functions. No demo users or funds are seeded.
2. Each sender must add a UPI ID in Profile. The recipient must also have a FlowPay account with a matching UPI ID.
3. For a controlled demo only, use Supabase SQL Editor to credit explicitly selected test accounts in `public.demo_wallets` (find their UUIDs in Authentication → Users). New accounts start at ₹0. Do not use real customer accounts or call these funds bank money.
4. Open `/offline` online once so the standalone screen is cached. Save a request offline; share its JSON file through a nearby sharing feature if needed. When the sender reconnects and signs in, FlowPay submits the request. The recipient signs in, reviews it under “Requests to review,” and accepts or rejects it. Acceptance updates both demo balances atomically in Supabase. Replaying the same reference cannot apply the ledger twice.

Offline actions are limited to storing and exchanging a request file. Browser connectivity does not authenticate another device; the sender is authenticated at sync time and the recipient is authenticated when responding. Acceptance is online-only. A simulated ledger result is labeled **Simulated success** and never represents a bank/UPI transfer. Real payments still require a separate authorized provider or bank confirmation. The web app does not access Bluetooth or Wi-Fi Direct, does not verify offline identities, and does not make real transfers offline. A request file can be edited on the device; the backend checks the authenticated sender, recipient account/UPI, amount, available demo balance and unique reference before processing.

## Current scope

The Android application and Flask web application are separate demos with separate data stores. Android does not call the Flask APIs. The web app is deployed/configured independently and its Supabase integration does not enable provider-backed payments in Android.
