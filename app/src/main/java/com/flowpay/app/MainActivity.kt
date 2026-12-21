package com.flowpay.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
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

        @JavascriptInterface
        fun saveOfflineTx(txJson: String) {
            val prefs = getSharedPreferences("flowpay_offline_native", MODE_PRIVATE)
            val arr = try {
                org.json.JSONArray(prefs.getString("pending_txs", "[]") ?: "[]")
            } catch (_: Exception) {
                org.json.JSONArray()
            }
            try {
                val obj = org.json.JSONObject(txJson)
                val next = org.json.JSONArray()
                next.put(obj)
                for (i in 0 until minOf(arr.length(), 49)) {
                    next.put(arr.get(i))
                }
                prefs.edit().putString("pending_txs", next.toString()).apply()
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun getPendingOfflineTxs(): String {
            val prefs = getSharedPreferences("flowpay_offline_native", MODE_PRIVATE)
            return prefs.getString("pending_txs", "[]") ?: "[]"
        }

        @JavascriptInterface
        fun retryOnline() {
            runOnUiThread {
                webViewRef?.let { wv ->
                    wv.settings.cacheMode = if (isNetworkAvailable(this@MainActivity)) {
                        WebSettings.LOAD_DEFAULT
                    } else {
                        WebSettings.LOAD_CACHE_ELSE_NETWORK
                    }
                    wv.loadUrl("https://flow-pay-sable.vercel.app")
                }
            }
        }
    }

    private fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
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
                            val container = FrameLayout(ctx)
                            val pullBanner = TextView(ctx).apply {
                                text = "Pull down to refresh"
                                setBackgroundColor(android.graphics.Color.parseColor("#EAF1FA"))
                                setTextColor(android.graphics.Color.parseColor("#123B70"))
                                textSize = 13f
                                setPadding(24, 18, 24, 18)
                                gravity = Gravity.CENTER
                                visibility = View.GONE
                            }
                            val wv = createConfiguredWebView(ctx, currentUrl) { failed ->
                                hasLoadError = failed
                            }.also { webViewRef = it }

                            var startY = 0f
                            var dragging = false
                            var readyToRefresh = false
                            wv.setOnTouchListener { view, event ->
                                when (event.actionMasked) {
                                    MotionEvent.ACTION_DOWN -> {
                                        startY = event.y
                                        dragging = view.scrollY == 0
                                        readyToRefresh = false
                                    }
                                    MotionEvent.ACTION_MOVE -> {
                                        if (dragging && view.scrollY == 0) {
                                            val dy = event.y - startY
                                            if (dy > 45f) {
                                                pullBanner.visibility = View.VISIBLE
                                                if (dy > 160f) {
                                                    readyToRefresh = true
                                                    pullBanner.text = "Release to refresh..."
                                                } else {
                                                    readyToRefresh = false
                                                    pullBanner.text = "Pull down to refresh"
                                                }
                                            }
                                        }
                                    }
                                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                        if (readyToRefresh) {
                                            pullBanner.text = "Refreshing..."
                                            wv.settings.cacheMode = if (isNetworkAvailable(ctx)) {
                                                WebSettings.LOAD_DEFAULT
                                            } else {
                                                WebSettings.LOAD_CACHE_ELSE_NETWORK
                                            }
                                            if (wv.url?.startsWith("file:///android_asset/") == true && isNetworkAvailable(ctx)) {
                                                wv.loadUrl(currentUrl)
                                            } else {
                                                wv.reload()
                                            }
                                        }
                                        pullBanner.postDelayed({ pullBanner.visibility = View.GONE }, 350)
                                        dragging = false
                                        readyToRefresh = false
                                    }
                                }
                                false
                            }

                            container.addView(wv, FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT,
                                FrameLayout.LayoutParams.MATCH_PARENT
                            ))
                            container.addView(pullBanner, FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT,
                                FrameLayout.LayoutParams.WRAP_CONTENT,
                                Gravity.TOP
                            ))
                            container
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
        context: Context,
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
            settings.cacheMode = if (isNetworkAvailable(context)) {
                WebSettings.LOAD_DEFAULT
            } else {
                WebSettings.LOAD_CACHE_ELSE_NETWORK
            }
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
                    view?.settings?.cacheMode = if (isNetworkAvailable(context)) {
                        WebSettings.LOAD_DEFAULT
                    } else {
                        WebSettings.LOAD_CACHE_ELSE_NETWORK
                    }
                    return false
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    onErrorState(false)
                    if (url != null && url.startsWith("https://") && isNetworkAvailable(context)) {
                        val offlinePrefs = getSharedPreferences("flowpay_offline_native", MODE_PRIVATE)
                        val pendingJson = offlinePrefs.getString("pending_txs", "[]") ?: "[]"
                        if (pendingJson != "[]" && pendingJson.length > 2) {
                            val escaped = org.json.JSONObject.quote(pendingJson)
                            view?.evaluateJavascript(
                                """
                                (function(){
                                  try {
                                    var items = JSON.parse($escaped);
                                    if (Array.isArray(items) && items.length) {
                                      var acct = document.body.dataset.accountKey || 'local-user';
                                      var qKey = 'flowpay:offline-requests:' + acct;
                                      var cur = JSON.parse(localStorage.getItem(qKey) || '[]');
                                      var merged = items.concat(cur);
                                      localStorage.setItem(qKey, JSON.stringify(merged.slice(0, 50)));
                                      if (window.FlowPayAutoReconcile && window.FlowPayAutoReconcile.syncNow) {
                                        window.FlowPayAutoReconcile.syncNow();
                                      }
                                    }
                                  } catch(e){}
                                })();
                                """.trimIndent(),
                                null
                            )
                            offlinePrefs.edit().putString("pending_txs", "[]").apply()
                        }
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        if (!isNetworkAvailable(context)) {
                            onErrorState(false)
                            view?.loadUrl("file:///android_asset/offline_tap.html")
                        } else {
                            onErrorState(true)
                        }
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
