package com.amplayer.navidrome.ui.plugin

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Message
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiProgressRing
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.source.PluginWebAuthSessionMetadata
import com.amplayer.navidrome.core.source.PluginWebAuthSpec
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiTheme

/**
 * Result of inspecting isolated WebView cookies against [PluginWebAuthSpec].
 */
internal data class ExtractedWebAuthCookies(
    val cookiesByDomain: Map<String, Map<String, String>>,
    val rawCookieHeader: String,
    val hasRequiredCookies: Boolean,
)

/**
 * Pure helper parsing raw `CookieManager.getCookie` strings across candidate domains and filtering
 * according to [PluginWebAuthSpec.captureCookies] / [PluginWebAuthSpec.requiredCookies].
 */
internal fun extractWebAuthCookiesFromSnapshot(
    spec: PluginWebAuthSpec,
    rawCookiesByUrl: Map<String, String?>,
): ExtractedWebAuthCookies {
    val allowedCapture = spec.captureCookies
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet()
    val required = spec.requiredCookies
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet()
    val effectiveAllowSet = if (allowedCapture.isNotEmpty()) allowedCapture + required else emptySet()

    val cookiesByDomain = LinkedHashMap<String, LinkedHashMap<String, String>>()
    val mergedFlat = LinkedHashMap<String, String>()

    for ((url, rawHeader) in rawCookiesByUrl) {
        if (rawHeader.isNullOrBlank()) continue
        val domainKey = normalizeCookieDomainKey(url)
        val domainMap = cookiesByDomain.getOrPut(domainKey) { LinkedHashMap() }
        for (pair in rawHeader.split(';')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val name = pair.substring(0, idx).trim()
            val value = pair.substring(idx + 1).trim()
            if (name.isEmpty() || value.isEmpty()) continue
            if (effectiveAllowSet.isNotEmpty() && name !in effectiveAllowSet) continue
            domainMap[name] = value
            mergedFlat[name] = value
        }
    }

    val cleanedByDomain = cookiesByDomain.filterValues { it.isNotEmpty() }
    val hasRequired = when {
        required.isNotEmpty() -> required.all { !mergedFlat[it].isNullOrBlank() }
        allowedCapture.isNotEmpty() -> allowedCapture.any { !mergedFlat[it].isNullOrBlank() }
        else -> mergedFlat.isNotEmpty()
    }
    val rawHeader = mergedFlat.entries.joinToString("; ") { (k, v) -> "$k=$v" }
    return ExtractedWebAuthCookies(
        cookiesByDomain = cleanedByDomain,
        rawCookieHeader = rawHeader,
        hasRequiredCookies = hasRequired,
    )
}

internal fun buildWebAuthCookieProbeUrls(
    spec: PluginWebAuthSpec,
    currentUrl: String?,
): List<String> = buildList {
    currentUrl?.trim()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }?.let(::add)
    add(spec.loginUrl.trim())
    for (rawDomain in spec.cookieDomains) {
        val cleaned = rawDomain.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .trimStart('.')
            .substringBefore('/')
        if (cleaned.isNotEmpty()) {
            add("https://$cleaned/")
        }
    }
}.distinct()

private fun normalizeCookieDomainKey(url: String): String = runCatching {
    URI(url).host?.lowercase()?.takeIf { it.isNotBlank() }
}.getOrNull() ?: url.removePrefix("https://").removePrefix("http://").substringBefore('/').lowercase()

private val WEBVIEW_WV_MARKER_REGEX = Regex(";\\s*wv(?=\\s*[;)])", RegexOption.IGNORE_CASE)
private val WEBVIEW_VERSION_TOKEN_REGEX = Regex("\\bVersion/\\d+(?:\\.\\d+)*\\s+", RegexOption.IGNORE_CASE)
private val MULTI_SPACE_REGEX = Regex("\\s{2,}")

/**
 * Strips Android WebView's embedded `; wv` and legacy `Version/4.0` markers from a default
 * system WebView `User-Agent` so OAuth/SSO providers accept sign-in as a standard mobile browser
 * and downstream plugin HTTP calls share the exact same client identity.
 */
internal fun sanitizeWebViewUserAgent(rawUserAgent: String?): String? {
    val trimmed = rawUserAgent?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val cleaned = trimmed
        .replace(WEBVIEW_WV_MARKER_REGEX, "")
        .replace(WEBVIEW_VERSION_TOKEN_REGEX, "")
        .replace(MULTI_SPACE_REGEX, " ")
        .trim()
    return cleaned.takeIf { it.isNotEmpty() }
}

