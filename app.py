"""FlowPay web application using Supabase Auth and Postgres."""

import hashlib
import hmac
import os
import re
import secrets
import smtplib
import time
import uuid
from datetime import datetime, timedelta, timezone
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from email.message import EmailMessage
from urllib.parse import urlencode

try:
    from dotenv import load_dotenv
    load_dotenv()
except ImportError:
    pass

from flask import Flask, g, jsonify, redirect, render_template, request, send_from_directory, session, url_for
from flowpay_services import (
    UPI_PATTERN,
    compute_idempotency_key,
    compute_identity_lock_hash,
    generate_receipt_hash,
    get_offline_provider_status,
    get_translations,
    status_label,
    utc_now_iso,
    validate_offline_limits,
)
from flowpay_ai import (
    analyze_payment_risk,
    answer_flowpay_chat,
    offline_readiness_advice,
    parse_voice_intent,
    summarize_expenses,
)

app = Flask(__name__)
app.jinja_env.filters["status_label"] = status_label


@app.after_request
def apply_security_headers(response):
    response.headers.setdefault("X-Content-Type-Options", "nosniff")
    response.headers.setdefault("X-Frame-Options", "DENY")
    response.headers.setdefault("Referrer-Policy", "strict-origin-when-cross-origin")
    response.headers.setdefault("Permissions-Policy", "camera=(self), microphone=(self)")
    return response
app.secret_key = os.environ.get("FLASK_SECRET_KEY", "local-only-change-this-key")
if (os.environ.get("VERCEL") or os.environ.get("FLASK_ENV") == "production") and not os.environ.get("FLASK_SECRET_KEY"):
    raise RuntimeError("FLASK_SECRET_KEY must be configured in production.")
app.config.update(
    SESSION_COOKIE_HTTPONLY=True,
    SESSION_COOKIE_SAMESITE="Lax",
    SESSION_COOKIE_SECURE=os.environ.get("FLASK_ENV") == "production" or bool(os.environ.get("VERCEL")),
)


class SupabaseConfigurationError(RuntimeError):
    pass


def supabase_client():
    project_url = os.environ.get("SUPABASE_URL")
    anon_key = os.environ.get("SUPABASE_ANON_KEY")
    has_placeholder_url = bool(project_url and any(
        marker in project_url.lower() for marker in ("your-project", "example", "placeholder")
    ))
    has_placeholder_key = bool(anon_key and any(
        marker in anon_key.lower() for marker in ("your-supabase", "replace-with", "placeholder")
    ))
    if not project_url or not anon_key or has_placeholder_url or has_placeholder_key:
        raise SupabaseConfigurationError(
            "Add your Supabase project URL and publishable/anon key to .env, then run supabase/schema.sql."
        )
    try:
        from supabase import create_client
    except ImportError as exc:
        raise SupabaseConfigurationError("Install the app requirements before connecting to Supabase.") from exc

    return create_client(project_url, anon_key)


def save_auth_session(auth_session):
    session.clear()
    session["access_token"] = auth_session.access_token
    session["refresh_token"] = auth_session.refresh_token
    session["user_id"] = str(auth_session.user.id)
    session["email"] = auth_session.user.email


@app.before_request
def load_authenticated_user():
    if request.endpoint in {"login", "auth_confirm", "logout", "static", "service_worker", "api_forgot_otp", "api_reset_password_otp"}:
        return None

    token = session.get("access_token")
    if not token:
        if request.path.startswith("/api/"):
            return jsonify({"success": False, "message": "Please sign in to continue."}), 401
        return redirect(url_for("login"))

    try:
        client = supabase_client()
        now_ts = time.time()
        cached_profile = session.get("cached_profile")
        cached_at = float(session.get("profile_cached_at", 0) or 0)
        if request.method == "GET" and cached_profile and (now_ts - cached_at) < 300 and session.get("user_id") and session.get("email"):
            client.postgrest.auth(token)
            g.supabase = client
            g.auth_user = type("CachedUser", (), {
                "id": session["user_id"],
                "email": session["email"],
                "user_metadata": {},
            })()
            g.profile = cached_profile
            return None

        try:
            auth_user = client.auth.get_user(token).user
        except Exception:
            refreshed = client.auth.refresh_session(session.get("refresh_token", ""))
            if not refreshed.session:
                raise
            save_auth_session(refreshed.session)
            token = refreshed.session.access_token
            auth_user = refreshed.user

        client.postgrest.auth(token)
        g.supabase = client
        g.auth_user = auth_user
    except SupabaseConfigurationError as exc:
        if request.path.startswith("/api/"):
            return jsonify({"success": False, "message": str(exc)}), 503
        session.clear()
        return render_template("login.html", error=str(exc)), 503
    except Exception:
        session.clear()
        if request.path.startswith("/api/"):
            return jsonify({"success": False, "message": "Your session expired. Please sign in again."}), 401
        return redirect(url_for("login"))

    try:
        result = (
            client.table("profiles")
            .select("id, full_name, upi_id, bank_name, created_at")
            .eq("id", str(auth_user.id))
            .limit(1)
            .execute()
        )
        g.profile = result.data[0] if result.data else {
            "id": str(auth_user.id),
            "full_name": (auth_user.user_metadata or {}).get("full_name", ""),
            "upi_id": "",
            "bank_name": (auth_user.user_metadata or {}).get("bank_name", ""),
        }
        session["cached_profile"] = g.profile
        session["profile_cached_at"] = time.time()
    except Exception:
        if request.path.startswith("/api/"):
            return jsonify({"success": False, "message": "Supabase is unavailable or its schema has not been installed."}), 503
        return render_template("service_error.html"), 503
    return None


def current_user_view():
    upi_id = g.profile.get("upi_id")
    if not upi_id:
        prefix = re.sub(r"[^A-Za-z0-9._-]", "", g.auth_user.email.split("@")[0]) or "user"
        upi_id = f"{prefix.lower()}@flowpay"
    name = g.profile.get("full_name") or g.auth_user.email.split("@")[0]
    qr_payload = g.profile.get("qr_payload") or ("upi://pay?" + urlencode({
        "pa": upi_id,
        "pn": name,
        "cu": "INR",
    }))
    return {
        "name": name,
        "email": g.auth_user.email,
        "upi_id": upi_id,
        "bank_name": g.profile.get("bank_name") or "",
        "qr_payload": qr_payload,
    }


