package com.flowpay.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.flowpay.app.ui.theme.FlowPayTheme
import com.flowpay.app.ui.theme.PaytmBlue

class MainActivity : ComponentActivity() {

    private var webViewRef: WebView? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, data)
        filePathCallback?.onReceiveValue(uris)
        filePathCallback = null
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ -> }

    private val qrScanLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val raw = result.data?.getStringExtra("qr_raw").orEmpty()
            if (raw.isNotEmpty()) {
                val escaped = org.json.JSONObject.quote(raw)
                webViewRef?.post {
                    webViewRef?.evaluateJavascript("window.onFlowPayQrScanned && window.onFlowPayQrScanned($escaped);", null)
                }
            }
        }
    }

    private val voiceLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val text = matches?.firstOrNull().orEmpty()
            if (text.isNotEmpty()) {
                val escaped = org.json.JSONObject.quote(text)
                webViewRef?.post {
                    webViewRef?.evaluateJavascript("window.onFlowPayVoiceResult && window.onFlowPayVoiceResult($escaped);", null)
                }
            }
        }
    }

    inner class FlowPayJsBridge {
        @JavascriptInterface
        fun openNativeQrScanner() {
            runOnUiThread {
                qrScanLauncher.launch(Intent(this@MainActivity, NativeQrScanActivity::class.java))
            }
        }

        @JavascriptInterface
        fun openNativeVoice() {
            runOnUiThread {
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Say e.g. Pay 250 to rahul@flowpay")
                }
                try {
                    voiceLauncher.launch(intent)
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Voice input not available on this device.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        val needed = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }

        val prefs = getSharedPreferences("flowpay_web_shell", MODE_PRIVATE)
        val productionUrl = "https://flow-pay-sable.vercel.app"
        val savedUrl = prefs.getString("server_url", null)
        val defaultUrl = if (savedUrl.isNullOrBlank() || savedUrl.startsWith("http://192.168.")) {
            prefs.edit().putString("server_url", productionUrl).apply()
            productionUrl
        } else {
            savedUrl
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val wv = webViewRef
                if (wv != null && wv.canGoBack()) {
                    wv.goBack()
                } else {
                    finish()
                }
            }
        })

        setContent {
            var currentUrl by remember { mutableStateOf(defaultUrl) }
            var hasLoadError by remember { mutableStateOf(false) }

            FlowPayTheme(darkTheme = false) {
                Box(modifier = Modifier.fillMaxSize()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            createConfiguredWebView(ctx, currentUrl) { failed ->
                                hasLoadError = failed
                            }.also { webViewRef = it }
                        }
                    )

                    if (hasLoadError) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(16.dp)
                                .fillMaxWidth(),
                            color = Color.White,
                            shadowElevation = 6.dp,
                            shape = MaterialTheme.shapes.medium
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text("Could not reach FlowPay server at $currentUrl", color = PaytmBlue)
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            hasLoadError = false
                                            webViewRef?.reload()
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Default.Refresh, contentDescription = null)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Retry")
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            showUrlDialog(currentUrl) { newUrl ->
                                                prefs.edit().putString("server_url", newUrl).apply()
                                                currentUrl = newUrl
                                                hasLoadError = false
                                                webViewRef?.loadUrl(newUrl)
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Default.Settings, contentDescription = null)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Set URL")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(
        context: android.content.Context,
        startUrl: String,
        onErrorState: (Boolean) -> Unit
    ): WebView {
        return WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            clearCache(true)
            addJavascriptInterface(FlowPayJsBridge(), "FlowPayAndroid")

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase() ?: ""
                    if (scheme == "upi" || scheme == "intent" || scheme == "flowpay") {
                        return try {
                            startActivity(Intent(Intent.ACTION_VIEW, uri))
                            true
                        } catch (_: Exception) {
                            Toast.makeText(context, "No UPI app found on this device.", Toast.LENGTH_SHORT).show()
                            true
                        }
                    }
                    return false
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    onErrorState(false)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        onErrorState(true)
                    }
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.grant(request.resources)
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback
                    return try {
                        val intent = fileChooserParams?.createIntent() ?: return false
                        fileChooserLauncher.launch(intent)
                        true
                    } catch (_: Exception) {
                        this@MainActivity.filePathCallback = null
                        false
                    }
                }
            }

            loadUrl(startUrl)
        }
    }

    private fun showUrlDialog(currentUrl: String, onSave: (String) -> Unit) {
        val input = EditText(this).apply { setText(currentUrl) }
        AlertDialog.Builder(this)
            .setTitle("FlowPay Server URL")
            .setMessage("Enter your Wi-Fi URL (http://192.168.31.2:5000) or live HTTPS URL:")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val cleaned = input.text.toString().trim().ifBlank { currentUrl }
                onSave(cleaned)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
