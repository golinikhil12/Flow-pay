import unittest
from decimal import Decimal
from unittest.mock import MagicMock, patch

import app as flowpay_app
import flowpay_services as svc


class FlowPayServicesTest(unittest.TestCase):
    def test_six_state_payment_statuses(self):
        self.assertEqual(svc.status_label("initiated"), "Payment Request")
        self.assertEqual(svc.status_label("payment_request"), "Payment Request")
        self.assertEqual(svc.status_label("offline_recorded"), "Offline Transaction Recorded")
        self.assertEqual(svc.status_label("pending_reconciliation"), "Pending Reconciliation")
        self.assertEqual(svc.status_label("pending_settlement"), "Pending Settlement")
        self.assertEqual(svc.status_label("provider_confirmed"), "Provider-Confirmed Successful")
        self.assertEqual(svc.status_label("failed"), "Failed Transaction")

    def test_offline_provider_disabled_by_default(self):
        status = svc.get_offline_provider_status()
        self.assertFalse(status["available"])
        self.assertEqual(status["mode_label"], "Offline Payment Unavailable")

    def test_idempotency_and_identity_lock(self):
        k1 = svc.compute_idempotency_key("u1", "rahul@bank", Decimal("150.00"), "nonce-1")
        k2 = svc.compute_idempotency_key("u1", "RAHUL@bank", Decimal("150.00"), "nonce-1")
        k3 = svc.compute_idempotency_key("u1", "rahul@bank", Decimal("150.00"), "nonce-2")
        self.assertEqual(k1, k2)
        self.assertNotEqual(k1, k3)

        h1 = svc.compute_identity_lock_hash("Rahul", "rahul@bank")
        h2 = svc.compute_identity_lock_hash("rahul", "RAHUL@BANK")
        self.assertEqual(h1, h2)

    def test_dynamic_offline_limits(self):
        ok, _ = svc.validate_offline_limits(Decimal("250.00"), Decimal("500.00"), Decimal("100.00"), Decimal("2000.00"))
        self.assertTrue(ok)
        too_high, _ = svc.validate_offline_limits(Decimal("600.00"), Decimal("500.00"), Decimal("0.00"), Decimal("2000.00"))
        self.assertFalse(too_high)

    def test_multilingual_support(self):
        for lang in ("en", "hi", "te", "ta"):
            res = svc.get_translations(lang)
            self.assertEqual(res["language"], lang)
            self.assertIn("mode_online", res["strings"])
            self.assertIn("mode_offline_unavailable", res["strings"])