@app.route("/", methods=["GET", "POST"])
@app.route("/login", methods=["GET", "POST"])
def login():
    if session.get("access_token"):
        return redirect(url_for("index"))
    error = None
    success = None
    signup_mode = False
    if request.method == "GET":
        try:
            supabase_client()
        except SupabaseConfigurationError as exc:
            error = str(exc)
    if request.method == "POST":
        email = request.form.get("email", "").strip().lower()
        password = request.form.get("password", "")
        action = request.form.get("action", "login")
        signup_mode = action == "signup"
        full_name = request.form.get("full_name", "").strip()
        bank_name = request.form.get("bank_name", "").strip()
        try:
            client = supabase_client()
            if action == "signup":
                upi_id = request.form.get("upi_id", "").strip()
                if not full_name:
                    raise ValueError("Enter your name.")
                if upi_id and not UPI_PATTERN.fullmatch(upi_id):
                    raise ValueError("Enter a valid UPI ID, for example name@flowpay.")
                if len(password) < 8:
                    raise ValueError("Use a password with at least 8 characters.")
                result = client.auth.sign_up({
                    "email": email,
                    "password": password,
                    "options": {
                        "data": {"full_name": full_name, "upi_id": upi_id, "bank_name": bank_name},
                        "email_redirect_to": os.environ.get("APP_BASE_URL", "http://localhost:5000").rstrip("/")
                        + url_for("auth_confirm"),
                    },
                })
                if result.session:
                    save_auth_session(result.session)
                    if upi_id:
                        try:
                            client.postgrest.auth(result.session.access_token)
                            client.table("profiles").update({"upi_id": upi_id}).eq("id", str(result.user.id)).execute()
                        except Exception:
                            pass
                    return redirect(url_for("index"))
                success = "Account created. Check your email to confirm it, then sign in."
            else:
                result = client.auth.sign_in_with_password({"email": email, "password": password})
                if not result.session:
                    raise ValueError("Email or password is incorrect.")
                save_auth_session(result.session)
                return redirect(url_for("index"))
        except SupabaseConfigurationError as exc:
            error = str(exc)
        except ValueError as exc:
            error = str(exc)
        except Exception as exc:
            # Keep credentials and provider response bodies out of logs/UI while
            # translating common Supabase Auth failures into useful guidance.
            auth_code = str(getattr(exc, "code", "")).lower()
            auth_message = str(exc).lower()
            app.logger.warning(
                "Supabase authentication failed (action=%s, type=%s, status=%s, code=%s)",
                action,
                type(exc).__name__,
                getattr(exc, "status_code", "unknown"),
                auth_code or "unknown",
            )
            if any(marker in auth_code or marker in auth_message for marker in ("invalid_credentials", "invalid login credentials")):
                error = "No account matched those sign-in details. Check your email and password, or create an account first."
            elif "email_not_confirmed" in auth_code or "email not confirmed" in auth_message:
                error = "This account is still awaiting email confirmation. Check Supabase Auth settings or confirm the account in your project."
            elif "user_already_exists" in auth_code or "already registered" in auth_message:
                error = "An account with this email already exists. Use ‘Sign in to an existing account’."
            elif "over_request_rate_limit" in auth_code or "rate limit" in auth_message:
                error = "Too many attempts were made. Wait a few minutes, then try again."
            elif isinstance(exc, (ConnectionError, TimeoutError)) or any(marker in type(exc).__name__.lower() for marker in ("connect", "timeout")):
                error = "FlowPay could not reach Supabase. Check your internet connection and SUPABASE_URL, then try again."
            else:
                error = "Supabase could not sign you in. If this is your first time, create an account; otherwise check the account status in Supabase Auth."
    return render_template("login.html", error=error, success=success, signup_mode=signup_mode)


def _otp_digest(email: str, otp: str, salt: str) -> str:
    secret = (app.secret_key or "flowpay-otp").encode("utf-8")
    msg = f"{email.lower()}:{otp}:{salt}".encode("utf-8")
    return hmac.new(secret, msg, hashlib.sha256).hexdigest()


def _send_flowpay_otp_email(recipient_email: str, otp_code: str) -> None:
    smtp_user = os.environ.get("SMTP_USER", "").strip()
    smtp_password = os.environ.get("SMTP_PASSWORD", "").strip()
    smtp_host = os.environ.get("SMTP_HOST", "smtp.gmail.com").strip()
    smtp_port = int(os.environ.get("SMTP_PORT", "587").strip() or "587")
    if not smtp_user or not smtp_password:
        raise RuntimeError("SMTP_NOT_CONFIGURED")

    msg = EmailMessage()
    msg["Subject"] = f"FlowPay OTP: {otp_code} (Valid for 5 minutes)"
    msg["From"] = f"FlowPay OTP <{smtp_user}>"
    msg["To"] = recipient_email
    msg.set_content(
        f"Your FlowPay OTP for password reset is: {otp_code}\n\n"
        "This 4-digit code expires in 5 minutes. Never share your OTP with anyone.\n\n"
        "— FlowPay Security Team"
    )
    with smtplib.SMTP(smtp_host, smtp_port, timeout=15) as server:
        server.starttls()
        server.login(smtp_user, smtp_password)
        server.send_message(msg)


@app.route("/api/auth/forgot-otp", methods=["POST"])
def api_forgot_otp():
    data = request.get_json(silent=True) or {}
    email = str(data.get("email", "")).strip().lower()
    if not email or "@" not in email:
        return jsonify({"success": False, "message": "Enter a valid registered email address."}), 400
    try:
        otp_code = f"{secrets.randbelow(10000):04d}"
        salt = secrets.token_hex(8)
        _send_flowpay_otp_email(email, otp_code)
        # Store only a short-lived HMAC hash in session (deleted immediately after verification/expiry)
        session["fp_otp_token"] = {
            "email": email,
            "salt": salt,
            "digest": _otp_digest(email, otp_code, salt),
            "expires_at": time.time() + 300,
            "attempts": 0,
        }
        return jsonify({
            "success": True,
            "message": f"4-digit FlowPay OTP sent to {email}. Check your inbox.",
        })
    except RuntimeError as exc:
        if "SMTP_NOT_CONFIGURED" in str(exc):
            return jsonify({
                "success": False,
                "message": "FlowPay OTP email sender is not configured yet. Add SMTP_USER and SMTP_PASSWORD in Vercel Environment Variables.",
            }), 503
        return jsonify({"success": False, "message": "Could not send FlowPay OTP email."}), 503
    except Exception:
        return jsonify({"success": False, "message": "Could not send FlowPay OTP email. Check SMTP settings."}), 503


@app.route("/api/auth/reset-password-otp", methods=["POST"])
def api_reset_password_otp():
    data = request.get_json(silent=True) or {}
    email = str(data.get("email", "")).strip().lower()
    otp = str(data.get("otp", "")).strip()
    new_password = str(data.get("new_password", ""))
    if not email or "@" not in email:
        return jsonify({"success": False, "message": "Enter your registered email."}), 400
    if not re.fullmatch(r"\d{4}", otp):
        return jsonify({"success": False, "message": "Enter the 4-digit FlowPay OTP sent to your email."}), 400
    if len(new_password) < 8:
        return jsonify({"success": False, "message": "New password must be at least 8 characters."}), 400

    record = session.get("fp_otp_token")
    if not isinstance(record, dict) or record.get("email") != email:
        return jsonify({"success": False, "message": "No active OTP for this email. Request a new FlowPay OTP."}), 400

    if time.time() > float(record.get("expires_at", 0)):
        session.pop("fp_otp_token", None)
        return jsonify({"success": False, "message": "OTP expired. Please request a new 4-digit FlowPay OTP."}), 400

    attempts = int(record.get("attempts", 0)) + 1
    expected = str(record.get("digest", ""))
    actual = _otp_digest(email, otp, str(record.get("salt", "")))
    if not hmac.compare_digest(expected, actual):
        if attempts >= 5:
            session.pop("fp_otp_token", None)
            return jsonify({"success": False, "message": "Too many wrong attempts. Request a new FlowPay OTP."}), 400
        record["attempts"] = attempts
        session["fp_otp_token"] = record
        return jsonify({"success": False, "message": "Incorrect 4-digit OTP. Please try again."}), 400

    # Delete the temporary OTP immediately after successful verification
    session.pop("fp_otp_token", None)

    service_key = os.environ.get("SUPABASE_SERVICE_ROLE_KEY", "").strip()
    supabase_url = os.environ.get("SUPABASE_URL", "").strip()
    if not service_key or not supabase_url:
        return jsonify({
            "success": False,
            "message": "OTP verified, but SUPABASE_SERVICE_ROLE_KEY is missing in Vercel Environment Variables to update the password.",
        }), 503

    try:
        from supabase import create_client
        admin_client = create_client(supabase_url, service_key)
        users_resp = admin_client.auth.admin.list_users()
        users_list = getattr(users_resp, "users", users_resp) or []
        target_user = next(
            (u for u in users_list if str(getattr(u, "email", "")).strip().lower() == email),
            None,
        )
        if not target_user:
            return jsonify({"success": False, "message": "No registered FlowPay account found for this email."}), 404
        admin_client.auth.admin.update_user_by_id(str(target_user.id), {"password": new_password})
        return jsonify({
            "success": True,
            "message": "Password updated successfully! You can now sign in with your new password.",
        })
    except Exception:
        return jsonify({"success": False, "message": "Could not update password in Supabase. Check SUPABASE_SERVICE_ROLE_KEY."}), 503


