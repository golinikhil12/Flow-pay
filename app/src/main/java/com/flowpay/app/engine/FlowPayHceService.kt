package com.flowpay.app.engine

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import java.nio.charset.StandardCharsets

/**
 * Host Card Emulation (HCE) service for FlowPay Tap-to-Transfer.
 * Responds to FlowPay AID F0464C4F57504159. Returns UNAVAILABLE until an
 * authorized UPI Lite X / sponsor-bank PSP SDK is provisioned.
 */
class FlowPayHceService : HostApduService() {
    private val offlineProvider: OfflinePaymentProvider = UnprovisionedUpiLiteXProvider()

    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        if (commandApdu == null || commandApdu.size < 4) {
            return STATUS_FAILED
        }
        val statusPayload = if (offlineProvider.isAuthorizedIntegrationAvailable) {
            "FLOWPAY:READY:${offlineProvider.providerName}"
        } else {
            "FLOWPAY:OFFLINE_UNAVAILABLE"
        }
        return statusPayload.toByteArray(StandardCharsets.UTF_8) + STATUS_SUCCESS
    }

    override fun onDeactivated(reason: Int) {
        // Session ended cleanly
    }

    companion object {
        private val STATUS_SUCCESS = byteArrayOf(0x90.toByte(), 0x00.toByte())
        private val STATUS_FAILED = byteArrayOf(0x6F.toByte(), 0x00.toByte())
    }
}