class FlowPayWebRoutesTest(unittest.TestCase):
    def setUp(self):
        flowpay_app.app.config["TESTING"] = True
        self.client = flowpay_app.app.test_client()

    def test_public_routes(self):
        self.assertEqual(self.client.get("/login").status_code, 200)
        self.assertEqual(self.client.get("/service-worker.js").status_code, 200)
        self.assertEqual(self.client.get("/api/offline/status").status_code, 401)

    def test_authenticated_upgraded_routes(self):
        mock_client = MagicMock()
        mock_user = MagicMock()
        mock_user.id = "00000000-0000-0000-0000-000000000001"
        mock_user.email = "nikhil@example.com"
        mock_user.user_metadata = {"full_name": "Nikhil", "bank_name": "SBI"}
        mock_client.auth.get_user.return_value = MagicMock(user=mock_user)
        def table_side_effect(name):
            tbl = MagicMock()
            if name == "demo_wallets":
                tbl.select.return_value.eq.return_value.limit.return_value.execute.return_value = MagicMock(
                    data=[{"balance": 5000.0}]
                )
            elif name == "transactions":
                tbl.select.return_value.eq.return_value.order.return_value.limit.return_value.execute.return_value = MagicMock(
                    data=[]
                )
                tbl.select.return_value.eq.return_value.eq.return_value.eq.return_value.eq.return_value.gte.return_value.limit.return_value.execute.return_value = MagicMock(
                    data=[]
                )
            else:
                tbl.select.return_value.eq.return_value.limit.return_value.execute.return_value = MagicMock(
                    data=[{"id": mock_user.id, "full_name": "Nikhil", "upi_id": "nikhil@sbi", "bank_name": "SBI"}]
                )
            return tbl

        mock_client.table.side_effect = table_side_effect

        with patch.object(flowpay_app, "supabase_client", return_value=mock_client):
            with self.client.session_transaction() as sess:
                sess["access_token"] = "test-token"
                sess["refresh_token"] = "test-refresh"
                sess["email"] = "nikhil@example.com"

            status_resp = self.client.get("/api/offline/status")
            self.assertEqual(status_resp.status_code, 200)
            self.assertFalse(status_resp.get_json()["available"])

            transfer_resp = self.client.post("/api/offline/transfer", json={"amount": "100"})
            self.assertEqual(transfer_resp.status_code, 503)
            self.assertTrue(transfer_resp.get_json()["unavailable"])

            for lang in ("en", "hi", "te", "ta"):
                i18n_resp = self.client.get(f"/api/i18n/{lang}")
                self.assertEqual(i18n_resp.status_code, 200)
                self.assertEqual(i18n_resp.get_json()["language"], lang)

            self.assertEqual(self.client.get("/merchant").status_code, 200)
            self.assertEqual(self.client.get("/support").status_code, 200)
            for route in ("/tap-to-pay", "/nearby", "/emergency", "/groups", "/reconcile", "/bills", "/ai", "/ai/voice", "/ai/fraud", "/ai/expenses", "/ai/chat", "/ai/offline", "/guide", "/settings", "/history"):
                self.assertEqual(self.client.get(route).status_code, 200)

            self.assertTrue(self.client.post("/api/ai/voice-parse", json={"transcript": "Pay 250 to rahul@flowpay"}).get_json()["understood"])
            self.assertIn("risk_level", self.client.post("/api/ai/fraud-check", json={"recipient_upi": "rahul@flowpay", "amount": "5500"}).get_json())
            self.assertTrue(self.client.get("/api/ai/expenses").get_json()["success"])
            self.assertTrue(self.client.get("/api/ai/offline-assistant").get_json()["success"])
            self.assertIn("reply", self.client.post("/api/ai/chat", json={"message": "What is my balance?"}).get_json())
            mock_client.rpc.return_value.execute.return_value = MagicMock(data=[{"full_name": "Rahul", "upi_id": "rahul@flowpay", "bank_name": "SBI"}])
            lookup_resp = self.client.get("/api/user/lookup?upi=rahul@flowpay")
            self.assertEqual(lookup_resp.status_code, 200)
            self.assertTrue(lookup_resp.get_json()["found"])

            qr_resp = self.client.get("/api/qr.svg?data=upi://pay?pa=rahul@flowpay")
            self.assertEqual(qr_resp.status_code, 200)
            self.assertIn(b"<svg", qr_resp.data)

            beacon_post = self.client.post("/api/offline/beacon")
            self.assertEqual(beacon_post.status_code, 200)
            self.assertTrue(beacon_post.get_json()["success"])
            beacon_get = self.client.get("/api/offline/beacon")
            self.assertEqual(beacon_get.status_code, 200)

            mock_client.rpc.return_value.execute.return_value = MagicMock(data=[{"full_name": "Rahul", "upi_id": "rahul@flowpay"}])
            rec_resp = self.client.get("/api/offline/receivers")
            self.assertEqual(rec_resp.status_code, 200)
            self.assertEqual(len(rec_resp.get_json()["receivers"]), 1)

            mock_client.rpc.return_value.execute.return_value = MagicMock(data={"balance": 5000.0})
            seed_resp = self.client.post("/api/offline/demo-seed")
            self.assertEqual(seed_resp.status_code, 200)
            self.assertTrue(seed_resp.get_json()["is_demo"])

            home_resp = self.client.get("/home")
            self.assertEqual(home_resp.status_code, 200)
            self.assertIn(b"5,000.00", home_resp.data)

            mock_client.rpc.return_value.execute.return_value = MagicMock(
                data={"id": "txn-1", "balance": 4800.0, "status": "offline_recorded"}
            )
            bill_resp = self.client.post("/api/bills/pay", json={
                "biller": "Mobile recharge - Airtel",
                "consumer_id": "9876543210",
                "amount": "200.00",
            })
            self.assertEqual(bill_resp.status_code, 200)
            self.assertEqual(bill_resp.get_json()["balance"], 4800.0)

            bad_bill = self.client.post("/api/bills/pay", json={
                "biller": "Mobile recharge - Jio",
                "consumer_id": "12345",
                "amount": "199.00",
            })
            self.assertEqual(bad_bill.status_code, 400)

            mock_client.rpc.return_value.execute.return_value = MagicMock(data={"status": "awaiting_receiver"})
            tap_resp = self.client.post("/api/offline/tap-send", json={
                "recipient_name": "Rahul",
                "recipient_upi": "rahul@flowpay",
                "amount": "150.00",
            })
            self.assertEqual(tap_resp.status_code, 200)
            self.assertTrue(tap_resp.get_json()["success"])


if __name__ == "__main__":
    unittest.main()
