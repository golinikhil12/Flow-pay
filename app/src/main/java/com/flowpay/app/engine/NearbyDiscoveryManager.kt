package com.flowpay.app.engine

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

data class NearbyFlowPayDevice(
    val id: String,
    val displayName: String,
    val upiId: String,
    val transport: String, // "NFC", "BLE", "QR_HANDSHAKE"
    val isTrusted: Boolean
)

data class DiscoveryCapability(
    val bluetoothAvailable: Boolean,
    val bluetoothEnabled: Boolean,
    val hasScanPermission: Boolean,
    val message: String
)

/**
 * Discovers compatible nearby FlowPay devices over BLE / NFC / QR handshake.
 */
class NearbyDiscoveryManager(private val context: Context) {

    fun checkCapability(): DiscoveryCapability {
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = btManager?.adapter
        val hasPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val msg = when {
            adapter == null -> "Bluetooth hardware unavailable; use NFC or FlowPay QR handshake."
            !adapter.isEnabled -> "Enable Bluetooth to discover nearby FlowPay devices."
            !hasPerm -> "Grant Nearby/Bluetooth permission to scan for nearby FlowPay devices."
            else -> "Ready to discover nearby FlowPay devices."
        }
        return DiscoveryCapability(
            bluetoothAvailable = adapter != null,
            bluetoothEnabled = adapter?.isEnabled == true,
            hasScanPermission = hasPerm,
            message = msg
        )
    }
}