@app.route("/auth/confirm", methods=["GET", "POST"])
def auth_confirm():
    token_hash = request.form.get("token_hash", "") if request.method == "POST" else request.args.get("token_hash", "")
    token_type = request.form.get("type", "") if request.method == "POST" else request.args.get("type", "")
    if not token_hash or token_type != "email":
        return render_template("login.html", error="That confirmation link is invalid or expired."), 400
    if request.method == "GET":
        return render_template("auth_confirm.html", token_hash=token_hash)
    try:
        result = supabase_client().auth.verify_otp({"token_hash": token_hash, "type": "email"})
        if not result.session:
            raise ValueError("Confirmation did not create a session.")
        save_auth_session(result.session)
        return redirect(url_for("index"))
    except Exception:
        return render_template("auth_confirm.html", token_hash="", error="That confirmation link is invalid or expired. Please sign in or register again."), 400


@app.route("/logout", methods=["POST"])
def logout():
    if session.get("access_token") and session.get("user_id"):
        try:
            client = supabase_client()
            client.postgrest.auth(session["access_token"])
            client.table("tap_beacons").delete().eq("user_id", session["user_id"]).execute()
        except Exception:
            pass
    if session.get("access_token") and session.get("refresh_token"):
        try:
            client = supabase_client()
            client.auth.set_session(session["access_token"], session["refresh_token"])
            client.auth.sign_out(options={"scope": "local"})
        except Exception:
            pass
    session.clear()
    return redirect(url_for("login"))


@app.route("/home")
def index():
    try:
        result = (
            g.supabase.table("transactions")
            .select("id, amount, recipient_name, recipient_upi, status, mode, note, created_at")
            .eq("user_id", str(g.auth_user.id))
            .order("created_at", desc=True)
            .limit(5)
            .execute()
        )
    except Exception:
        return render_template("service_error.html"), 503

    demo_balance = None
    try:
        w = (
            g.supabase.table("demo_wallets")
            .select("balance")
            .eq("user_id", str(g.auth_user.id))
            .limit(1)
            .execute()
        )
        if w.data:
            demo_balance = float(w.data[0]["balance"])
        else:
            seeded = g.supabase.rpc("seed_demo_wallet_balance", {}).execute()
            if isinstance(seeded.data, dict) and "balance" in seeded.data:
                demo_balance = float(seeded.data["balance"])
    except Exception:
        demo_balance = None

    user = current_user_view()
    return render_template("index.html", user=user, transactions=result.data or [], demo_balance=demo_balance)


@app.route("/pay")
def pay():
    return render_template("pay.html", user=current_user_view())


@app.route("/offline")
def offline_payments():
    return redirect(url_for("index"))


@app.route("/service-worker.js")
def service_worker():
    response = send_from_directory(app.static_folder, "service-worker.js", mimetype="application/javascript")
    response.headers["Service-Worker-Allowed"] = "/"
    response.headers["Cache-Control"] = "no-cache"
    return response


@app.route("/wallet")
def wallet():
    return render_template("wallet.html", user=current_user_view())


@app.route("/history")
def history():
    try:
        result = (
            g.supabase.table("transactions")
            .select("id, amount, recipient_name, recipient_upi, status, mode, note, created_at")
            .eq("user_id", str(g.auth_user.id))
            .order("created_at", desc=True)
            .limit(100)
            .execute()
        )
    except Exception:
        return render_template("service_error.html"), 503
    return render_template("history.html", user=current_user_view(), transactions=result.data or [])


@app.route("/profile")
def profile():
    return render_template("profile.html", user=current_user_view())


@app.route("/settings")
def settings():
    return render_template("settings.html", user=current_user_view())


@app.route("/api/profile", methods=["POST"])
def update_profile():
    data = request.get_json(silent=True) or {}
    full_name = str(data.get("full_name", "")).strip()
    upi_id = str(data.get("upi_id", "")).strip()
    bank_name = str(data.get("bank_name", "")).strip()
    if not full_name:
        return jsonify({"success": False, "message": "Enter your name."}), 400
    if upi_id and not re.fullmatch(r"[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}", upi_id):
        return jsonify({"success": False, "message": "Enter a valid UPI ID, for example name@bank."}), 400
    try:
        qr_payload = "upi://pay?" + urlencode({"pa": upi_id, "pn": full_name, "cu": "INR"}) if upi_id else None
        g.supabase.table("profiles").update({
            "full_name": full_name,
            "upi_id": upi_id or None,
            "bank_name": bank_name or None,
            "qr_payload": qr_payload,
        }).eq("id", str(g.auth_user.id)).execute()
        session.pop("profile_cached_at", None)
    except Exception:
        return jsonify({"success": False, "message": "Could not save your profile to Supabase."}), 503
    return jsonify({"success": True, "message": "Profile and QR saved."})


@app.route("/api/qr.svg", methods=["GET"])
def generate_qr_svg():
    data = str(request.args.get("data", "")).strip() or current_user_view()["qr_payload"]
    import io
    import qrcode
    import qrcode.image.svg
    qr = qrcode.QRCode(border=2, box_size=10)
    qr.add_data(data)
    qr.make(fit=True)
    img = qr.make_image(image_factory=qrcode.image.svg.SvgPathImage)
    buf = io.BytesIO()
    img.save(buf)
    return app.response_class(buf.getvalue(), mimetype="image/svg+xml")


@app.route("/api/user/lookup", methods=["GET"])
def lookup_user_by_upi():
    upi = str(request.args.get("upi", "")).strip()
    if not upi or not UPI_PATTERN.fullmatch(upi):
        return jsonify({"success": False, "found": False, "message": "Enter a valid UPI ID."}), 400
    try:
        res = g.supabase.rpc("lookup_flowpay_user", {"p_upi": upi}).execute()
        rows = res.data if isinstance(res.data, list) else []
        if rows:
            return jsonify({"success": True, "found": True, "user": rows[0]})
        return jsonify({"success": True, "found": False, "user": None})
    except Exception:
        return jsonify({"success": True, "found": False, "user": None})


