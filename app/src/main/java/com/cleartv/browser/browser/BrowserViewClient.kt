package com.cleartv.browser.browser

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * WebViewClient — решает, что делать с навигацией.
 * На этапе 2 здесь появится shouldInterceptRequest для блокировки рекламы.
 */
class BrowserViewClient(private val listener: Listener) : WebViewClient() {

    interface Listener {
        fun onPageStarted(url: String)
        fun onPageFinished(url: String)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url
        return when (uri.scheme?.lowercase()) {
            "http", "https", "about", "data", "blob", "javascript" -> false // грузим как обычно
            else -> {
                // intent://, market://, tg:// и т.п. — пробуем отдать другому приложению, иначе игнорируем.
                openExternally(view, uri)
                true
            }
        }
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
        listener.onPageStarted(url)
    }

    override fun onPageFinished(view: WebView, url: String) {
        listener.onPageFinished(url)
    }
}
