package me.nanova.quotaman.ui

import android.graphics.Color
import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import me.nanova.quotaman.domain.Provider
import me.nanova.quotaman.domain.SESSION_USER_AGENT
import me.nanova.quotaman.domain.WebSignIn
import me.nanova.quotaman.domain.captureSession
import me.nanova.quotaman.domain.pageFinished
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SessionSignIn(
    provider: Provider,
    signIn: WebSignIn,
    connecting: Boolean,
    error: String?,
    onCaptured: (String, String) -> Unit,
    onCancel: () -> Unit,
) {
    var ready by rememberSaveable { mutableStateOf(false) }
    var pageUrl by rememberSaveable { mutableStateOf(signIn.startUrl) }
    var prepared by rememberSaveable { mutableStateOf(false) }
    var captured by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(signIn.cookieUrl) {
        if (!prepared) {
            suspendCancellableCoroutine { continuation ->
                CookieManager.getInstance().removeAllCookies {
                    CookieManager.getInstance().flush()
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
            prepared = true
        }
        ready = true
    }
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        while (true) {
            delay(1_000)
            if (captured != null) break
            if (!signIn.pageFinished(pageUrl)) continue
            val header = signIn.captureSession(CookieManager.getInstance().getCookie(signIn.cookieUrl)) ?: continue
            captured = header
            onCaptured(header, pageUrl)
            break
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }
    }
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = { Text("Sign in to ${provider.label}") },
                    actions = { TextButton(onClick = onCancel) { Text("Cancel") } },
                )
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                if (ready) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { context ->
                            WebView(context).apply {
                                prepareSignInPage(this)
                                settings.userAgentString = SESSION_USER_AGENT
                                val cookies = CookieManager.getInstance()
                                cookies.setAcceptCookie(true)
                                cookies.setAcceptThirdPartyCookies(this, true)
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                        request.url?.scheme != "https"

                                    override fun onPageFinished(view: WebView, url: String?) {
                                        if (url != null) pageUrl = url
                                    }
                                }
                                loadUrl(pageUrl)
                            }
                        },
                        onRelease = WebView::destroy,
                    )
                }
                if (connecting || captured != null && error == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        LoadingIndicator()
                    }
                }
                error?.let { message ->
                    Column(Modifier.align(Alignment.BottomCenter).padding(16.dp)) {
                        Text(message, color = MaterialTheme.colorScheme.error)
                        TextButton(
                            onClick = {
                                val header = signIn.captureSession(CookieManager.getInstance().getCookie(signIn.cookieUrl))
                                    ?: return@TextButton
                                captured = header
                                onCaptured(header, pageUrl)
                            },
                            enabled = !connecting,
                        ) { Text("Try again") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun OAuthWebSignIn(
    provider: Provider,
    authorizationUrl: String?,
    connecting: Boolean,
    error: String?,
    onCancel: () -> Unit,
) {
    var ready by rememberSaveable { mutableStateOf(false) }
    var prepared by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!prepared) {
            suspendCancellableCoroutine { continuation ->
                CookieManager.getInstance().removeAllCookies {
                    CookieManager.getInstance().flush()
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
            prepared = true
        }
        ready = true
    }
    DisposableEffect(Unit) {
        onDispose {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }
    }
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = { Text("Sign in to ${provider.label}") },
                    actions = { TextButton(onClick = onCancel) { Text("Cancel") } },
                )
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                val url = authorizationUrl
                if (ready && url != null) {
                    key(url) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { context ->
                                WebView(context).apply {
                                    prepareSignInPage(this)
                                    settings.userAgentString = SESSION_USER_AGENT
                                    val cookies = CookieManager.getInstance()
                                    cookies.setAcceptCookie(true)
                                    cookies.setAcceptThirdPartyCookies(this, true)
                                    webViewClient = OAuthWebClient()
                                    loadUrl(url, mapOf("X-Requested-With" to ""))
                                }
                            },
                            onRelease = WebView::destroy,
                        )
                    }
                } else if (error == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        LoadingIndicator()
                    }
                }
                if (connecting) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        LoadingIndicator()
                    }
                }
                error?.let { message ->
                    Text(
                        message,
                        Modifier.align(Alignment.BottomCenter).padding(16.dp),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

private fun prepareSignInPage(webView: WebView) {
    webView.setBackgroundColor(Color.WHITE)
    webView.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        if (Build.VERSION.SDK_INT >= 33) {
            isAlgorithmicDarkeningAllowed = false
        } else if (Build.VERSION.SDK_INT >= 29) {
            @Suppress("DEPRECATION")
            forceDark = WebSettings.FORCE_DARK_OFF
        }
    }
}

private class OAuthWebClient : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) return false
        val host = request.url?.host?.lowercase()
        if (host == "localhost" || host == "127.0.0.1") return false
        return request.url?.scheme != "https"
    }
}