@app.route("/api/offline/requests", methods=["GET"])
def offline_requests():
    try:
        result = (g.supabase.table("offline_payment_requests")
                  .select("id, sender_id, recipient_id, sender_name, sender_upi, recipient_upi, recipient_name, amount, note, created_offline_at, status, created_at")
                  .order("created_at", desc=True).limit(100).execute())
        return jsonify({"success": True, "requests": result.data or []})
    except Exception:
        return jsonify({"success": False, "message": "Offline payment records are unavailable. Apply the Supabase offline-payment schema first."}), 503


@app.route("/api/offline/wallet", methods=["GET"])
def offline_wallet():
    try:
        result = (g.supabase.table("demo_wallets").select("balance")
                  .eq("user_id", str(g.auth_user.id)).single().execute())
        return jsonify({"success": True, "balance": result.data["balance"], "is_demo": True})
    except Exception:
        return jsonify({"success": False, "message": "The simulated balance is unavailable. Apply the Supabase offline-payment schema first."}), 503


@app.route("/api/bills/pay", methods=["POST"])
def pay_demo_bill():
    data = request.get_json(silent=True) or {}
    biller = str(data.get("biller", "")).strip()[:80]
    consumer_id = str(data.get("consumer_id", "")).strip()[:80]
    nonce = str(data.get("nonce", "")).strip() or str(uuid.uuid4())
    try:
        amount = Decimal(str(data.get("amount", "0"))).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
    except (InvalidOperation, TypeError, ValueError):
        return jsonify({"success": False, "status": "failed", "message": "Enter a valid bill amount."}), 400
    if not biller or not consumer_id or amount <= 0 or amount > Decimal("50000.00"):
        return jsonify({"success": False, "status": "failed", "message": "Select operator, enter consumer/mobile number, and valid amount (₹1–₹50,000)."}), 400
    if biller.lower().startswith("mobile recharge"):
        digits = re.sub(r"\D", "", consumer_id)
        if digits.startswith("91") and len(digits) == 12:
            digits = digits[2:]
        if not re.fullmatch(r"[6-9]\d{9}", digits):
            return jsonify({"success": False, "status": "failed", "message": "Enter a valid 10-digit Indian mobile number (+91)."}), 400
        consumer_id = f"+91 {digits}"

    # Anti-Duplicate Payment Shield: prevent double bill payment within 20 seconds
    try:
        cutoff = (datetime.now(timezone.utc) - timedelta(seconds=20)).isoformat()
        dup = (
            g.supabase.table("transactions")
            .select("id")
            .eq("user_id", str(g.auth_user.id))
            .eq("recipient_name", biller)
            .eq("recipient_upi", consumer_id)
            .eq("amount", str(amount))
            .gte("created_at", cutoff)
            .limit(1)
            .execute()
        )
        if dup.data:
            return jsonify({
                "success": False,
                "duplicate_blocked": True,
                "status": "failed",
                "message": "Duplicate payment blocked: this bill was already paid just now.",
            }), 409
    except Exception:
        pass

    try:
        res = g.supabase.rpc("process_demo_bill_payment", {
            "p_biller": biller,
            "p_consumer_id": consumer_id,
            "p_amount": str(amount),
        }).execute()
        out = res.data if isinstance(res.data, dict) else {}
        return jsonify({
            "success": True,
            "id": out.get("id"),
            "balance": out.get("balance"),
            "status": "provider_confirmed",
            "biller": biller,
            "consumer_id": consumer_id,
            "amount": f"{amount:.2f}",
            "message": f"Successful payment of ₹{amount:.2f} to @{biller} ({consumer_id}).",
        })
    except Exception as exc:
        msg = str(exc)
        if "Insufficient" in msg:
            return jsonify({"success": False, "status": "failed", "message": "Insufficient Wallet Balance. Click Add ₹5,000 on Home first."}), 400
        return jsonify({"success": False, "status": "pending", "message": "Bill payment is pending. Check History before retrying."}), 503


@app.route("/api/offline/demo-seed", methods=["POST"])
def seed_demo_wallet():
    try:
        result = g.supabase.rpc("seed_demo_wallet_balance", {}).execute()
        data = result.data if isinstance(result.data, dict) else {}
        return jsonify({
            "success": True,
            "balance": data.get("balance", 5000.00),
            "is_demo": True,
            "message": "₹5,000.00 Demo Balance (Simulated, not bank money) is ready.",
        })
    except Exception:
        return jsonify({"success": False, "message": "Apply the updated supabase/schema.sql in Supabase SQL Editor first."}), 503


@app.route("/api/offline/receivers", methods=["GET"])
def list_tap_receivers():
    try:
        res = g.supabase.rpc("list_flowpay_receivers", {}).execute()
        rows = res.data if isinstance(res.data, list) else []
        return jsonify({"success": True, "receivers": rows})
    except Exception:
        return jsonify({"success": True, "receivers": []})


@app.route("/api/offline/latest-received", methods=["GET"])
def latest_received_payment():
    try:
        res = (
            g.supabase.table("transactions")
            .select("id, amount, recipient_name, recipient_upi, created_at")
            .eq("user_id", str(g.auth_user.id))
            .eq("mode", "TAP_RECEIVED")
            .order("created_at", desc=True)
            .limit(1)
            .execute()
        )
        latest = res.data[0] if res.data else None
        return jsonify({"success": True, "latest": latest})
    except Exception:
        return jsonify({"success": True, "latest": None})


@app.route("/api/offline/beacon", methods=["GET", "POST", "DELETE"])
def tap_beacon():
    user_id = str(g.auth_user.id)
    if request.method == "DELETE":
        try:
            g.supabase.table("tap_beacons").delete().eq("user_id", user_id).execute()
        except Exception:
            pass
        return jsonify({"success": True})

    if request.method == "POST":
        upi = g.profile.get("upi_id")
        if not upi:
            prefix = re.sub(r"[^A-Za-z0-9._-]", "", g.auth_user.email.split("@")[0]) or "user"
            upi = f"{prefix.lower()}@flowpay"
        name = g.profile.get("full_name") or g.auth_user.email.split("@")[0]
        try:
            g.supabase.table("tap_beacons").upsert({
                "user_id": user_id,
                "display_name": name,
                "upi_id": upi,
                "expires_at": (datetime.now(timezone.utc) + timedelta(seconds=35)).isoformat(),
                "updated_at": utc_now_iso(),
            }, on_conflict="user_id").execute()
            return jsonify({"success": True, "upi_id": upi, "display_name": name})
        except Exception:
            return jsonify({"success": False, "message": "Apply updated supabase/schema.sql for live receiver beacons."}), 503

    try:
        res = (
            g.supabase.table("tap_beacons")
            .select("user_id, display_name, upi_id, expires_at")
            .neq("user_id", user_id)
            .gt("expires_at", utc_now_iso())
            .order("updated_at", desc=True)
            .limit(10)
            .execute()
        )
        return jsonify({"success": True, "receivers": res.data or []})
    except Exception:
        return jsonify({"success": True, "receivers": []})


