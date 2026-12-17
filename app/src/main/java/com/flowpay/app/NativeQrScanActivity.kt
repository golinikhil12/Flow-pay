package com.flowpay.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.flowpay.app.ui.screens.ScanQrScreen
import com.flowpay.app.ui.theme.FlowPayTheme

class NativeQrScanActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            FlowPayTheme(darkTheme = false) {
                ScanQrScreen(
                    onQrScanned = { raw ->
                        setResult(Activity.RESULT_OK, Intent().putExtra("qr_raw", raw))
                        finish()
                        true
                    },
                    onBack = {
                        setResult(Activity.RESULT_CANCELED)
                        finish()
                    }
                )
            }
        }
    }
}
