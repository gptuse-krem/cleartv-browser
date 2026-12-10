package com.cleartv.browser

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.cleartv.browser.browser.BrowserChromeClient
import com.cleartv.browser.browser.BrowserViewClient
import com.cleartv.browser.browser.TvWebView
import com.cleartv.browser.databinding.ActivityMainBinding
import com.cleartv.browser.home.UrlInput
import com.cleartv.browser.remote.RemoteController

/**
 * Единственный экран приложения (Activity ≈ окно/Form в .NET).
 * Собирает вместе WebView, адресную строку, курсор пульта и полноэкранное видео.
 */
class MainActivity : AppCompatActivity(),
    RemoteController.Host,
    BrowserChromeClient.Listener,
    BrowserViewClient.Listener {

    // ViewBinding — сгенерированный класс с типизированными ссылками на элементы разметки
    // (похоже на x:Name в XAML, только без FindViewById вручную).
    private lateinit var ui: ActivityMainBinding
    private lateinit var remote: RemoteController

    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var lastBackPressAt = 0L

    private val prefs by lazy { getSharedPreferences("browser", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        remote = RemoteController(ui.cursor, this)

        ui.webView.webViewClient = BrowserViewClient(this)
        ui.webView.webChromeClient = BrowserChromeClient(this)

        setupUrlBar()
        setupBackHandling()

        if (savedInstanceState != null) {
            ui.webView.restoreState(savedInstanceState)
        } else {
            val start = intent?.dataString ?: prefs.getString(KEY_LAST_URL, null)
            if (start != null) loadUrl(start) else openUrlBar()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.let { loadUrl(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        ui.webView.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        ui.webView.onResume()
    }

    override fun onPause() {
        ui.webView.url?.let { prefs.edit().putString(KEY_LAST_URL, it).apply() }
        ui.webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        ui.webView.destroy()
        super.onDestroy()
    }

    // ---------- Пульт ----------

    /**
     * Все нажатия пульта сначала приходят сюда (как PreviewKeyDown у окна).
     * Пока открыта адресная строка — работает обычная навигация фокусом по полям,
     * иначе клавиши уходят в RemoteController.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (ui.urlBar.visibility != View.VISIBLE && remote.handleKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun clickAt(x: Float, y: Float) {
        val target: View = fullscreenView?.let { ui.fullscreenContainer } ?: ui.webView
        // Координаты курсора — в системе CursorView; переводим в систему целевого View.
        val c = IntArray(2).also { ui.cursor.getLocationOnScreen(it) }
        val t = IntArray(2).also { target.getLocationOnScreen(it) }
        TvWebView.tap(target, x + c[0] - t[0], y + c[1] - t[1])
    }

    override fun scrollPage(fx: Float, fy: Float, dx: Float, dy: Float, smooth: Boolean) {
        if (fullscreenView == null) ui.webView.scrollAt(fx, fy, dx, dy, smooth)
    }

    override fun showHint(textRes: Int) {
        ui.modeHint.setText(textRes)
        ui.modeHint.visibility = View.VISIBLE
        ui.modeHint.removeCallbacks(hideHint)
        ui.modeHint.postDelayed(hideHint, 1500)
    }

    private val hideHint = Runnable { ui.modeHint.visibility = View.GONE }

    // ---------- Адресная строка ----------

    private fun setupUrlBar() {
        ui.urlInput.setOnEditorActionListener { _, actionId, event ->
            val isEnter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE || isEnter) {
                submitUrl(); true
            } else false
        }
        ui.goButton.setOnClickListener { submitUrl() }
    }

    override fun openUrlBar() {
        if (fullscreenView != null) return
        ui.urlBar.visibility = View.VISIBLE
        ui.cursor.visibility = View.GONE
        ui.urlInput.setText(ui.webView.url ?: "")
        ui.urlInput.requestFocus()
        ui.urlInput.selectAll()
        ui.urlInput.postDelayed({
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(ui.urlInput, InputMethodManager.SHOW_IMPLICIT)
        }, 150)
    }

    private fun closeUrlBar() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(ui.urlInput.windowToken, 0)
        ui.urlBar.visibility = View.GONE
        ui.webView.requestFocus()
        remote.setMode(remote.mode) // вернуть курсор, если были в режиме курсора
    }

    private fun submitUrl() {
        val url = UrlInput.toUrl(ui.urlInput.text.toString())
        if (url.isEmpty()) return
        closeUrlBar()
        loadUrl(url)
    }

    private fun loadUrl(url: String) {
        ui.webView.loadUrl(url)
        ui.webView.requestFocus()
    }

    // ---------- Кнопка «Назад» ----------

    private fun setupBackHandling() {
        // OnBackPressedDispatcher — современный способ ловить «Назад» (работает и с predictive back на новых Android).
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreenView != null -> exitFullscreen()
                    ui.urlBar.visibility == View.VISIBLE && ui.webView.url != null -> closeUrlBar()
                    ui.webView.canGoBack() -> ui.webView.goBack()
                    System.currentTimeMillis() - lastBackPressAt < 2000 -> finish()
                    else -> {
                        lastBackPressAt = System.currentTimeMillis()
                        Toast.makeText(this@MainActivity, R.string.press_back_again, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })
    }

    // ---------- Полноэкранное видео ----------

    override fun onEnterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (fullscreenView != null) {
            callback.onCustomViewHidden()
            return
        }
        fullscreenView = view
        fullscreenCallback = callback
        ui.urlBar.visibility = View.GONE
        ui.fullscreenContainer.addView(view)
        ui.fullscreenContainer.visibility = View.VISIBLE
        ui.webView.visibility = View.INVISIBLE
        hideSystemBars()
    }

    /** Вызывается и когда выходим сами (Назад), и когда страница сама вышла из полноэкранного режима. */
    override fun onExitFullscreen() {
        val view = fullscreenView ?: return
        ui.fullscreenContainer.removeView(view)
        ui.fullscreenContainer.visibility = View.GONE
        ui.webView.visibility = View.VISIBLE
        fullscreenView = null
        fullscreenCallback = null
        ui.webView.requestFocus()
    }

    private fun exitFullscreen() {
        // Говорим WebView, что полноэкранный View закрыт; он сам вызовет onHideCustomView → onExitFullscreen.
        val cb = fullscreenCallback
        onExitFullscreen()
        cb?.onCustomViewHidden()
    }

    override fun onProgress(percent: Int) {
        ui.progress.progress = percent
        ui.progress.visibility = if (percent in 1..99) View.VISIBLE else View.GONE
    }

    override fun onPageStarted(url: String) {
        if (ui.urlBar.visibility != View.VISIBLE) ui.urlInput.setText(url)
    }

    override fun onPageFinished(url: String) = Unit

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    companion object {
        private const val KEY_LAST_URL = "last_url"
    }
}
