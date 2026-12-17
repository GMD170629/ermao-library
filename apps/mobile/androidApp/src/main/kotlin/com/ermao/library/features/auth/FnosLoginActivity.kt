package com.ermao.library.features.auth

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import com.ermao.library.ui.components.BrandImage
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.webkit.WebChromeClient
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.ermao.library.R
import com.ermao.library.shared.modules.servers.infrastructure.FnosWebLoginCheck
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.ui.theme.WarmPageTheme
import com.ermao.library.ui.theme.WarmPageThemeValues

/** A private, transient browser. Only the OS cookie selection for the gateway is returned. */
class FnosLoginActivity : AppCompatActivity() {
    private var browser: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val base = (ServerBaseUrl.parse(intent.getStringExtra(ADDRESS).orEmpty()) as? ServerBaseUrlParseResult.Valid)?.baseUrl
        if (base == null || !base.isFnosGateway || !base.origin.startsWith("https://")) {
            finish()
            return
        }
        val cookies = CookieManager.getInstance()
        val loginUrl = base.origin + "/login"
        val check = FnosWebLoginCheck(base.value)
        val health = base.resolveApiPath("/api/health")
        var progress by mutableStateOf(0)
        var failed by mutableStateOf(false)
        var shownOrigin by mutableStateOf(base.origin)
        var desktop by mutableStateOf(false)
        fun submit(selected: String?) {
            if (isFinishing || browser == null) return
            if (selected.isNullOrBlank()) {
                Toast.makeText(this, R.string.mobile_fnos_sign_in, Toast.LENGTH_SHORT).show()
                return
            }
            setResult(Activity.RESULT_OK, Intent().putExtra(ADDRESS, base.value).putExtra(COOKIES, selected))
            finish()
        }
        fun reload(changeMode: Boolean) {
            failed = false
            if (changeMode) {
                desktop = !desktop
                val normal = WebSettings.getDefaultUserAgent(this)
                browser?.settings?.userAgentString = if (desktop) normal
                    .replaceBefore("AppleWebKit/", "Mozilla/5.0 (X11; Linux x86_64) ")
                    .replace(" Mobile ", " ") else normal
            }
            browser?.loadUrl(loginUrl)
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bounds = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bounds.left, bounds.top, bounds.right, bounds.bottom)
            insets
        }
        val controls = ComposeView(this)
        controls.setContent {
            WarmPageTheme {
                val theme = WarmPageThemeValues
                Surface(modifier = Modifier.fillMaxWidth(), color = theme.colors.canvas) {
                    Column(Modifier.padding(top = theme.spacing.one)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { finish() }) {
                                Icon(Icons.Outlined.Close, stringResource(R.string.cancel))
                            }
                            Row(
                                modifier = Modifier.weight(1f).padding(vertical = theme.spacing.one),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                            ) {
                                BrandImage(Modifier.size(theme.spacing.four))
                                Column(Modifier.padding(start = theme.spacing.one)) {
                                    Text(stringResource(R.string.mobile_fnos_title), style = theme.typography.headline)
                                    Text(
                                        shownOrigin, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        color = theme.colors.textSecondary, style = theme.typography.caption,
                                    )
                                }
                            }
                            Box {
                                var expanded by remember { mutableStateOf(false) }
                                IconButton(onClick = { expanded = true }) {
                                    Icon(Icons.Outlined.MoreVert, stringResource(R.string.mobile_fnos_browser))
                                }
                                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.mobile_fnos_done)) },
                                        onClick = { expanded = false; submit(cookies.getCookie(health)) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.mobile_fnos_reload)) },
                                        onClick = { expanded = false; reload(false) },
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(stringResource(if (desktop) R.string.mobile_fnos_phone else R.string.mobile_fnos_desktop))
                                        },
                                        onClick = { expanded = false; reload(true) },
                                    )
                                }
                            }
                        }
                        if (!failed && progress < 100) {
                            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                        }
                        if (failed) {
                            Text(
                                stringResource(R.string.mobile_fnos_load_failed),
                                modifier = Modifier.padding(horizontal = WarmPageThemeValues.spacing.two),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
        val page = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) { progress = newProgress }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    val uri = url.toUri()
                    if (uri.scheme == "https" && uri.host != null) {
                        shownOrigin = "https://" + uri.host + if (uri.port > 0) ":${uri.port}" else ""
                    }
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) failed = true
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (request.isForMainFrame) failed = true
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    request.url.scheme != "https"
            }
        }
        browser = page
        root.addView(controls, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(page, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
        cookies.setAcceptCookie(true)
        cookies.removeAllCookies {
            if (browser === page && !isFinishing) {
                WebStorage.getInstance().deleteAllData()
                page.doOnLayout { if (browser === page && !isFinishing) page.loadUrl(loginUrl) }
                lifecycleScope.launch {
                    repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        while (browser === page && !isFinishing) {
                            delay(750)
                            val header = cookies.getCookie(health) ?: continue
                            if (check.verify(header) && cookies.getCookie(health) == header) {
                                submit(header)
                                break
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        browser?.let {
            (it.parent as? android.view.ViewGroup)?.removeView(it)
            it.stopLoading()
            it.clearCache(true)
            it.destroy()
        }
        browser = null
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        super.onDestroy()
    }

    companion object {
        const val ADDRESS = "gatewayAddress"
        const val COOKIES = "gatewayCookies"
    }
}
