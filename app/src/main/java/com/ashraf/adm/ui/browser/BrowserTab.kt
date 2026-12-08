package com.ashraf.adm.ui.browser

import android.webkit.DownloadListener
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import android.webkit.URLUtil
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

private val BrowserBackground = Color(0xFF0B1020)
private val BrowserPanel = Color(0xFF151D31)
private val BrowserAccent = Color(0xFF5B8CFF)
private val BrowserText = Color(0xFFF4F7FF)
private val BrowserMuted = Color(0xFF91A0B8)

@Composable
fun BrowserTab(
    initialUrl: String,
    onQueueDownload: (String, String?) -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val queueCallback by rememberUpdatedState(onQueueDownload)
    val messageCallback by rememberUpdatedState(onMessage)
    var address by remember(initialUrl) { mutableStateOf(initialUrl) }
    var pageTitle by remember { mutableStateOf("ADM Browser") }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }

    val webView = remember(context) {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = true
            webChromeClient = object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView?, title: String?) {
                    pageTitle = title.orEmpty().ifBlank { "ADM Browser" }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?
                ): Boolean {
                    val target = request?.url?.toString().orEmpty()
                    val path = request?.url?.lastPathSegment.orEmpty().lowercase()
                    val downloadable = path.substringAfterLast('.', "")
                        .let { it in setOf("mp4", "m4v", "mkv", "mp3", "m4a", "zip", "rar", "7z", "pdf", "apk", "jpg", "jpeg", "png", "gif", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "bin") }
                    if (downloadable && (target.startsWith("https://") || target.startsWith("http://"))) {
                        queueCallback(target, URLUtil.guessFileName(target, null, null))
                        return true
                    }
                    return false
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    address = url.orEmpty()
                    canGoBack = view?.canGoBack() == true
                    canGoForward = view?.canGoForward() == true
                }
            }
            setDownloadListener(DownloadListener { url, _, contentDisposition, mimeType, _ ->
                if (url.isNullOrBlank() || !(url.startsWith("https://") || url.startsWith("http://"))) {
                    messageCallback("This page did not provide a downloadable HTTP file.")
                } else {
                    val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
                    queueCallback(url, name)
                }
            })
        }
    }

    DisposableEffect(webView) {
        onDispose {
            webView.stopLoading()
            webView.destroy()
        }
    }

    LaunchedEffect(initialUrl, webView) {
        val target = initialUrl.trim()
        if (target.isNotBlank()) {
            val normalized = if (target.startsWith("http://") || target.startsWith("https://")) target else "https://$target"
            address = normalized
            webView.loadUrl(normalized)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(BrowserBackground).padding(12.dp)
    ) {
        Text(pageTitle, color = BrowserText, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextField(
                value = address,
                onValueChange = { address = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("Enter website or file URL") },
                colors = TextFieldDefaults.colors(
                    focusedTextColor = BrowserText,
                    unfocusedTextColor = BrowserText,
                    focusedContainerColor = BrowserPanel,
                    unfocusedContainerColor = BrowserPanel
                )
            )
            Spacer(Modifier.width(6.dp))
            Button(onClick = {
                val target = address.trim()
                if (target.isBlank()) {
                    messageCallback("Enter a website URL first.")
                } else {
                    val normalized = if (target.startsWith("http://") || target.startsWith("https://")) target else "https://$target"
                    address = normalized
                    webView.loadUrl(normalized)
                }
            }) { Text("Go") }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { if (webView.canGoBack()) webView.goBack() }, enabled = canGoBack) { Text("Back") }
            OutlinedButton(onClick = { if (webView.canGoForward()) webView.goForward() }, enabled = canGoForward) { Text("Forward") }
            OutlinedButton(onClick = { webView.reload() }, enabled = address.isNotBlank()) { Text("Reload") }
        }
        Spacer(Modifier.height(8.dp))
        AndroidView(
            factory = { webView },
            modifier = Modifier.fillMaxSize().background(Color.White)
        )
    }
}