/**
 * Formats an RFC 9110 `Accept-Language` value matching the active app locale so WebView login
 * and subsequent plugin upstream HTTP calls report consistent language preferences.
 */
internal fun buildWebAuthAcceptLanguage(locale: Locale = Locale.getDefault()): String {
    val tag = locale.toLanguageTag().trim().takeIf { it.isNotEmpty() && it != "und" } ?: "en-US"
    val primary = tag.substringBefore('-').lowercase(Locale.ROOT)
    return buildList {
        add(tag)
        if (primary.isNotEmpty() && !primary.equals(tag, ignoreCase = true)) {
            add("$primary;q=0.9")
        }
        if (primary != "en") {
            add("en-US;q=0.8")
            add("en;q=0.7")
        }
    }.joinToString(",")
}

/**
 * Evaluates whether [currentUrl] satisfies any declared [PluginWebAuthSpec.successUrlPatterns].
 * Returns `true` when [patterns] is empty. Supports `*` wildcards as well as URL prefix or
 * host/substring matching (case-insensitive).
 */
internal fun matchesWebAuthSuccessUrl(
    currentUrl: String?,
    patterns: List<String>,
): Boolean {
    val activePatterns = patterns.map { it.trim() }.filter { it.isNotEmpty() }
    if (activePatterns.isEmpty()) return true
    val url = currentUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val parsed = runCatching { URI(url) }.getOrNull()
    val hostAndPath = parsed?.host?.let { h ->
        val path = parsed.rawPath.orEmpty().ifEmpty { "/" }
        "$h$path"
    }
    return activePatterns.any { pattern ->
        if ('*' in pattern) {
            val regex = buildWildcardPatternRegex(pattern)
            regex.matches(url) || (hostAndPath != null && regex.matches(hostAndPath))
        } else if (pattern.startsWith("http://", ignoreCase = true) ||
            pattern.startsWith("https://", ignoreCase = true)
        ) {
            url.startsWith(pattern, ignoreCase = true)
        } else {
            url.contains(pattern, ignoreCase = true)
        }
    }
}

private fun buildWildcardPatternRegex(pattern: String): Regex {
    val escaped = pattern.split('*').joinToString(".*") { Regex.escape(it) }
    return Regex("^$escaped$", RegexOption.IGNORE_CASE)
}

/**
 * Returns whether automatic cookie capture is permitted for [currentUrl] under [spec].
 * Manual user-triggered extraction always bypasses this check.
 */
internal fun shouldAutoCaptureWebAuth(
    spec: PluginWebAuthSpec,
    currentUrl: String?,
): Boolean = spec.autoCapture && matchesWebAuthSuccessUrl(currentUrl, spec.successUrlPatterns)

/**
 * Purges all WebView cookies and web storage asynchronously and delays initial [loadUrl] until
 * [removeAllCookies] invokes its completion callback, preventing stale cookies from racing initial
 * navigation.
 */
internal fun purgeCookiesThenLoadLoginUrl(
    loginUrl: String,
    removeAllCookies: (onRemoved: () -> Unit) -> Unit,
    flushCookies: () -> Unit,
    clearWebStorage: () -> Unit,
    isWebViewAlive: () -> Boolean,
    onCookiesPurged: () -> Unit,
    loadUrl: (String) -> Unit,
) {
    runCatching { clearWebStorage() }
    val loaded = AtomicBoolean(false)
    val proceed: () -> Unit = {
        if (loaded.compareAndSet(false, true)) {
            runCatching { flushCookies() }
            onCookiesPurged()
            if (isWebViewAlive()) {
                loadUrl(loginUrl)
            }
        }
    }
    val scheduled = runCatching {
        removeAllCookies(proceed)
    }.isSuccess
    if (!scheduled) {
        proceed()
    }
}

/**
 * Tracks automatic WebView cookie submission state so a rejected pre-login cookie capture
 * (`loggedIn == false`) resets [autoCaptured] to `false` without endlessly re-submitting the exact
 * same rejected `(url, cookieHeader)` snapshot before navigation or cookies change.
 */
internal class WebAuthAutoCaptureGate {
    var autoCaptured: Boolean = false
        private set

    private var lastRejectedUrl: String? = null
    private var lastRejectedCookieHeader: String? = null