@app.route("/api/offline/tap-send", methods=["POST"])
def tap_send_payment():
    data = request.get_json(silent=True) or {}
    request_id = str(data.get("id", "")).strip() or str(uuid.uuid4())
    try:
        request_id = str(uuid.UUID(request_id))
    except (ValueError, AttributeError, TypeError):
        request_id = str(uuid.uuid4())
    recipient_upi = str(data.get("recipient_upi", "")).strip()
    recipient_name = str(data.get("recipient_name", "")).strip()
    note = str(data.get("note", "Tap to Pay")).strip()[:120]
    try:
        amount = Decimal(str(data.get("amount", "0"))).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
    except (InvalidOperation, TypeError, ValueError):
        return jsonify({"success": False, "message": "Enter a valid amount."}), 400
    if not recipient_name or not UPI_PATTERN.fullmatch(recipient_upi) or amount <= 0 or amount > Decimal("100000.00"):
        return jsonify({"success": False, "message": "Enter recipient name, valid UPI ID, and amount."}), 400

    # First try instant Tap-to-Pay transfer (credits receiver immediately even if their app is closed)
    try:
        res = g.supabase.rpc("instant_tap_demo_transfer", {
            "p_request_id": request_id,
            "p_recipient_upi": recipient_upi,
            "p_recipient_name": recipient_name,
            "p_amount": str(amount),
            "p_note": note,
        }).execute()
        out = res.data if isinstance(res.data, dict) else {}
        return jsonify({
            "success": True,
            "mode": "instant_tap",
            "id": out.get("id", request_id),
            "balance": out.get("balance"),
            "status": out.get("status", "provider_confirmed"),
            "message": f"₹{amount:.2f} sent instantly to {recipient_name} ({recipient_upi})! Receiver credited automatically.",
        })
    except Exception as exc:
        if "Insufficient" in str(exc):
            return jsonify({"success": False, "message": "Insufficient Demo Balance. Click Add ₹5,000 on Home first."}), 400
        # Fallback for external/unregistered UPI ID: deduct demo balance & record in transactions
        try:
            res = g.supabase.rpc("process_demo_bill_payment", {
                "p_biller": recipient_name,
                "p_consumer_id": recipient_upi,
                "p_amount": str(amount),
            }).execute()
            out = res.data if isinstance(res.data, dict) else {}
            return jsonify({
                "success": True,
                "mode": "instant_demo",
                "id": out.get("id", request_id),
                "balance": out.get("balance"),
                "status": out.get("status", "offline_recorded"),
                "message": f"Tap to Pay of ₹{amount:.2f} to {recipient_name} ({recipient_upi}) recorded.",
            })
        except Exception as inner_exc:
            if "Insufficient" in str(inner_exc):
                return jsonify({"success": False, "message": "Insufficient Demo Balance. Click Add ₹5,000 on Home first."}), 400
            return jsonify({"success": False, "message": "Could not process Tap to Pay. Ensure supabase/schema.sql is applied."}), 503


@app.route("/api/offline/sync", methods=["POST"])
def sync_offline_request():
    data = request.get_json(silent=True) or {}
    request_id = str(data.get("id", ""))
    try:
        request_id = str(uuid.UUID(request_id))
    except (ValueError, AttributeError, TypeError):
        return jsonify({"success": False, "message": "This offline request has an invalid reference."}), 400
    recipient_upi = str(data.get("recipient_upi", "")).strip()
    recipient_name = str(data.get("recipient_name", "")).strip()
    note = str(data.get("note", "")).strip()[:120]
    raw_amount = str(data.get("amount", "0")).strip()
    try:
        amount_input = Decimal(raw_amount)
        amount = amount_input.quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
    except (InvalidOperation, TypeError, ValueError):
        return jsonify({"success": False, "message": "Enter a valid amount."}), 400
    if not amount_input.is_finite() or amount_input != amount or amount <= 0 or amount > Decimal("100000.00"):
        return jsonify({"success": False, "message": "Demo requests must be between ₹0.01 and ₹1,00,000."}), 400
    if not recipient_name or not re.fullmatch(r"[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}", recipient_upi):
        return jsonify({"success": False, "message": "Enter a recipient name and a valid UPI ID."}), 400
    try:
        created_at = str(data.get("created_offline_at", ""))
        result = g.supabase.rpc("submit_offline_demo_request", {
            "p_request_id": request_id,
            "p_recipient_upi": recipient_upi,
            "p_recipient_name": recipient_name,
            "p_amount": str(amount),
            "p_note": note,
            "p_created_offline_at": created_at or None,
        }).execute()
        response = result.data if isinstance(result.data, dict) else {}
        return jsonify({"success": True, "status": response.get("status", "awaiting_receiver"), "message": "Request synced. It is waiting for the recipient to review it; no balance has changed."})
    except Exception as exc:
        err_msg = str(exc)
        if "Sender or recipient UPI identity is unavailable" in err_msg:
            return jsonify({
                "success": False,
                "message": f"Recipient '{recipient_upi}' was not found. Ask the receiver to open Tap to Pay once so their FlowPay UPI ID is active.",
            }), 400
        return jsonify({"success": False, "message": "Could not sync this request. Check that the recipient has a FlowPay account with this UPI ID."}), 503


@app.route("/api/offline/respond", methods=["POST"])
def respond_offline_request():
    data = request.get_json(silent=True) or {}
    request_id = str(data.get("id", ""))
    accepted = data.get("accepted")
    try:
        request_id = str(uuid.UUID(request_id))
    except (ValueError, AttributeError, TypeError):
        return jsonify({"success": False, "message": "Choose a valid offline request and response."}), 400
    if not isinstance(accepted, bool):
        return jsonify({"success": False, "message": "Choose a valid offline request and response."}), 400
    try:
        result = g.supabase.rpc("respond_offline_demo_request", {
            "p_request_id": request_id,
            "p_accept": accepted,
        }).execute()
        response = result.data if isinstance(result.data, dict) else {}
        status = response.get("status", "unknown")
        message = {
            "simulated_success": "Demo transfer processed by Supabase. This is not a bank payment.",
            "rejected": "Request rejected. No demo balance changed.",
            "conflict": "Request needs review. No demo balance changed.",
        }.get(status, "Request status updated.")
        return jsonify({"success": True, "status": status, "message": message})
    except Exception:
        return jsonify({"success": False, "message": "Could not process this response. The request may be expired, already decided, or the Supabase migration is missing."}), 409


