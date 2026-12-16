package com.cleartv.browser.browser

import android.graphics.Bitmap
import android.os.Message
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * WebChromeClient — «браузерная обвязка» вокруг страницы: прогресс загрузки, заголовок,
 * полноэкранный режим HTML5-видео.
 */
class BrowserChromeClient(private val listener: Listener) : WebChromeClient() {

    interface Listener {
        fun onProgress(percent: Int)
        fun onEnterFullscreen(view: View, callback: CustomViewCallback)
        fun onExitFullscreen()
        /** Ссылка с target=_blank, по которой кликнули: открыть в этом же окне. */
        fun onOpenLinkInSameWindow(url: String)
        fun onPopupBlocked()
        fun onTitle(url: String, title: String)
    }

    override fun onReceivedTitle(view: WebView, title: String?) {
        val url = view.url ?: return
        if (!title.isNullOrBlank()) listener.onTitle(url, title)
    }

    override fun onProgressChanged(view: android.webkit.WebView?, newProgress: Int) {
        listener.onProgress(newProgress)
    }

    /** Плеер на странице нажал «во весь экран»: WebView отдаёт нам отдельный View с видео. */
    override fun onShowCustomView(view: View, callback: CustomViewCallback) {
        listener.onEnterFullscreen(view, callback)
    }

    override fun onHideCustomView() {
        listener.onExitFullscreen()
    }

    /**
     * Сайт хочет открыть новое окно. Вкладок у нас нет, поэтому:
     *  - клик по настоящей ссылке (<a target=_blank>) — открываем её здесь же;
     *  - всё остальное (window.open из скрипта по клику на любое место страницы — так работают
     *    «попандеры» на кинотеатрах) — блокируем.
     */
    override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
        val hit = view.hitTestResult
        val onLink = hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
            hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        if (!isUserGesture || !onLink) {
            listener.onPopupBlocked()
            return false
        }
        if (hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE && !hit.extra.isNullOrEmpty()) {
            listener.onOpenLinkInSameWindow(hit.extra!!)
            return false
        }
        // Картинка-ссылка: адрес узнаём, подсунув временный WebView и перехватив его первый переход.
        val temp = WebView(view.context)
        temp.webViewClient = object : WebViewClient() {
            private var handled = false
            private fun take(url: String) {
                if (handled) return
                handled = true
                listener.onOpenLinkInSameWindow(url)
                view.post { temp.destroy() }
            }
            override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                take(request.url.toString()); return true
            }
            override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) {
                if (url != "about:blank") { v.stopLoading(); take(url) }
            }
        }
        (resultMsg.obj as WebView.WebViewTransport).webView = temp
        resultMsg.sendToTarget()
        return true
    }

    /** Без этого перед стартом видео на некоторых WebView рисуется серая «заглушка» с кнопкой Play. */
    override fun getDefaultVideoPoster(): Bitmap =
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
}
