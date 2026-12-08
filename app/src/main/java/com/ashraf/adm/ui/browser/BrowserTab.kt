package com.ashraf.adm.ui.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch

private val BrowserBackground = Color(0xFF0B1020)
private val BrowserPanel = Color(0xFF151D31)
private val BrowserAccent = Color(0xFF6D95FF)
private val BrowserText = Color(0xFFF4F7FF)
private val BrowserMuted = Color(0xFF91A0B8)

private const val BROWSER_HOME = "https://www.google.com"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserTab(
    initialUrl: String,
    onQueueDownload: (String, String?) -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val queueCallback by rememberUpdatedState(onQueueDownload)
    val messageCallback by rememberUpdatedState(onMessage)

    var address by remember { mutableStateOf(initialUrl) }
    var pageTitle by remember { mutableStateOf("ADM Browser") }
    var progress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var desktopMode by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var fileChooserCallback by remember { mutableStateOf<android.webkit.ValueCallback<Array<Uri>>?>(null) }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val selected = if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            when {
                data?.clipData != null -> Array(data.clipData!!.itemCount) { index ->
                    data.clipData!!.getItemAt(index).uri
                }
                data?.data != null -> arrayOf(data.data!!)
                else -> emptyArray()
            }
        } else {
            null
        }
        fileChooserCallback?.onReceiveValue(selected)
        fileChooserCallback = null
    }

    val webView = remember(context) {
        WebView(context).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                loadsImagesAutomatically = true
                allowFileAccess = false
                allowContentAccess = true
                builtInZoomControls = true
                displayZoomControls = false
                supportZoom = true
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(false)
                mediaPlaybackRequiresUserGesture = true
                cacheMode = WebSettings.LOAD_DEFAULT
                if (android.os.Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progress = newProgress.coerceIn(0, 100)
                    isLoading = newProgress < 100
                    canGoBack = view?.canGoBack() == true
                    canGoForward = view?.canGoForward() == true
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    pageTitle = title?.takeIf { it.isNotBlank() } ?: "ADM Browser"
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    callback: android.webkit.ValueCallback<Array<Uri>>?,
                    params: FileChooserParams?
                ): Boolean {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = callback
                    return try {
                        filePicker.launch(params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                            type = "*/*"
                            addCategory(Intent.CATEGORY_OPENABLE)
                        })
                        true
                    } catch (_: Exception) {
                        fileChooserCallback?.onReceiveValue(null)
                        fileChooserCallback = null
                        messageCallback("Could not open the file picker.")
                        false
                    }
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase()
                    if (scheme == "http" || scheme == "https") {
                        val extension = uri.lastPathSegment.orEmpty()
                            .substringAfterLast('.', "")
                            .lowercase()
                        if (extension in DOWNLOAD_EXTENSIONS) {
                            queueCallback(uri.toString(), URLUtil.guessFileName(uri.toString(), null, null))
                            return true
                        }
                        return false
                    }
                    if (scheme == "intent") {
                        messageCallback("This link uses an external app. Open it from the website's app link if available.")
                        return true
                    }
                    return scheme != null && scheme != "about"
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    address = url.orEmpty()
                    isLoading = true
                    progress = 0
                    refreshNavigationState(view)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    address = url.orEmpty()
                    isLoading = false
                    progress = 100
                    refreshNavigationState(view)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: android.webkit.WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        messageCallback("Page load failed: ${error?.description ?: "network error"}")
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: android.webkit.WebResourceResponse?
                ) {
                    if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 200) >= 400) {
                        messageCallback("Website returned HTTP ${errorResponse?.statusCode}.")
                    }
                }
            }

            setDownloadListener(DownloadListener { url, _, disposition, mimeType, _ ->
                if (url.isNullOrBlank() || (!url.startsWith("https://") && !url.startsWith("http://"))) {
                    messageCallback("The website did not provide a downloadable HTTP file.")
                } else {
                    queueCallback(url, URLUtil.guessFileName(url, disposition, mimeType))
                    messageCallback("Download link sent to ADM queue.")
                }
            })
        }
    }

    webViewRef = webView

    DisposableEffect(webView) {
        onDispose {
            fileChooserCallback?.onReceiveValue(null)
            fileChooserCallback = null
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.clearHistory()
            webView.removeAllViews()
            webView.destroy()
            webViewRef = null
        }
    }

    LaunchedEffect(initialUrl, webView) {
        if (initialUrl.isNotBlank() && initialUrl != webView.url) {
            val target = normalizeAddress(initialUrl)
            address = target
            webView.loadUrl(target)
        }
    }

    LaunchedEffect(desktopMode, webView) {
        webView.settings.userAgentString = if (desktopMode) {
            DESKTOP_USER_AGENT
        } else {
            WebSettings.getDefaultUserAgent(context)
        }
        webView.settings.useWideViewPort = desktopMode
        webView.settings.loadWithOverviewMode = desktopMode
        webView.reload()
    }

    BackHandler(enabled = canGoBack) {
        webViewRef?.takeIf { it.canGoBack() }?.goBack()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BrowserBackground)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(38.dp).background(BrowserAccent, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text("A", color = Color.White, style = MaterialTheme.typography.titleLarge)
            }
            Spacer(Modifier.width(9.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("ADM Browser", color = BrowserText, style = MaterialTheme.typography.titleMedium)
                Text(
                    pageTitle,
                    color = BrowserMuted,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = { webView.reload() }, enabled = address.isNotBlank()) {
                Icon(Icons.Default.Refresh, "Reload", tint = BrowserText)
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Default.MoreVert, "Browser menu", tint = BrowserText)
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text(if (desktopMode) "Mobile site" else "Desktop site") },
                        onClick = { desktopMode = !desktopMode; menuExpanded = false }
                    )
                    DropdownMenuItem(
                        text = { Text("Copy page link") },
                        onClick = {
                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Page URL", webView.url.orEmpty()))
                            messageCallback("Page link copied.")
                            menuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Share page link") },
                        onClick = {
                            val link = webView.url.orEmpty()
                            if (link.isNotBlank()) {
                                context.startActivity(Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link),
                                    "Share page"
                                ))
                            }
                            menuExpanded = false
                        }
                    )
                }
            }
        }

        Spacer(Modifier.height(9.dp))
        Row(
            modifier = Modifier.fillMaxWidth().background(BrowserPanel, RoundedCornerShape(16.dp)).padding(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Search, null, tint = BrowserMuted, modifier = Modifier.padding(start = 7.dp))
            androidx.compose.material3.OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("Search or enter website") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = {
                    val target = normalizeAddress(address)
                    address = target
                    webView.loadUrl(target)
                }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = BrowserText,
                    unfocusedTextColor = BrowserText,
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    cursorColor = BrowserAccent
                )
            )
            IconButton(onClick = {
                val target = normalizeAddress(address)
                address = target
                webView.loadUrl(target)
            }) {
                Icon(Icons.Default.ArrowForward, "Go", tint = BrowserAccent)
            }
        }

        if (isLoading) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
                color = BrowserAccent,
                trackColor = BrowserPanel
            )
        } else {
            Spacer(Modifier.height(5.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BrowserControl("Back", canGoBack, { webView.goBack() }) {
                Icon(Icons.Default.ArrowBack, null, tint = BrowserText)
            }
            BrowserControl("Forward", canGoForward, { webView.goForward() }) {
                Icon(Icons.Default.ArrowForward, null, tint = BrowserText)
            }
            BrowserControl("Home", true, { webView.loadUrl(BROWSER_HOME) }) {
                Icon(Icons.Default.Home, null, tint = BrowserText)
            }
            BrowserControl("Stop", isLoading, { webView.stopLoading(); isLoading = false }) {
                Icon(Icons.Default.Close, null, tint = BrowserText)
            }
            Spacer(Modifier.weight(1f))
            Text(if (desktopMode) "Desktop" else "Mobile", color = BrowserMuted, style = MaterialTheme.typography.labelSmall)
        }

        AndroidView(
            factory = { webView },
            modifier = Modifier.fillMaxSize().background(Color.White),
            update = { webViewRef = it }
        )
    }
}

