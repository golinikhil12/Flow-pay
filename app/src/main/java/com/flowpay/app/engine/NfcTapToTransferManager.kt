package com.flowpay.app.engine

import android.content.Context
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.nfc.tech.Ndef
import java.nio.charset.StandardCharsets

data class NfcHardwareStatus(
    val isSupported: Boolean,
    val isEnabled: Boolean,
    val isAuthorizedProviderActive: Boolean
)

/**
 * Handles FlowPay Tap-to-Transfer NFC hardware checks, NDEF payload parsing,
 * and ISO-DEP APDU exchange when an authorized offline payment provider is active.
 */
class NfcTapToTransferManager(
    private val context: Context,
    private val offlineProvider: OfflinePaymentProvider
) {
    fun getStatus(): NfcHardwareStatus {
        val adapter = NfcAdapter.getDefaultAdapter(context)
        return NfcHardwareStatus(
            isSupported = adapter != null,
            isEnabled = adapter?.isEnabled == true,
            isAuthorizedProviderActive = offlineProvider.isAuthorizedIntegrationAvailable
        )
    }

    fun buildPaymentNdefMessage(receiverUpi: String, receiverName: String, amount: String, nonce: String): NdefMessage {
        val uri = "flowpay://tap?pa=$receiverUpi&pn=$receiverName&am=$amount&nonce=$nonce"
        val record = NdefRecord.createUri(uri)
        return NdefMessage(arrayOf(record))
    }

    fun readTagPayload(tag: Tag): String? {
        val ndef = Ndef.get(tag)
        if (ndef != null) {
            return runCatching {
                ndef.connect()
                val msg = ndef.ndefMessage ?: ndef.cachedNdefMessage
                ndef.close()
                msg?.records?.firstOrNull()?.payload?.let { bytes ->
                    String(bytes, StandardCharsets.UTF_8)
                }
            }.getOrNull()
        }
        val isoDep = IsoDep.get(tag) ?: return null
        return runCatching {
            isoDep.connect()
            // SELECT AID F0464C4F57504159
            val selectApdu = byteArrayOf(
                0x00, 0xA4.toByte(), 0x04, 0x00, 0x08,
                0xF0.toByte(), 0x46, 0x4C, 0x4F, 0x57, 0x50, 0x41, 0x59
            )
            val response = isoDep.transceive(selectApdu)
            isoDep.close()
            String(response, StandardCharsets.UTF_8)
        }.getOrNull()
    }
}
