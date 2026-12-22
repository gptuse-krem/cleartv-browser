package com.cleartv.browser.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView

/**
 * WebView с настройками под телевизор и методами, которыми пульт «трогает» страницу.
 */
class TvWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : WebView(context, attrs) {

    private var defaultUserAgent = ""

    /** true — страница не узнаёт, что окно скрыто: экран заблокирован, но YouTube должен играть дальше. */
    var keepVisible = false

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(if (keepVisible) View.VISIBLE else visibility)
    }

    init {
        configure()
        defaultUserAgent = settings.userAgentString
    }

    /**
     * ПК-версия: User-Agent настольного Chrome на Linux — сайты отдают полную версию вместо мобильной.
     * Номер версии Chrome берём из настоящего UA WebView, чтобы не выглядеть устаревшим браузером.
     */
    fun setDesktopMode(enabled: Boolean) {
        settings.userAgentString = if (enabled) {
            val chrome = Regex("Chrome/([\\d.]+)").find(defaultUserAgent)?.groupValues?.get(1) ?: "120.0.0.0"
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chrome Safari/537.36"
        } else null // null — вернуть стандартный UA WebView
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure() {
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false   // видео может стартовать без касания
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // Новые окна обрабатываем сами в BrowserChromeClient.onCreateWindow:
            // ссылки открываем здесь же, всплывающие окна от скриптов блокируем.
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
        }
        // Встроенные плееры часто живут в iframe на другом домене и без сторонних cookie не работают.
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

        setBackgroundColor(0xFF101418.toInt())
        isFocusable = true
        isFocusableInTouchMode = true

        // В debug-сборке страницу можно отлаживать с ПК: Chrome → chrome://inspect (как F12 для WebView).
        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        setWebContentsDebuggingEnabled(debuggable)
    }

    companion object {
        private val mainHandler = Handler(Looper.getMainLooper())

        /**
         * Эмулирует касание пальцем в точке (x, y) координат [target].
         * Для страницы это обычный tap: сработают onclick, ссылки, фокус на поле ввода (и экранная клавиатура).
         */
        fun tap(target: View, x: Float, y: Float) {
            val downTime = SystemClock.uptimeMillis()
            target.dispatchTouchEvent(touchEvent(downTime, downTime, MotionEvent.ACTION_DOWN, x, y))
            mainHandler.postDelayed({
                target.dispatchTouchEvent(
                    touchEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y)
                )
            }, TAP_DURATION_MS)
        }

        private fun touchEvent(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float): MotionEvent {
            val props = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
            val coords = MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 1f
                size = 1f
            }
            return MotionEvent.obtain(
                downTime, eventTime, action, 1, arrayOf(props), arrayOf(coords),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
        }

        private const val TAP_DURATION_MS = 40L
    }

    /**
     * Прокрутка элемента под точкой (fx, fy) на (dx, dy) — всё в долях видимой области.
     * Ищем ближайший прокручиваемый родитель (списки, модальные окна, ленты), иначе крутим всю страницу.
     */
    fun scrollAt(fx: Float, fy: Float, dx: Float, dy: Float, smooth: Boolean) {
        val js = """
            (function(fx, fy, dx, dy, smooth) {
              var x = fx * innerWidth, y = fy * innerHeight;
              var el = document.elementFromPoint(x, y);
              function scrollable(e) {
                if (!e || e === document.body || e === document.documentElement) return false;
                var s = getComputedStyle(e);
                var okY = dy !== 0 && /(auto|scroll|overlay)/.test(s.overflowY) && e.scrollHeight > e.clientHeight;
                var okX = dx !== 0 && /(auto|scroll|overlay)/.test(s.overflowX) && e.scrollWidth > e.clientWidth;
                return okY || okX;
              }
              while (el && !scrollable(el)) el = el.parentElement;
              var opts = { left: dx * innerWidth, top: dy * innerHeight, behavior: smooth ? 'smooth' : 'auto' };
              if (el) el.scrollBy(opts); else window.scrollBy(opts);
            })($fx, $fy, $dx, $dy, $smooth);
        """.trimIndent()
        evaluateJavascript(js, null)
    }
}
