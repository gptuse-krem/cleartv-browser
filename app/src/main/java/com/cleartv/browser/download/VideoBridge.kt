package com.cleartv.browser.download

import android.webkit.JavascriptInterface

/**
 * Плеер страницы сообщает адрес видео, которое начал играть. Нужен для видео без расширения в адресе:
 * по самому сетевому запросу не понять, что это видео. Страница может только предложить адрес,
 * скачивание всегда начинает пользователь. Метод вызывается на фоновом потоке WebView.
 */
class VideoBridge(private val finder: VideoFinder, private val userAgent: () -> String) {
    @JavascriptInterface
    fun found(url: String?, origin: String?) {
        if (url == null || url.length > 8192) return
        val headers = mutableMapOf("User-Agent" to userAgent())
        if (origin != null && ORIGIN.matches(origin)) headers["Referer"] = "$origin/"
        finder.onPlaying(url, headers)
    }

    companion object {
        const val JS_NAME = "ClearTVDownload"
        private val ORIGIN = Regex("https?://[A-Za-z0-9.:\\[\\]-]{1,255}")

        /** Внедряется в каждую страницу и каждый iframe. */
        const val SCRIPT = """
(function () {
  try {
    if (window.__clearTvDl || typeof ClearTVDownload === 'undefined') return;
    window.__clearTvDl = true;
    var last = '';
    function check(e) {
      var v = e.target;
      if (!v || v.tagName !== 'VIDEO') return;
      var src = v.currentSrc || v.src || '';
      if (src === last || !/^https?:/i.test(src)) return;
      last = src;
      ClearTVDownload.found(src, location.origin);
    }
    document.addEventListener('loadedmetadata', check, true);
    document.addEventListener('playing', check, true);
  } catch (e) {}
})();
"""
    }
}
