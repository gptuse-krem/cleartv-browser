package com.cleartv.browser.browser

import android.graphics.Bitmap
import android.view.View
import android.webkit.WebChromeClient

/**
 * WebChromeClient — «браузерная обвязка» вокруг страницы: прогресс загрузки, заголовок,
 * полноэкранный режим HTML5-видео.
 */
class BrowserChromeClient(private val listener: Listener) : WebChromeClient() {

    interface Listener {
        fun onProgress(percent: Int)
        fun onEnterFullscreen(view: View, callback: CustomViewCallback)
        fun onExitFullscreen()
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

    /** Без этого перед стартом видео на некоторых WebView рисуется серая «заглушка» с кнопкой Play. */
    override fun getDefaultVideoPoster(): Bitmap =
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
}
