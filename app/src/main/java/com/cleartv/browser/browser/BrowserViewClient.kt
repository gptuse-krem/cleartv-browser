package com.cleartv.browser.browser

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.cleartv.adblock.Domains
import com.cleartv.adblock.RequestType
import com.cleartv.browser.data.UserData
import com.cleartv.browser.download.VideoBridge
import com.cleartv.browser.download.VideoFinder
import com.cleartv.browser.filter.CosmeticBridge
import com.cleartv.browser.filter.FilterService

/**
 * WebViewClient — решает, что делать с навигацией и с каждым запросом страницы.
 */
class BrowserViewClient(private val listener: Listener, private val videos: VideoFinder) : WebViewClient() {

    interface Listener {
        fun onPageStarted(url: String)
        fun onPageFinished(url: String)
        /** Адрес попал в историю переходов (в том числе смена адреса без перезагрузки, как на YouTube). */
        fun onVisited(url: String)
        /** Вызывается с фонового потока. */
        fun onRequestBlocked(url: String, rule: String)
        /** Время, потраченное фильтром на один запрос (наносекунды). Вызывается с фонового потока. */
        fun onFilterTime(nanos: Long)
    }

    /** URL текущей страницы — нужен правилам $third-party и $domain=. */
    @Volatile var pageUrl: String = ""
        private set

    /** true, если WebView умеет addDocumentStartJavaScript — тогда запасная инъекция CSS не нужна. */
    var documentStartScriptSupported = false

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
        intercept(request)

    /** Общая логика и для страниц, и для service worker'ов. */
    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url.toString()
        if (request.isForMainFrame) {
            pageUrl = url
            videos.onPage(url)
            videos.onRequest(url, request.requestHeaders) // открыли сам файл видео
            return null // то, что пользователь открыл сам, не блокируем
        }
        if (UserData.isWhitelisted(Domains.hostOf(pageUrl.lowercase()))) {
            videos.onRequest(url, request.requestHeaders)
            return null
        }
        val t0 = SystemClock.elapsedRealtimeNanos()
        val engine = FilterService.await()
        if (engine == null) {
            videos.onRequest(url, request.requestHeaders)
            return null
        }
        val result = engine.match(url, pageUrl, FilterService.inferType(request))
        listener.onFilterTime(SystemClock.elapsedRealtimeNanos() - t0)
        if (!result.blocked) {
            videos.onRequest(url, request.requestHeaders) // рекламные ролики сюда не попадают
            return null
        }
        listener.onRequestBlocked(url, result.rule?.text.orEmpty())
        return FilterService.emptyResponse()
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url
        return when (uri.scheme?.lowercase()) {
            "http", "https" -> {
                // Переход всей страницы на рекламный адрес (редирект скриптом или клик по «невидимой» ссылке).
                if (request.isForMainFrame && isAdNavigation(uri.toString())) {
                    listener.onRequestBlocked(uri.toString(), "переход")
                    true
                } else false
            }
            "about", "data", "blob", "javascript" -> false
            else -> {
                // intent://, market://, tg:// и т.п. — пробуем отдать другому приложению, иначе игнорируем.
                openExternally(view, uri)
                true
            }
        }
    }

    fun isAdNavigation(url: String): Boolean {
        val engine = FilterService.engine ?: return false
        if (UserData.isWhitelisted(Domains.hostOf(pageUrl.lowercase()))) return false
        val from = pageUrl.ifEmpty { url }
        return engine.match(url, from, RequestType.POPUP).blocked ||
            engine.match(url, from, RequestType.DOCUMENT).blocked
    }

    private fun openExternally(view: WebView, uri: Uri) {
        var fallbackUrl: String? = null
        try {
            val intent = if (uri.scheme == "intent") {
                Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).apply {
                    fallbackUrl = getStringExtra("browser_fallback_url")
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    component = null
                    selector = null
                }
            } else {
                Intent(Intent.ACTION_VIEW, uri)
            }
            view.context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            // Нужного приложения нет — если сайт дал запасную ссылку, открываем её.
            fallbackUrl?.takeIf { it.startsWith("http") }?.let { view.loadUrl(it) }
        } catch (e: Exception) {
            // Битый intent-URI — просто игнорируем.
        }
    }

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        pageUrl = url
        videos.onPage(url)
        listener.onPageStarted(url)
    }

    override fun onPageCommitVisible(view: WebView, url: String) {
        if (!documentStartScriptSupported) {
            view.evaluateJavascript(PageScripts.CODEC_FIX, null)
            view.evaluateJavascript(PageScripts.YOUTUBE_ADS, null)
            view.evaluateJavascript(VideoBridge.SCRIPT, null)
            view.evaluateJavascript(CosmeticBridge.INJECT_SCRIPT, null)
        }
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
        listener.onVisited(url)
    }

    override fun onPageFinished(view: WebView, url: String) {
        if (!documentStartScriptSupported) view.evaluateJavascript(CosmeticBridge.INJECT_SCRIPT, null)
        listener.onPageFinished(url)
    }
}
