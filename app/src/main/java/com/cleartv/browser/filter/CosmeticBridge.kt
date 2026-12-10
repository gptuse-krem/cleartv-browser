package com.cleartv.browser.filter

import android.webkit.JavascriptInterface
import com.cleartv.adblock.Domains
import com.cleartv.browser.data.UserData

/**
 * Объект, доступный из JavaScript страницы как window.ClearTV (≈ COM-объект, проброшенный в WebBrowser в .NET).
 * Скрипт в начале загрузки каждой страницы и iframe спрашивает у него CSS для скрытия рекламы и масштаб.
 * Методы вызываются на фоновом потоке WebView.
 */
class CosmeticBridge {
    @JavascriptInterface
    fun css(pageUrl: String?, topFrame: Boolean): String {
        if (pageUrl.isNullOrEmpty() || !pageUrl.startsWith("http")) return ""
        val host = Domains.hostOf(pageUrl.lowercase())
        val user = UserData.userCss(host) // свои правила «скрыть элемент» действуют всегда
        if (UserData.isWhitelisted(host)) return user
        val engine = FilterService.await(2000) ?: return user
        return engine.cosmeticCss(pageUrl, topFrame) + user
    }

    @JavascriptInterface
    fun zoom(host: String?): Int = if (host.isNullOrEmpty()) 100 else UserData.zoomFor(host.lowercase())

    companion object {
        const val JS_NAME = "ClearTV"

        /** Внедряется в начало каждого документа. Повторный запуск в том же документе ничего не делает. */
        const val INJECT_SCRIPT = """
(function () {
  try {
    if (window.__clearTvCss || typeof ClearTV === 'undefined') return;
    window.__clearTvCss = true;
    var top = window === window.top;
    var css = ClearTV.css(location.href, top);
    var style = null;
    if (css) {
      style = document.createElement('style');
      style.id = 'cleartv-hide';
      style.textContent = css;
    }
    var z = top ? ClearTV.zoom(location.hostname) : 100;
    var attach = function () {
      var root = document.head || document.documentElement;
      if (style && root && !style.isConnected) root.appendChild(style);
      if (z !== 100 && document.documentElement) document.documentElement.style.zoom = z + '%';
    };
    attach();
    // Если страница переписала <head> (SPA) или документа ещё нет — повторяем позже.
    document.addEventListener('DOMContentLoaded', attach);
  } catch (e) {}
})();
"""
    }
}