@app.route("/api/pay", methods=["POST"])
def initiate_payment():
    data = request.get_json(silent=True) or {}
    try:
        amount = Decimal(str(data.get("amount", "0"))).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
    except (InvalidOperation, TypeError, ValueError):
        return jsonify({"success": False, "message": "Enter a valid amount."}), 400
    recipient_name = str(data.get("receiver_name", "")).strip()
    recipient_upi = str(data.get("receiver_upi", "")).strip()
    note = str(data.get("note", "")).strip()[:120]
    nonce = str(data.get("nonce", "")).strip() or str(uuid.uuid4())
    device_id = str(data.get("device_id", "")).strip()[:64] or None
    is_merchant_tx = bool(data.get("is_merchant_tx", False))

    if not amount.is_finite() or amount <= 0 or amount > Decimal("9999999999.99"):
        return jsonify({"success": False, "message": "Enter an amount greater than zero and within the supported range."}), 400
    if not recipient_name or not UPI_PATTERN.fullmatch(recipient_upi):
        return jsonify({"success": False, "message": "Enter the recipient name and a valid UPI ID."}), 400

    user_id = str(g.auth_user.id)
    idempotency_key = compute_idempotency_key(user_id, recipient_upi, amount, nonce)

    # Anti-Duplicate Payment Shield: reject replayed nonce / idempotency key
    try:
        existing = (
            g.supabase.table("transactions")
            .select("id, status")
            .eq("user_id", user_id)
            .eq("idempotency_key", idempotency_key)
            .limit(1)
            .execute()
        )
        if existing.data:
            return jsonify({
                "success": False,
                "duplicate_blocked": True,
                "existing_id": existing.data[0]["id"],
                "message": "Duplicate payment blocked by Anti-Duplicate Payment Shield.",
            }), 409
    except Exception:
        pass

    transaction_id = str(uuid.uuid4())
    sender_upi = g.profile.get("upi_id") or g.auth_user.email
    receipt_hash = generate_receipt_hash(
        transaction_id, sender_upi, recipient_upi, str(amount), "initiated", app.secret_key
    )
    try:
        g.supabase.table("transactions").insert({
            "id": transaction_id,
            "user_id": user_id,
            "amount": str(amount),
            "recipient_name": recipient_name,
            "recipient_upi": recipient_upi,
            "status": "initiated",
            "mode": "ONLINE_UPI",
            "idempotency_key": idempotency_key,
            "nonce": nonce,
            "device_id": device_id,
            "receipt_hash": receipt_hash,
            "note": note,
            "is_merchant_tx": is_merchant_tx,
        }).execute()
    except Exception:
        # Fallback to minimal insert if v2 columns have not been applied in Supabase yet
        try:
            g.supabase.table("transactions").insert({
                "id": transaction_id,
                "user_id": user_id,
                "amount": str(amount),
                "recipient_name": recipient_name,
                "recipient_upi": recipient_upi,
                "status": "initiated",
            }).execute()
        except Exception:
            return jsonify({"success": False, "message": "Could not save the payment request to Supabase."}), 503

    upi_url = "upi://pay?" + urlencode({
        "pa": recipient_upi,
        "pn": recipient_name,
        "am": str(amount),
        "cu": "INR",
        "tr": transaction_id,
        "tn": note or "FlowPay UPI payment",
    })
    return jsonify({
        "success": True,
        "transaction_id": transaction_id,
        "status": "initiated",
        "status_label": status_label("initiated"),
        "receipt_hash": receipt_hash,
        "upi_url": upi_url,
        "message": "Payment Request created (Awaiting Confirmation). Complete authorization in your UPI app.",
    })


@app.route("/api/offline/status", methods=["GET"])
def offline_provider_status():
    return jsonify({"success": True, **get_offline_provider_status()})


@app.route("/api/offline/transfer", methods=["POST"])
def authorized_offline_transfer():
    provider = get_offline_provider_status()
    if not provider["available"]:
        return jsonify({
            "success": False,
            "unavailable": True,
            "status": "failed",
            "status_label": "Offline Payment Unavailable",
            "message": "Offline Payment Unavailable: No authorized UPI Lite X or sponsor-bank PSP integration is configured.",
            "requirements": provider["requirements"],
        }), 503
    return jsonify({
        "success": False,
        "message": "Authorized offline provider SDK handshake must be completed on a certified NFC device.",
    }), 501


@app.route("/api/offline/reconcile", methods=["POST"])
def reconcile_offline_transactions():
    provider = get_offline_provider_status()
    user_id = str(g.auth_user.id)
    try:
        result = (
            g.supabase.table("transactions")
            .select("id, status, amount, recipient_name, recipient_upi, mode, created_at")
            .eq("user_id", user_id)
            .in_("status", ["initiated", "payment_request", "offline_recorded", "pending_reconciliation", "pending_settlement"])
            .order("created_at", desc=False)
            .limit(50)
            .execute()
        )
        rows = result.data or []
        updated_count = 0
        for row in rows:
            if row.get("status") == "offline_recorded":
                next_status = "provider_confirmed" if provider["available"] else "pending_reconciliation"
                try:
                    g.supabase.table("transactions").update({
                        "status": next_status,
                        "updated_at": utc_now_iso(),
                    }).eq("id", row["id"]).eq("user_id", user_id).execute()
                    row["status"] = next_status
                    updated_count += 1
                except Exception:
                    pass
        return jsonify({
            "success": True,
            "provider_available": provider["available"],
            "updated_count": updated_count,
            "pending_count": len(rows),
            "records": rows,
            "message": (
                "All transactions are reconciled and up to date."
                if not rows
                else f"Checked {len(rows)} record(s); {updated_count} moved to reconciliation."
            ),
        })
    except Exception:
        return jsonify({"success": False, "message": "Reconciliation records unavailable."}), 503


@app.route("/api/recipients", methods=["GET", "POST", "DELETE"])
def manage_recipients():
    user_id = str(g.auth_user.id)
    if request.method == "GET":
        try:
            res = g.supabase.table("saved_recipients").select("*").eq("user_id", user_id).order("created_at", desc=True).execute()
            return jsonify({"success": True, "recipients": res.data or []})
        except Exception:
            return jsonify({"success": True, "recipients": [], "schema_pending": True})

    data = request.get_json(silent=True) or {}
    upi = str(data.get("recipient_upi", "")).strip()
    if request.method == "DELETE":
        if not upi:
            return jsonify({"success": False, "message": "Recipient UPI is required."}), 400
        try:
            g.supabase.table("saved_recipients").delete().eq("user_id", user_id).eq("recipient_upi", upi).execute()
            return jsonify({"success": True, "message": "Recipient removed."})
        except Exception:
            return jsonify({"success": False, "message": "Could not remove recipient."}), 503

    name = str(data.get("recipient_name", "")).strip()
    is_emergency = bool(data.get("is_emergency_trusted", False))
    if not name or not UPI_PATTERN.fullmatch(upi):
        return jsonify({"success": False, "message": "Enter a valid recipient name and UPI ID."}), 400
    lock_hash = compute_identity_lock_hash(name, upi)
    try:
        g.supabase.table("saved_recipients").upsert({
            "user_id": user_id,
            "recipient_name": name,
            "recipient_upi": upi,
            "is_verified": True,
            "is_emergency_trusted": is_emergency,
            "identity_lock_hash": lock_hash,
        }, on_conflict="user_id,recipient_upi").execute()
        return jsonify({"success": True, "identity_lock_hash": lock_hash, "message": "Recipient Identity Lock saved."})
    except Exception:
        return jsonify({"success": False, "message": "Could not save recipient. Apply updated schema.sql first."}), 503