    fun tryAcquireSubmit(
        manualTrigger: Boolean,
        currentUrl: String?,
        rawCookieHeader: String,
    ): Boolean {
        if (manualTrigger) {
            autoCaptured = true
            return true
        }
        if (autoCaptured) {
            return false
        }
        if (lastRejectedCookieHeader != null &&
            lastRejectedCookieHeader == rawCookieHeader &&
            lastRejectedUrl == currentUrl
        ) {
            return false
        }
        autoCaptured = true
        return true
    }

    fun onSubmitResolved(
        loggedIn: Boolean,
        submittedUrl: String?,
        submittedCookieHeader: String,
    ) {
        if (loggedIn) {
            autoCaptured = true
            lastRejectedUrl = null
            lastRejectedCookieHeader = null
        } else {
            autoCaptured = false
            lastRejectedUrl = submittedUrl
            lastRejectedCookieHeader = submittedCookieHeader.takeIf { it.isNotEmpty() }
        }
    }

    fun onReload() {
        autoCaptured = false
        lastRejectedUrl = null
        lastRejectedCookieHeader = null
    }
}

/**
 * Isolated WebView login host rendered strictly with Mochi Compose chrome (zero Material 3).
 *
 * Clears all WebView cookies and web storage both before loading [spec.loginUrl] (waiting for the
 * async `removeAllCookies` callback) and immediately upon disposal so credentials never leak across
 * plugins or linger after sign-in completes.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
internal fun PluginWebViewAuthPane(
    pluginId: String,
    spec: PluginWebAuthSpec,
    isSubmitting: Boolean,
    errorMessage: String?,
    onCaptureCookies: (
        cookiesByDomain: Map<String, Map<String, String>>,
        rawCookieHeader: String,
        sessionMetadata: PluginWebAuthSessionMetadata,
        onCaptureResult: (loggedIn: Boolean) -> Unit,
    ) -> Unit,
    onMissingCookies: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    var currentUrl by remember(pluginId, spec.loginUrl) { mutableStateOf(spec.loginUrl) }
    var loadProgress by remember(pluginId) { mutableIntStateOf(0) }
    var isLoading by remember(pluginId) { mutableStateOf(true) }
    var canGoBack by remember(pluginId) { mutableStateOf(false) }
    var initialCookiesPurged by remember(pluginId, spec.loginUrl) { mutableStateOf(false) }
    var pageLoadError by remember(pluginId, spec.loginUrl) { mutableStateOf<String?>(null) }
    val captureGate = remember(pluginId, spec.loginUrl) { WebAuthAutoCaptureGate() }
    var webViewRef by remember(pluginId) { mutableStateOf<WebView?>(null) }
    var effectiveUserAgent by remember(pluginId, spec.userAgent) {
        mutableStateOf(spec.userAgent?.trim()?.takeIf { it.isNotEmpty() })
    }

    val latestOnCapture by rememberUpdatedState(onCaptureCookies)
    val latestOnMissing by rememberUpdatedState(onMissingCookies)
    val latestIsSubmitting by rememberUpdatedState(isSubmitting)

    fun readAndMaybeSubmit(manualTrigger: Boolean) {
        if (!initialCookiesPurged || latestIsSubmitting) return
        val activeUrl = webViewRef?.url ?: currentUrl
        if (!manualTrigger && !shouldAutoCaptureWebAuth(spec, activeUrl)) {
            return
        }
        val cm = CookieManager.getInstance()
        cm.flush()
        val urls = buildWebAuthCookieProbeUrls(spec, activeUrl)
        val rawMap = LinkedHashMap<String, String?>(urls.size)
        for (url in urls) {
            rawMap[url] = cm.getCookie(url)
        }
        val extracted = extractWebAuthCookiesFromSnapshot(spec, rawMap)
        if (extracted.hasRequiredCookies) {
            if (captureGate.tryAcquireSubmit(
                    manualTrigger = manualTrigger,
                    currentUrl = activeUrl,
                    rawCookieHeader = extracted.rawCookieHeader,
                )
            ) {
                val metadata = PluginWebAuthSessionMetadata(
                    userAgent = effectiveUserAgent
                        ?: sanitizeWebViewUserAgent(runCatching { webViewRef?.settings?.userAgentString }.getOrNull()),
                    acceptLanguage = buildWebAuthAcceptLanguage(),
                )
                latestOnCapture(
                    extracted.cookiesByDomain,
                    extracted.rawCookieHeader,
                    metadata,
                ) { loggedIn ->
                    captureGate.onSubmitResolved(
                        loggedIn = loggedIn,
                        submittedUrl = activeUrl,
                        submittedCookieHeader = extracted.rawCookieHeader,
                    )
                }
            }
        } else if (manualTrigger) {
            latestOnMissing()
        }
    }

    // Clear WebView session state on disposal so cookies never leak to another plugin.
    DisposableEffect(pluginId) {
        onDispose {
            val view = webViewRef
            webViewRef = null
            runCatching {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
            }
            if (view != null) {
                runCatching {
                    view.stopLoading()
                    view.clearHistory()
                    view.clearCache(true)
                    view.loadUrl("about:blank")
                    view.destroy()
                }
            }
        }
    }

    val containerShape = remember { MochiRoundedRectangle(20.dp) }
    val toolbarShape = remember { MochiRoundedRectangle(18.dp) }
    val displayHost = remember(currentUrl) {
        runCatching { URI(currentUrl).host?.takeIf { it.isNotBlank() } }.getOrNull() ?: currentUrl
    }

    Column(
        modifier = modifier.fillMaxSize().testTag("plugin_auth_web_pane").automationTarget("servers.plugin.auth.web.pane"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Mochi top browser control bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(toolbarShape)
                .background(
                    if (colors.isOled) colors.surfaceElevated else colors.surfaceCard,
                    toolbarShape,
                )
                .border(0.6.dp, colors.separatorHairline.copy(alpha = 0.45f), toolbarShape)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WeiloMochiIconButton(
                onClick = { webViewRef?.goBack() },
                contentDescription = stringResource(R.string.server_settings_back),
                enabled = canGoBack && !isSubmitting,
                size = 34.dp,
                style = MochiButtonStyle.Tonal,
            ) {
                WeiloMochiIcon(
                    spec = WeiloMochiIcons.ChevronBack,
                    size = 16.dp,
                    tint = if (canGoBack) colors.labelPrimary else colors.labelTertiary,
                )
            }
            WeiloMochiIconButton(
                onClick = {
                    captureGate.onReload()
                    pageLoadError = null
                    webViewRef?.reload()
                },
                contentDescription = stringResource(R.string.plugin_auth_web_reload),
                enabled = !isSubmitting && initialCookiesPurged,
                size = 34.dp,
                style = MochiButtonStyle.Tonal,
            ) {
                WeiloMochiIcon(
                    spec = WeiloMochiIcons.Reload,
                    size = 16.dp,
                    tint = colors.labelPrimary,
                )
            }
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (isLoading) {
                    WeiloMochiProgressRing(
                        progress = if (loadProgress in 1..99) loadProgress / 100f else null,
                        size = 16.dp,
                        strokeWidth = 2.dp,
                    )
                } else {
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.ShieldCheckmark,
                        selected = true,
                        size = 15.dp,
                        tint = colors.brandPrimary,
                    )
                }
                Text(
                    text = displayHost,
                    style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.Medium),
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            WeiloMochiButton(
                onClick = { readAndMaybeSubmit(manualTrigger = true) },
                enabled = !isSubmitting && initialCookiesPurged,
                loading = isSubmitting,
                style = MochiButtonStyle.Filled,
                minHeight = 34.dp,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.testTag("plugin_auth_web_capture_btn").automationTarget("servers.plugin.auth.web.capture", enabled = !isSubmitting && initialCookiesPurged),
            ) {
                Text(
                    text = if (isSubmitting) {
                        stringResource(R.string.plugin_auth_web_capturing)
                    } else {
                        stringResource(R.string.plugin_auth_web_capture)
                    },
                    style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                )
            }
        }

        // Isolation hint or error notice
        val displayedError = errorMessage?.takeIf { it.isNotBlank() } ?: pageLoadError
        if (!displayedError.isNullOrBlank()) {
            WeiloMochiTipBanner(
                title = displayedError,
                tone = WeiloTipBannerTone.Warning,
            )
        } else {
            Text(
                text = spec.hint?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.plugin_auth_web_isolated_note),
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }

        // Isolated WebView inside Mochi rounded container
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(containerShape)
                .background(colors.surfaceCard, containerShape)
                .border(0.6.dp, colors.separatorHairline.copy(alpha = 0.45f), containerShape),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val cm = CookieManager.getInstance()
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        // Prevent enclosing MochiSheet vertical drag from stealing WebView scrolling.
                        setOnTouchListener { v, event ->
                            if (event.actionMasked == MotionEvent.ACTION_DOWN ||
                                event.actionMasked == MotionEvent.ACTION_MOVE
                            ) {
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                            }
                            false
                        }
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            @Suppress("DEPRECATION")
                            databaseEnabled = true
                            cacheMode = WebSettings.LOAD_NO_CACHE
                            allowFileAccess = false
                            allowContentAccess = false
                            @Suppress("DEPRECATION")
                            savePassword = false
                            @Suppress("DEPRECATION")
                            saveFormData = false
                            useWideViewPort = true
                            loadWithOverviewMode = true
                            setSupportMultipleWindows(true)
                            javaScriptCanOpenWindowsAutomatically = true
                            val resolvedUa = spec.userAgent?.trim()?.takeIf { it.isNotEmpty() }
                                ?: sanitizeWebViewUserAgent(userAgentString)
                            if (resolvedUa != null) {
                                userAgentString = resolvedUa
                                effectiveUserAgent = resolvedUa
                            }
                        }
                        val hostWebView = this
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                                isLoading = newProgress < 100
                            }

                            override fun onCreateWindow(
                                view: WebView?,
                                isDialog: Boolean,
                                isUserGesture: Boolean,
                                resultMsg: Message?,
                            ): Boolean {
                                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                                val popupProxy = WebView(ctx).apply {
                                    var forwarded = false
                                    fun forwardAndDestroy(popupView: WebView?, rawUrl: String?) {
                                        if (forwarded) return
                                        val target = rawUrl?.trim()?.takeIf { it.isNotEmpty() }
                                        if (target.equals("about:blank", ignoreCase = true)) return
                                        forwarded = true
                                        val scheme = target?.let { runCatching { URI(it).scheme?.lowercase(Locale.ROOT) }.getOrNull() }
                                        if ((scheme == "http" || scheme == "https") &&
                                            target != null &&
                                            webViewRef === hostWebView
                                        ) {
                                            hostWebView.loadUrl(target)
                                        }
                                        runCatching {
                                            popupView?.stopLoading()
                                            popupView?.destroy()
                                        }
                                    }
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            popupView: WebView?,
                                            request: WebResourceRequest?,
                                        ): Boolean {
                                            forwardAndDestroy(popupView, request?.url?.toString())
                                            return true
                                        }

                                        override fun onPageStarted(
                                            popupView: WebView?,
                                            url: String?,
                                            favicon: Bitmap?,
                                        ) {
                                            forwardAndDestroy(popupView, url)
                                        }

                                        override fun onReceivedError(
                                            popupView: WebView?,
                                            request: WebResourceRequest?,
                                            error: WebResourceError?,
                                        ) {
                                            if (request?.isForMainFrame == true && !forwarded) {
                                                forwarded = true
                                                runCatching {
                                                    popupView?.stopLoading()
                                                    popupView?.destroy()
                                                }
                                            }
                                        }
                                    }
                                }
                                transport.webView = popupProxy
                                resultMsg.sendToTarget()
                                return true
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val scheme = request?.url?.scheme?.lowercase(Locale.ROOT)
                                // Keep HTTP/HTTPS navigation inside WebView; block custom/file intents.
                                return scheme != "http" && scheme != "https"
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                isLoading = true
                                pageLoadError = null
                                if (!url.isNullOrBlank()) currentUrl = url
                                canGoBack = view?.canGoBack() == true
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?,
                            ) {
                                if (request?.isForMainFrame == true) {
                                    val detail = error?.description?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                                        ?: "ERR_${error?.errorCode ?: -1}"
                                    pageLoadError = context.getString(R.string.plugin_auth_web_load_failed, detail)
                                    isLoading = false
                                }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                isLoading = false
                                if (!url.isNullOrBlank()) currentUrl = url
                                canGoBack = view?.canGoBack() == true
                                readAndMaybeSubmit(manualTrigger = false)
                            }

                            override fun doUpdateVisitedHistory(
                                view: WebView?,
                                url: String?,
                                isReload: Boolean,
                            ) {
                                if (!url.isNullOrBlank()) currentUrl = url
                                canGoBack = view?.canGoBack() == true
                                readAndMaybeSubmit(manualTrigger = false)
                            }
                        }
                        webViewRef = this
                        val targetView = this
                        purgeCookiesThenLoadLoginUrl(
                            loginUrl = spec.loginUrl,
                            removeAllCookies = { onRemoved ->
                                cm.removeAllCookies { onRemoved() }
                            },
                            flushCookies = { cm.flush() },
                            clearWebStorage = { WebStorage.getInstance().deleteAllData() },
                            isWebViewAlive = { webViewRef === targetView },
                            onCookiesPurged = { initialCookiesPurged = true },
                            loadUrl = { targetUrl -> targetView.loadUrl(targetUrl) },
                        )
                    }
                },
            )
        }
    }
}
