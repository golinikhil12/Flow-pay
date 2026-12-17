package com.flowpay.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Store
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flowpay.app.engine.DynamicLimitManager
import com.flowpay.app.engine.FlowPayLanguage
import com.flowpay.app.engine.LocalizationManager
import com.flowpay.app.engine.NearbyDiscoveryManager
import com.flowpay.app.engine.NfcTapToTransferManager
import com.flowpay.app.engine.OfflinePaymentProvider
import com.flowpay.app.engine.TamperDetectionEngine
import com.flowpay.app.engine.UnprovisionedUpiLiteXProvider
import com.flowpay.app.ui.theme.PaytmBlue
import com.flowpay.app.ui.theme.PendingAmber
import com.flowpay.app.ui.theme.SuccessGreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineHubScreen(
    hasInternet: Boolean,
    onOpenSendMoney: () -> Unit,
    onOpenScanQr: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val provider: OfflinePaymentProvider = remember { UnprovisionedUpiLiteXProvider() }
    val nfcStatus = remember { NfcTapToTransferManager(context, provider).getStatus() }
    val discoveryCap = remember { NearbyDiscoveryManager(context).checkCapability() }
    val tamperResult = remember { TamperDetectionEngine().inspectDevice() }
    val limitOutcome = remember { DynamicLimitManager().check(100.0, 0.0) }
    var selectedLang by remember { mutableStateOf(FlowPayLanguage.ENGLISH) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("FlowPay Offline & Trust Hub", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = PaytmBlue.copy(alpha = 0.08f))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        val modeLabel = when {
                            hasInternet -> LocalizationManager.text(selectedLang, "mode_online")
                            provider.isAuthorizedIntegrationAvailable -> LocalizationManager.text(selectedLang, "mode_offline")
                            else -> LocalizationManager.text(selectedLang, "mode_offline_unavail")
                        }
                        Text(modeLabel, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = PaytmBlue)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (provider.isAuthorizedIntegrationAvailable) {
                                "Authorized provider: ${provider.providerName}"
                            } else {
                                "No authorized UPI Lite X / sponsor-bank PSP SDK is provisioned. Genuine offline transfers remain disabled."
                            },
                            fontSize = 13.sp
                        )
                    }
                }
            }

            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Nfc, contentDescription = null, tint = PaytmBlue)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("NFC Tap-to-Transfer & Nearby Discovery", fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("NFC Hardware: ${if (nfcStatus.isSupported) (if (nfcStatus.isEnabled) "Enabled" else "Disabled") else "Not available"}")
                        Text("Nearby Discovery: ${discoveryCap.message}", fontSize = 13.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onOpenScanQr, modifier = Modifier.weight(1f)) {
                                Text(LocalizationManager.text(selectedLang, "scan_pay"))
                            }
                            OutlinedButton(onClick = onOpenSendMoney, modifier = Modifier.weight(1f)) {
                                Text("Send / Voice")
                            }
                        }
                    }
                }
            }

            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Security, contentDescription = null, tint = if (tamperResult.isIntegrityClean) SuccessGreen else PendingAmber)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Tamper Detection & Offline Limits", fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("Integrity: ${tamperResult.summary}", fontSize = 13.sp)
                        Text("Dynamic Limits: Per-txn ₹500 · Cumulative ₹2,000 (${limitOutcome.reason})", fontSize = 13.sp)
                    }
                }
            }

            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Translate, contentDescription = null, tint = PaytmBlue)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Local Language Assistant", fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FlowPayLanguage.entries.forEach { lang ->
                                FilterChip(
                                    selected = selectedLang == lang,
                                    onClick = { selectedLang = lang },
                                    label = { Text(lang.nativeLabel, fontSize = 12.sp) }
                                )
                            }
                        }
                    }
                }
            }

            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Store, contentDescription = null, tint = PaytmBlue)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(LocalizationManager.text(selectedLang, "merchant_hub"), fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("Emergency Mode, Group Payments, and Merchant Offline Records are active in the database and ready for provider reconciliation.", fontSize = 13.sp)
                    }
                }
            }
        }
    }
}