@app.route("/api/devices", methods=["GET", "POST"])
def manage_devices():
    user_id = str(g.auth_user.id)
    if request.method == "GET":
        try:
            devices = g.supabase.table("trusted_devices").select("*").eq("user_id", user_id).order("created_at", desc=True).execute()
            audits = g.supabase.table("security_audit_logs").select("*").eq("user_id", user_id).order("created_at", desc=True).limit(20).execute()
            return jsonify({"success": True, "devices": devices.data or [], "audits": audits.data or []})
        except Exception:
            return jsonify({"success": True, "devices": [], "audits": [], "schema_pending": True})

    data = request.get_json(silent=True) or {}
    fingerprint = str(data.get("device_fingerprint", "")).strip()[:128]
    device_name = str(data.get("device_name", "FlowPay Browser")).strip()[:80]
    integrity_status = str(data.get("integrity_status", "verified")).strip()
    if integrity_status not in ("verified", "flagged"):
        integrity_status = "flagged"
    if not fingerprint:
        return jsonify({"success": False, "message": "Device fingerprint is required."}), 400
    try:
        g.supabase.table("trusted_devices").upsert({
            "user_id": user_id,
            "device_fingerprint": fingerprint,
            "device_name": device_name,
            "trust_status": "trusted" if integrity_status == "verified" else "revoked",
            "integrity_status": integrity_status,
            "last_seen_at": utc_now_iso(),
        }, on_conflict="user_id,device_fingerprint").execute()
        g.supabase.table("security_audit_logs").insert({
            "user_id": user_id,
            "device_id": fingerprint,
            "event_type": "DEVICE_TRUST_CHECK",
            "severity": "info" if integrity_status == "verified" else "warning",
            "details": {"device_name": device_name, "integrity_status": integrity_status},
        }).execute()
        return jsonify({"success": True, "message": "Device trust status updated."})
    except Exception:
        return jsonify({"success": False, "message": "Could not update device trust."}), 503


@app.route("/api/limits", methods=["GET", "POST"])
def manage_limits():
    user_id = str(g.auth_user.id)
    if request.method == "GET":
        try:
            res = g.supabase.table("offline_limits").select("*").eq("user_id", user_id).limit(1).execute()
            row = res.data[0] if res.data else {
                "per_txn_limit": 500.00,
                "daily_limit": 2000.00,
                "cumulative_offline_limit": 5000.00,
                "provider_provisioned": False,
                "provider_name": "NONE",
            }
            return jsonify({"success": True, "limits": row})
        except Exception:
            return jsonify({"success": True, "limits": {
                "per_txn_limit": 500.00,
                "daily_limit": 2000.00,
                "cumulative_offline_limit": 5000.00,
                "provider_provisioned": False,
                "provider_name": "NONE",
            }})

    data = request.get_json(silent=True) or {}
    try:
        per_txn = Decimal(str(data.get("per_txn_limit", "500"))).quantize(Decimal("0.01"))
        daily = Decimal(str(data.get("daily_limit", "2000"))).quantize(Decimal("0.01"))
        cumul = Decimal(str(data.get("cumulative_offline_limit", "5000"))).quantize(Decimal("0.01"))
    except (InvalidOperation, ValueError):
        return jsonify({"success": False, "message": "Invalid limit amount."}), 400
    ok, msg = validate_offline_limits(per_txn, Decimal("500.00"), Decimal("0"), Decimal("5000.00"))
    if not ok or daily > Decimal("5000.00") or cumul > Decimal("5000.00"):
        return jsonify({"success": False, "message": "Authorized offline limits cannot exceed ₹500/txn or ₹5,000 cumulative."}), 400
    try:
        g.supabase.table("offline_limits").upsert({
            "user_id": user_id,
            "per_txn_limit": str(per_txn),
            "daily_limit": str(daily),
            "cumulative_offline_limit": str(cumul),
            "updated_at": utc_now_iso(),
        }, on_conflict="user_id").execute()
        return jsonify({"success": True, "message": "Offline spending limits saved."})
    except Exception:
        return jsonify({"success": False, "message": "Could not save limits."}), 503


@app.route("/api/groups", methods=["GET", "POST"])
def manage_group_payments():
    user_id = str(g.auth_user.id)
    if request.method == "GET":
        try:
            res = g.supabase.table("group_payment_requests").select("*").eq("creator_id", user_id).order("created_at", desc=True).limit(20).execute()
            return jsonify({"success": True, "groups": res.data or []})
        except Exception:
            return jsonify({"success": True, "groups": []})

    data = request.get_json(silent=True) or {}
    title = str(data.get("title", "")).strip()[:80]
    members = data.get("members") or []
    try:
        total = Decimal(str(data.get("total_amount", "0"))).quantize(Decimal("0.01"))
    except (InvalidOperation, ValueError):
        return jsonify({"success": False, "message": "Enter a valid total amount."}), 400
    if not title or total <= 0 or not isinstance(members, list) or not members:
        return jsonify({"success": False, "message": "Provide a group title, positive total amount, and at least one member."}), 400
    try:
        g.supabase.table("group_payment_requests").insert({
            "creator_id": user_id,
            "title": title,
            "total_amount": str(total),
            "status": "payment_request",
            "members": members,
        }).execute()
        return jsonify({"success": True, "message": "Group payment request saved."})
    except Exception:
        return jsonify({"success": False, "message": "Could not save group payment request."}), 503


@app.route("/api/merchant", methods=["GET", "POST"])
def manage_merchant():
    user_id = str(g.auth_user.id)
    if request.method == "GET":
        try:
            prof = g.supabase.table("merchant_profiles").select("*").eq("user_id", user_id).limit(1).execute()
            txns = g.supabase.table("transactions").select("*").eq("user_id", user_id).eq("is_merchant_tx", True).order("created_at", desc=True).limit(30).execute()
            return jsonify({
                "success": True,
                "merchant": prof.data[0] if prof.data else None,
                "transactions": txns.data or [],
            })
        except Exception:
            return jsonify({"success": True, "merchant": None, "transactions": []})

    data = request.get_json(silent=True) or {}
    business_name = str(data.get("business_name", "")).strip()[:80]
    merchant_upi = str(data.get("merchant_upi", "")).strip()
    category = str(data.get("category", "Retail")).strip()[:40]
    if not business_name or not UPI_PATTERN.fullmatch(merchant_upi):
        return jsonify({"success": False, "message": "Enter a valid business name and merchant UPI ID."}), 400
    try:
        g.supabase.table("merchant_profiles").upsert({
            "user_id": user_id,
            "business_name": business_name,
            "merchant_upi": merchant_upi,
            "category": category,
            "is_active": True,
        }, on_conflict="user_id").execute()
        return jsonify({"success": True, "message": "Merchant profile activated."})
    except Exception:
        return jsonify({"success": False, "message": "Could not save merchant profile."}), 503


@app.route("/api/receipt/<txn_id>", methods=["GET"])
def get_receipt(txn_id):
    try:
        res = (
            g.supabase.table("transactions")
            .select("*")
            .eq("id", txn_id)
            .eq("user_id", str(g.auth_user.id))
            .limit(1)
            .execute()
        )
        if not res.data:
            return jsonify({"success": False, "message": "Receipt not found."}), 404
        row = res.data[0]
        return jsonify({
            "success": True,
            "receipt": {
                **row,
                "status_label": status_label(row.get("status", "initiated")),
                "verified_by_provider": row.get("status") in ("provider_confirmed", "settled"),
            },
        })
    except Exception:
        return jsonify({"success": False, "message": "Could not load receipt."}), 503


@app.route("/api/i18n/<lang>", methods=["GET"])
def i18n_strings(lang):
    return jsonify({"success": True, **get_translations(lang)})


@app.route("/merchant")
def merchant_dashboard():
    return render_template("merchant.html", user=current_user_view())


@app.route("/support")
def support_center():
    return render_template("support.html", user=current_user_view(), provider=get_offline_provider_status())


@app.route("/guide")
def user_guide_page():
    return render_template("guide.html", user=current_user_view())


