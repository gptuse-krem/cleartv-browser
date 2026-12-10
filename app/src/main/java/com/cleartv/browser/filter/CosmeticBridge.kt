package com.cleartv.browser.filter

import android.webkit.JavascriptInterface

/**
 * Объект, доступный из JavaScript страницы как window.ClearTV (≈ COM-объект, проброшенный в WebBrowser в .NET).
 * Скрипт в начале загрузки каждой страницы и iframe спрашивает у него CSS для скрытия рекламы.
 * Методы вызываются на фоновом потоке WebView.
 */
class CosmeticBridge {
    @JavascriptInterface
    fun css(pageUrl: String?, topFrame: Boolean): String {
        if (pageUrl.isNullOrEmpty() || !pageUrl.startsWith("http")) return ""
        val engine = FilterService.await(2000) ?: return ""
        return engine.cosmeticCss(pageUrl, topFrame)
    }

    companion object {
        const val JS_NAME = "ClearTV"

        /** Внедряется в начало каждого документа. Повторный запуск в том же документе ничего не делает. */
        const val INJECT_SCRIPT = """
(function () {
  try {
    if (window.__clearTvCss || typeof ClearTV === 'undefined') return;
    window.__clearTvCss = true;
    var css = ClearTV.css(location.href, window === window.top);
    if (!css) return;
    var style = document.createElement('style');
    style.id = 'cleartv-hide';
    style.textContent = css;
    var attach = function () {
      var root = document.head || document.documentElement;
      if (root && !style.isConnected) root.appendChild(style);
    };
    attach();
    // Если страница переписала <head> (SPA), возвращаем стиль на место.
    document.addEventListener('DOMContentLoaded', attach);
  } catch (e) {}
})();
"""
    }
}
