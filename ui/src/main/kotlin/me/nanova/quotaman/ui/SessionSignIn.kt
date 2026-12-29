package me.nanova.quotaman.ui

import android.graphics.Color
import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
    val retry: (() -> Unit)? = if (connecting) null else ({
        signIn.captureSession(CookieManager.getInstance().getCookie(signIn.cookieUrl))?.let { header ->
            captured = header
            onCaptured(header, pageUrl)
        }
    })
    SignInSheet(provider, onCancel, error, retry) {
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
        if (connecting || (!ready || captured != null) && error == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ContainedLoadingIndicator()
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
    onRetry: (() -> Unit)? = null,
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
    SignInSheet(provider, onCancel, error, retry = onRetry) {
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
        }
        if (connecting || (!ready || url == null) && error == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ContainedLoadingIndicator()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SignInSheet(
    provider: Provider,
    onCancel: () -> Unit,
    error: String?,
    retry: (() -> Unit)?,
    content: @Composable BoxScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onCancel,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
        // Scrolling a login form must not drag away the sheet and clear its cookies.
        sheetGesturesEnabled = false,
        dragHandle = null,
        properties = ModalBottomSheetProperties(shouldDismissOnClickOutside = false),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        // The sheet needs the full window height to calculate its bottom anchor.
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.8f)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Sign in to ${provider.label}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(shapes = ButtonDefaults.shapes(), onClick = onCancel) { Text("Cancel") }
            }
            Box(Modifier.fillMaxWidth().weight(1f), content = content)
            if (error != null) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(error, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                    if (retry != null) TextButton(shapes = ButtonDefaults.shapes(), onClick = retry) { Text("Try again") }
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