def _get_user_demo_balance():
    try:
        w = (
            g.supabase.table("demo_wallets")
            .select("balance")
            .eq("user_id", str(g.auth_user.id))
            .limit(1)
            .execute()
        )
        if w.data:
            return float(w.data[0]["balance"])
    except Exception:
        pass
    return None


def _touch_active_presence():
    """Keep this device discoverable for 90s while actively using FlowPay."""
    try:
        user_id = str(g.auth_user.id)
        upi = g.profile.get("upi_id")
        if not upi:
            prefix = re.sub(r"[^A-Za-z0-9._-]", "", g.auth_user.email.split("@")[0]) or "user"
            upi = f"{prefix.lower()}@flowpay"
        name = g.profile.get("full_name") or g.auth_user.email.split("@")[0]
        g.supabase.table("tap_beacons").upsert({
            "user_id": user_id,
            "display_name": name,
            "upi_id": upi,
            "expires_at": (datetime.now(timezone.utc) + timedelta(seconds=35)).isoformat(),
            "updated_at": utc_now_iso(),
        }, on_conflict="user_id").execute()
    except Exception:
        pass


@app.route("/tap-to-pay")
def tap_to_pay_page():
    # Ensure user has a FlowPay UPI ID so Tap-to-Pay works immediately
    if not g.profile.get("upi_id"):
        prefix = re.sub(r"[^A-Za-z0-9._-]", "", g.auth_user.email.split("@")[0]) or "user"
        default_upi = f"{prefix.lower()}@flowpay"
        try:
            g.supabase.table("profiles").update({"upi_id": default_upi}).eq("id", str(g.auth_user.id)).execute()
            g.profile["upi_id"] = default_upi
        except Exception:
            pass
    return render_template("tap_to_pay.html", user=current_user_view(), demo_balance=_get_user_demo_balance())


@app.route("/nearby")
def nearby_page():
    recipients = []
    try:
        res = g.supabase.table("saved_recipients").select("*").eq("user_id", str(g.auth_user.id)).order("created_at", desc=True).execute()
        recipients = res.data or []
    except Exception:
        pass
    return render_template("nearby.html", user=current_user_view(), recipients=recipients)


@app.route("/emergency")
def emergency_page():
    recipients = []
    try:
        res = g.supabase.table("saved_recipients").select("*").eq("user_id", str(g.auth_user.id)).order("created_at", desc=True).execute()
        recipients = res.data or []
    except Exception:
        pass
    return render_template("emergency.html", user=current_user_view(), recipients=recipients)


@app.route("/groups")
def groups_page():
    groups = []
    try:
        res = g.supabase.table("group_payment_requests").select("*").eq("creator_id", str(g.auth_user.id)).order("created_at", desc=True).limit(20).execute()
        groups = res.data or []
    except Exception:
        pass
    return render_template("groups.html", user=current_user_view(), groups=groups)


@app.route("/reconcile")
def reconcile_page():
    records = []
    try:
        res = (
            g.supabase.table("transactions")
            .select("id, recipient_name, recipient_upi, amount, status, created_at")
            .eq("user_id", str(g.auth_user.id))
            .in_("status", ["initiated", "payment_request", "offline_recorded", "pending_reconciliation", "pending_settlement"])
            .order("created_at", desc=True)
            .limit(50)
            .execute()
        )
        records = res.data or []
    except Exception:
        pass
    return render_template("reconcile.html", user=current_user_view(), records=records)


@app.route("/bills")
def bills_page():
    selected_service = request.args.get("service", "Mobile recharge")
    return render_template("bills.html", user=current_user_view(), demo_balance=_get_user_demo_balance(), selected_service=selected_service)


@app.route("/ai")
def ai_hub_page():
    return render_template("ai_hub.html", user=current_user_view(), demo_balance=_get_user_demo_balance())


@app.route("/ai/voice")
def ai_voice_page():
    return render_template("ai_voice.html", user=current_user_view())


@app.route("/ai/fraud")
def ai_fraud_page():
    return render_template("ai_fraud.html", user=current_user_view())


@app.route("/ai/expenses")
def ai_expenses_page():
    return render_template("ai_expenses.html", user=current_user_view())


@app.route("/ai/chat")
def ai_chat_page():
    return render_template("ai_chat.html", user=current_user_view())


@app.route("/ai/offline")
def ai_offline_page():
    return render_template("ai_offline.html", user=current_user_view())


def _recent_user_transactions(limit=50):
    try:
        res = (
            g.supabase.table("transactions")
            .select("id, amount, recipient_name, recipient_upi, status, mode, note, created_at")
            .eq("user_id", str(g.auth_user.id))
            .order("created_at", desc=True)
            .limit(limit)
            .execute()
        )
        return res.data or []
    except Exception:
        return []


@app.route("/api/ai/voice-parse", methods=["POST"])
def ai_voice_parse():
    data = request.get_json(silent=True) or {}
    transcript = str(data.get("transcript", "")).strip()
    parsed = parse_voice_intent(transcript)
    return jsonify({"success": True, **parsed})


@app.route("/api/ai/fraud-check", methods=["POST"])
def ai_fraud_check():
    data = request.get_json(silent=True) or {}
    recipient_upi = str(data.get("recipient_upi", "")).strip()
    try:
        amount = Decimal(str(data.get("amount", "0"))).quantize(Decimal("0.01"))
    except (InvalidOperation, ValueError):
        return jsonify({"success": False, "message": "Enter a valid amount."}), 400
    txs = _recent_user_transactions(30)
    is_trusted = False
    try:
        r = g.supabase.table("saved_recipients").select("id").eq("user_id", str(g.auth_user.id)).eq("recipient_upi", recipient_upi).limit(1).execute()
        is_trusted = bool(r.data)
    except Exception:
        pass
    report = analyze_payment_risk(amount, recipient_upi, txs, is_trusted_recipient=is_trusted)
    return jsonify({"success": True, **report})


@app.route("/api/ai/expenses", methods=["GET"])
def ai_expenses():
    txs = _recent_user_transactions(100)
    return jsonify({"success": True, **summarize_expenses(txs)})


@app.route("/api/ai/offline-assistant", methods=["GET"])
def ai_offline_assistant():
    bal = _get_user_demo_balance()
    wallet_bal = bal if bal is not None else 0.0
    txs = _recent_user_transactions(50)
    pending_count = sum(1 for t in txs if t.get("status") in ("initiated", "payment_request", "offline_recorded", "pending_reconciliation", "pending_settlement"))
    return jsonify({"success": True, **offline_readiness_advice(wallet_bal, pending_count)})


@app.route("/api/ai/chat", methods=["POST"])
def ai_chat():
    data = request.get_json(silent=True) or {}
    msg = str(data.get("message", "")).strip()
    bal = _get_user_demo_balance()
    wallet_bal = bal if bal is not None else 0.0
    txs = _recent_user_transactions(50)
    pending_count = sum(1 for t in txs if t.get("status") in ("initiated", "payment_request", "offline_recorded", "pending_reconciliation", "pending_settlement"))
    reply = answer_flowpay_chat(msg, wallet_bal, txs, pending_count)
    return jsonify({"success": True, "reply": reply})


@app.errorhandler(SupabaseConfigurationError)
def handle_supabase_configuration_error(error):
    return render_template("login.html", error=str(error)), 503


if __name__ == "__main__":
    app.run(host="0.0.0.0", port=int(os.environ.get("PORT", "5000")), debug=False)