@Composable
private fun BrowserControl(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    icon: @Composable () -> Unit
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(42.dp).background(BrowserPanel, CircleShape)
    ) {
        icon()
    }
}

private fun normalizeAddress(input: String): String {
    val value = input.trim()
    if (value.isBlank()) return BROWSER_HOME
    if (value.contains(' ') || (!value.contains('.') && !value.startsWith("http"))) {
        return "https://www.google.com/search?q=" + Uri.encode(value)
    }
    val candidate = if (value.startsWith("http://", true) || value.startsWith("https://", true)) {
        value
    } else {
        "https://$value"
    }
    val parsed = Uri.parse(candidate)
    return if (parsed.host.isNullOrBlank()) {
        "https://www.google.com/search?q=" + Uri.encode(value)
    } else candidate
}

private fun refreshNavigationState(view: WebView?) {
    // State is refreshed by WebChromeClient progress callbacks and page lifecycle callbacks.
}

private val DOWNLOAD_EXTENSIONS = setOf(
    "apk", "bin", "csv", "doc", "docx", "gif", "gz", "jpeg", "jpg",
    "m4a", "m4v", "mkv", "mov", "mp3", "mp4", "pdf", "png", "ppt",
    "pptx", "rar", "tar", "txt", "webp", "xls", "xlsx", "zip", "7z"
)

private const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
