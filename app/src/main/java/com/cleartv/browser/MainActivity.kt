package com.cleartv.browser

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.view.InputDevice
import android.view.MotionEvent
import androidx.core.view.ViewCompat
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.cleartv.browser.browser.BrowserChromeClient
import com.cleartv.browser.browser.BrowserViewClient
import com.cleartv.browser.browser.FullscreenOffer
import com.cleartv.browser.browser.PageScripts
import com.cleartv.browser.browser.TvWebView
import com.cleartv.browser.databinding.ActivityMainBinding
import com.cleartv.browser.filter.CosmeticBridge
import com.cleartv.browser.filter.FilterService
import com.cleartv.adblock.Domains
import com.cleartv.browser.data.UserData
import com.cleartv.browser.device.DeviceKind
import com.cleartv.browser.download.DownloadUi
import com.cleartv.browser.download.VideoBridge
import com.cleartv.browser.download.VideoFinder
import com.cleartv.browser.history.History
import com.cleartv.browser.history.HistoryScreen
import com.cleartv.browser.home.HomeScreen
import com.cleartv.browser.home.UrlInput
import com.cleartv.browser.playback.PlaybackBridge
import com.cleartv.browser.playback.PlaybackService
import com.cleartv.browser.remote.RemoteController
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Единственный экран приложения (Activity ≈ окно/Form в .NET).
 * Собирает вместе WebView, адресную строку, курсор пульта и полноэкранное видео.
 */
class MainActivity : AppCompatActivity(),
    RemoteController.Host,
    BrowserChromeClient.Listener,
    BrowserViewClient.Listener,
    FullscreenOffer.Listener,
    PlaybackService.Controller {

    // ViewBinding — сгенерированный класс с типизированными ссылками на элементы разметки
    // (похоже на x:Name в XAML, только без FindViewById вручную).
    private lateinit var ui: ActivityMainBinding
    private lateinit var remote: RemoteController

    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var lastBackPressAt = 0L

    private lateinit var viewClient: BrowserViewClient
    private lateinit var home: HomeScreen
    private lateinit var history: HistoryScreen

    private val videos = VideoFinder()
    private lateinit var downloads: DownloadUi
    @Volatile private var userAgent = ""
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    /** Телевизор/проектор, планшет или телефон — см. DeviceKind. */
    private val deviceKind by lazy { DeviceKind.of(this) }

    /** Android TV / приставка / проектор. Иначе — телефон или планшет. */
    private val isTv get() = deviceKind == DeviceKind.TV

    // «Смотреть на весь экран?»: какое видео предлагаем, и ждём ли ответа от страницы после «Да».
    private var fsOfferId: String? = null
    private var fsArmToken: String? = null

    // Статистика текущей страницы. Atomic*, потому что запросы фильтруются на фоновых потоках.
    private val blockedOnPage = AtomicInteger()
    private val filterNanosOnPage = AtomicLong()
    private var pageStartedAt = 0L
    private var lastLoadSeconds = 0f

    private val prefs by lazy { getSharedPreferences("browser", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UserData.init(this)
        History.init(this)
        FilterService.init(this) // списки фильтров начинают грузиться в фоне сразу
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        remote = RemoteController(ui.cursor, this)

        viewClient = BrowserViewClient(this, videos)
        ui.webView.webViewClient = viewClient
        ui.webView.webChromeClient = BrowserChromeClient(this)
        setupAdblock()
        ui.webView.setDesktopMode(UserData.desktopMode)
        userAgent = ui.webView.settings.userAgentString
        setupDownloads()

        home = HomeScreen(ui.home, ui.homeSearch, ui.homeGrid) { url -> loadUrl(url) }
        history = HistoryScreen(ui.history, ui.historyList, ui.historyEmpty, ui.historyClear) { url -> loadUrl(url) }
        ui.homeHistory.setOnClickListener { showHistory() }
        ui.homeVersion.text = "ClearTV Browser " + packageManager.getPackageInfo(packageName, 0).versionName
        setupUrlBar()
        setupToolbar()
        setupBackHandling()

        setupTouch()
        setupFullscreenOffer()
        setupBackgroundPlayback()

        if (savedInstanceState != null) {
            ui.webView.restoreState(savedInstanceState)
        } else {
            val start = intent?.dataString
            if (start != null) loadUrl(start) else showHome()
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
        setKeepPlaying(false)
    }

    override fun onPause() {
        ui.webView.url?.let { prefs.edit().putString(KEY_LAST_URL, it).apply() }
        if (PlaybackService.active && isPhoneLocked()) {
            setKeepPlaying(true) // YouTube играет дальше при заблокированном экране
        } else {
            PlaybackService.stop()
            ui.webView.onPause()
        }
        super.onPause()
    }

    override fun onDestroy() {
        PlaybackService.stop()
        PlaybackService.controller = null
        ui.webView.destroy()
        super.onDestroy()
    }

    // ---------- YouTube при заблокированном телефоне ----------

    /** Экран заблокирован, а страница продолжает играть и считает себя видимой. */
    private var keepPlaying = false

    private fun setupBackgroundPlayback() {
        if (isTv || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        PlaybackService.controller = this
        ui.webView.addJavascriptInterface(PlaybackBridge(::onPlaybackState), PlaybackBridge.JS_NAME)
        WebViewCompat.addDocumentStartJavaScript(ui.webView, PlaybackBridge.SCRIPT, PageScripts.YOUTUBE_ORIGINS)
    }

    private fun onPlaybackState(playing: Boolean) {
        if (isDestroyed || !PlaybackBridge.isYouTube(currentHost())) return
        // Начинаем, только пока приложение на экране; дальше обновляем и при заблокированном телефоне
        val canStart = playing && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        if (PlaybackService.active || canStart) PlaybackService.update(this, playing, playbackTitle())
    }

    private fun playbackTitle() = ui.webView.title.orEmpty().removeSuffix(" - YouTube").ifBlank { "YouTube" }

    /** Кнопка «Домой» и переход в другое приложение сюда не относятся: там видео, как и раньше, ставится на паузу. */
    private fun isPhoneLocked() =
        !getSystemService(PowerManager::class.java).isInteractive ||
            getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun setKeepPlaying(keep: Boolean) {
        keepPlaying = keep
        ui.webView.keepVisible = keep
        ui.fullscreenContainer.keepVisible = keep
        // Скрипт заодно заново сообщит, играет ли видео
        ui.webView.evaluateJavascript(PlaybackBridge.setLocked(keep), null)
    }

    override fun onPlaybackCommand(play: Boolean) {
        ui.webView.evaluateJavascript(PlaybackBridge.command(play), null)
    }

    override fun onPlaybackIdle() = endPlayback()

    private fun endPlayback() {
        PlaybackService.stop()
        if (keepPlaying) {
            setKeepPlaying(false)
            ui.webView.onPause()
        }
    }

    // ---------- Блокировщик ----------

    private fun setupAdblock() {
        ui.webView.addJavascriptInterface(CosmeticBridge(), CosmeticBridge.JS_NAME)
        ui.webView.addJavascriptInterface(FullscreenOffer(this), FullscreenOffer.JS_NAME)
        ui.webView.addJavascriptInterface(VideoBridge(videos) { userAgent }, VideoBridge.JS_NAME)
        // CSS для скрытия баннеров внедряем в самом начале загрузки документа, чтобы реклама не «мелькала».
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(ui.webView, PageScripts.CODEC_FIX, setOf("*"))
            WebViewCompat.addDocumentStartJavaScript(ui.webView, PageScripts.YOUTUBE_ADS, PageScripts.YOUTUBE_ORIGINS)
            WebViewCompat.addDocumentStartJavaScript(ui.webView, CosmeticBridge.INJECT_SCRIPT, setOf("*"))
            WebViewCompat.addDocumentStartJavaScript(ui.webView, VideoBridge.SCRIPT, setOf("*"))
            if (deviceKind.offersFullscreen) {
                WebViewCompat.addDocumentStartJavaScript(ui.webView, FullscreenOffer.SCRIPT, setOf("*"))
            }
            viewClient.documentStartScriptSupported = true
        } else {
            Log.w(TAG, "WebView без DOCUMENT_START_SCRIPT: CSS будет внедряться после загрузки (обновите Android System WebView)")
        }
        // Service worker'ы качают ресурсы мимо shouldInterceptRequest страницы — фильтруем и их.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)
        ) {
            ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(object : ServiceWorkerClientCompat() {
                override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? =
                    viewClient.intercept(request)
            })
        }
    }

    override fun onRequestBlocked(url: String, rule: String) {
        val n = blockedOnPage.incrementAndGet()
        Log.d(TAG, "Заблокировано [$rule] $url")
        runOnUiThread { showBlockedCount(n) }
    }

    override fun onFilterTime(nanos: Long) {
        filterNanosOnPage.addAndGet(nanos)
    }

    override fun onPopupBlocked() {
        val n = blockedOnPage.incrementAndGet()
        Log.d(TAG, "Заблокировано всплывающее окно")
        showBlockedCount(n)
    }

    override fun onOpenLinkInSameWindow(url: String) {
        if (viewClient.isAdNavigation(url)) onPopupBlocked() else loadUrl(url)
    }

    private fun showBlockedCount(n: Int) {
        ui.blockedBadge.text = getString(R.string.blocked_badge, n)
        ui.blockedBadge.visibility = if (n > 0 && fullscreenView == null && !home.isVisible && !history.isVisible) View.VISIBLE else View.GONE
        updateStats()
    }

    private fun updateStats() {
        val engine = FilterService.engine
        val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(java.util.Date(FilterService.listsDate))
        ui.statsText.text = if (engine == null) getString(R.string.stats_loading) else getString(
            R.string.stats_format,
            engine.stats.networkRules,
            engine.stats.cosmeticRules,
            FilterService.loadTimeMs.toInt(),
            blockedOnPage.get(),
            lastLoadSeconds,
            (filterNanosOnPage.get() / 1_000_000).toInt(),
            date,
        )
    }

    // ---------- Пульт ----------

    /**
     * Все нажатия пульта сначала приходят сюда (как PreviewKeyDown у окна).
     * Пока открыта адресная строка — работает обычная навигация фокусом по полям,
     * иначе клавиши уходят в RemoteController.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (handleFullscreenOfferKey(event)) return true
        if (handleMenuExitKey(event)) return true
        if (ui.urlBar.visibility != View.VISIBLE && !home.isVisible && !history.isVisible && remote.handleKey(event)) return true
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

    override fun videoCommand(command: String, seconds: Int) {
        ui.webView.evaluateJavascript(PageScripts.videoCommand(command, seconds)) { result ->
            // evaluateJavascript возвращает JSON: строку в кавычках или null
            val text = runCatching { org.json.JSONTokener(result).nextValue() as? String }.getOrNull()
            if (!text.isNullOrEmpty()) showHintText(text)
        }
    }

    override fun isVideoFullscreen() = fullscreenView != null

    override fun showHint(textRes: Int) = showHintText(getString(textRes))

    private fun showHintText(text: String, durationMs: Long = 1500) {
        ui.modeHint.text = text
        ui.modeHint.visibility = View.VISIBLE
        ui.modeHint.removeCallbacks(hideHint)
        ui.modeHint.postDelayed(hideHint, durationMs)
    }

    // ---------- «Скрыть элемент» ----------

    private fun pickerCall(call: String, onResult: (String) -> Unit = {}) {
        ui.webView.evaluateJavascript(PageScripts.picker(call)) { result ->
            onResult(runCatching { org.json.JSONTokener(result).nextValue() as? String }.getOrNull().orEmpty())
        }
    }

    override fun pickAt(x: Float, y: Float) {
        val fx = x / ui.cursor.width.coerceAtLeast(1)
        val fy = y / ui.cursor.height.coerceAtLeast(1)
        pickerCall("at($fx, $fy)") { desc ->
            if (desc.isEmpty()) showHintText(getString(R.string.pick_nothing))
            else {
                remote.setMode(RemoteController.Mode.PICK_ADJUST, hint = false)
                showPickHint(desc)
                updateTouchUi()
            }
        }
    }

    override fun pickAdjust(direction: Int) {
        pickerCall(if (direction > 0) "up()" else "down()") { desc ->
            if (desc.isNotEmpty()) showPickHint(desc)
        }
    }

    override fun pickConfirm() {
        pickerCall("hide()") { selector ->
            val host = currentHost()
            if (selector.isNotEmpty() && host.isNotEmpty()) {
                UserData.addHideRule(host, selector)
                showHintText(getString(R.string.pick_done, selector), 3000)
            }
            remote.setMode(RemoteController.Mode.CURSOR, hint = false)
            updateTouchUi()
        }
    }

    override fun pickCancel() {
        pickerCall("clear()")
        ui.modeHint.visibility = View.GONE
        ui.root.post { updateTouchUi() }
    }

    private fun showPickHint(desc: String) = showHintText(
        getString(if (remote.touchMode) R.string.pick_adjust_hint_touch else R.string.pick_adjust_hint, desc),
        PICK_HINT_MS,
    )

    private fun currentHost() = Domains.hostOf(ui.webView.url.orEmpty().lowercase())

    // ---------- Меню страницы (под адресной строкой) ----------

    private fun setupToolbar() {
        ui.btnHome.setOnClickListener { closeUrlBar(); showHome() }
        ui.btnHistory.setOnClickListener { closeUrlBar(); showHistory() }
        ui.btnBookmark.setOnClickListener {
            val url = ui.webView.url ?: return@setOnClickListener
            val added = UserData.addBookmark(ui.webView.title.orEmpty(), url)
            Toast.makeText(this, if (added) R.string.bookmark_added else R.string.bookmark_exists, Toast.LENGTH_SHORT).show()
        }
        ui.btnHide.setOnClickListener {
            if (ui.webView.url == null) return@setOnClickListener
            closeUrlBar()
            remote.setMode(RemoteController.Mode.PICK, hint = false)
            showHintText(getString(if (remote.touchMode) R.string.mode_pick_touch else R.string.mode_pick), PICK_HINT_MS)
            updateTouchUi()
        }
        ui.btnResetHide.setOnClickListener {
            UserData.clearHideRules(currentHost())
            refreshToolbar()
            ui.webView.reload()
        }
        ui.btnWhitelist.setOnClickListener {
            val host = currentHost()
            if (host.isEmpty()) return@setOnClickListener
            UserData.toggleWhitelist(host)
            refreshToolbar()
            ui.webView.reload()
        }
        ui.btnZoomOut.setOnClickListener { changeZoom(-10) }
        ui.btnZoomIn.setOnClickListener { changeZoom(10) }
        ui.btnDesktop.setOnClickListener {
            ui.webView.setDesktopMode(UserData.toggleDesktopMode())
            userAgent = ui.webView.settings.userAgentString
            refreshToolbar()
            ui.webView.reload()
        }
        ui.btnUpdateFilters.setOnClickListener {
            Toast.makeText(this, R.string.filters_updating, Toast.LENGTH_SHORT).show()
            FilterService.update { error ->
                runOnUiThread {
                    val msg = if (error == null) getString(R.string.filters_updated)
                        else getString(R.string.filters_update_failed, error)
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    updateStats()
                }
            }
        }
    }

    private fun changeZoom(delta: Int) {
        val host = currentHost()
        if (host.isEmpty()) return
        val value = UserData.changeZoom(host, delta)
        ui.webView.evaluateJavascript(PageScripts.setZoom(value), null)
        showHintText(getString(R.string.zoom_value, value))
    }

    private fun refreshToolbar() {
        val host = currentHost()
        val pageOpen = host.isNotEmpty()
        ui.btnWhitelist.setText(if (UserData.isWhitelisted(host)) R.string.btn_whitelist_off else R.string.btn_whitelist_on)
        ui.btnDesktop.setText(if (UserData.desktopMode) R.string.btn_desktop_on else R.string.btn_desktop_off)
        val hidden = UserData.hideRuleCount(host)
        ui.btnResetHide.text = getString(R.string.btn_reset_hide, hidden)
        ui.btnResetHide.visibility = if (hidden > 0) View.VISIBLE else View.GONE
        listOf(ui.btnBookmark, ui.btnDownload, ui.btnHide, ui.btnWhitelist, ui.btnZoomOut, ui.btnZoomIn).forEach {
            it.visibility = if (pageOpen) View.VISIBLE else View.GONE
        }
    }

    // ---------- Скачивание видео ----------

    private fun setupDownloads() {
        downloads = DownloadUi(this, ui.webView, videos) {
            // Без разрешения загрузка тоже идёт, просто не видно её прогресса
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        downloads.attach()
        ui.btnDownload.setOnClickListener { closeUrlBar(); downloads.show() }
    }

    // ---------- Телефон: сенсорный режим ----------

    private fun setupTouch() {
        // Отступы под вырез камеры и системные панели (на телефонах с «чёлкой»)
        ViewCompat.setOnApplyWindowInsetsListener(ui.root) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            insets
        }
        if (!isTv) {
            val pad = (16 * resources.displayMetrics.density).toInt()
            ui.home.setPadding(pad, pad, pad, 0)
        }
        ui.menuButton.setOnClickListener { openUrlBar() }
        ui.pickWider.setOnClickListener { pickAdjust(1) }
        ui.pickNarrower.setOnClickListener { pickAdjust(-1) }
        ui.pickHide.setOnClickListener { pickConfirm() }
        ui.pickCancelButton.setOnClickListener { remote.setMode(RemoteController.Mode.CURSOR, hint = false) }
        remote.setTouchMode(!isTv)
        updateTouchUi()
    }

    override fun onTouchModeChanged(touch: Boolean) = updateTouchUi()

    /** Кнопка меню и панель выбора элемента видны только в сенсорном режиме. */
    private fun updateTouchUi() {
        if (!::home.isInitialized || !::history.isInitialized) return
        val touch = remote.touchMode
        ui.menuButton.visibility = if (touch && !home.isVisible && !history.isVisible && fullscreenView == null &&
            ui.urlBar.visibility != View.VISIBLE && !remote.isPicking
        ) View.VISIBLE else View.GONE
        ui.pickPanel.visibility =
            if (touch && remote.mode == RemoteController.Mode.PICK_ADJUST) View.VISIBLE else View.GONE
    }

    private var pickTouchX = 0f
    private var pickTouchY = 0f

    /**
     * Все касания экрана. Наши собственные «касания» от курсора сюда не попадают — они идут прямо в WebView.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            remote.setTouchMode(true)
        }
        if (handleTapOutsideMenu(ev)) return true
        // «Скрыть элемент» пальцем: касание выбирает элемент, а не нажимает его
        if (remote.isPicking && remote.touchMode && !isInside(ui.pickPanel, ev) && ui.urlBar.visibility != View.VISIBLE) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { pickTouchX = ev.rawX; pickTouchY = ev.rawY }
                MotionEvent.ACTION_UP -> {
                    val slop = 24 * resources.displayMetrics.density
                    if (kotlin.math.abs(ev.rawX - pickTouchX) < slop && kotlin.math.abs(ev.rawY - pickTouchY) < slop) {
                        val loc = IntArray(2).also { ui.cursor.getLocationOnScreen(it) }
                        pickAt(ev.rawX - loc[0], ev.rawY - loc[1])
                    }
                }
            }
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private var menuTapPending = false
    private var menuTapX = 0f
    private var menuTapY = 0f

    /**
     * Меню открыто, и нажали мимо него, на страницу: меню закрывается, а сама страница нажатия не получает,
     * чтобы случайно не открылась ссылка. Прокрутка и масштаб двумя пальцами работают и при открытом меню.
     */
    private fun handleTapOutsideMenu(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                menuTapPending = ui.urlBar.visibility == View.VISIBLE && !isInside(ui.urlBar, ev) && !isInside(ui.fsOffer, ev)
                menuTapX = ev.rawX
                menuTapY = ev.rawY
            }
            MotionEvent.ACTION_MOVE -> {
                val slop = ViewConfiguration.get(this).scaledTouchSlop
                if (kotlin.math.abs(ev.rawX - menuTapX) > slop || kotlin.math.abs(ev.rawY - menuTapY) > slop) menuTapPending = false
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> menuTapPending = false
            MotionEvent.ACTION_UP -> if (menuTapPending) {
                menuTapPending = false
                // Страница уже видела начало касания: отменяем его, иначе она сочтёт это нажатием
                val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                if (ui.urlBar.visibility == View.VISIBLE) dismissUrlBar()
                return true
            }
        }
        return false
    }

    private fun isInside(view: View, ev: MotionEvent): Boolean {
        if (view.visibility != View.VISIBLE) return false
        val loc = IntArray(2).also { view.getLocationOnScreen(it) }
        return ev.rawX >= loc[0] && ev.rawX <= loc[0] + view.width && ev.rawY >= loc[1] && ev.rawY <= loc[1] + view.height
    }

    // ---------- Главный экран ----------

    private fun showHome() {
        if (history.isVisible) history.hide()
        if (remote.isPicking) remote.setMode(RemoteController.Mode.CURSOR, hint = false)
        ui.cursor.visibility = View.GONE
        ui.blockedBadge.visibility = View.GONE
        val continueUrl = ui.webView.url?.takeIf { it.startsWith("http") } ?: prefs.getString(KEY_LAST_URL, null)
        home.show(continueUrl)
        updateTouchUi()
    }

    // ---------- История ----------

    private fun showHistory() {
        if (remote.isPicking) remote.setMode(RemoteController.Mode.CURSOR, hint = false)
        ui.cursor.visibility = View.GONE
        ui.blockedBadge.visibility = View.GONE
        history.show()
        updateTouchUi()
    }

    private fun hideHistory() {
        if (!history.isVisible) return
        history.hide()
        if (home.isVisible) ui.homeHistory.requestFocus()
        else {
            ui.webView.requestFocus()
            remote.setMode(remote.mode, hint = false) // вернуть курсор
            showBlockedCount(blockedOnPage.get())
        }
        updateTouchUi()
    }

    private fun hideHome() {
        if (!home.isVisible) return
        home.hide()
        remote.setMode(remote.mode, hint = false)
        updateTouchUi()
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
        updateTouchUi()
        refreshToolbar()
        updateStats()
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
        remote.setMode(remote.mode, hint = false) // вернуть курсор, если были в режиме курсора
        updateTouchUi()
    }

    /** Закрыть меню, ничего в нём не выбрав: «Назад», нажатие на страницу, «вниз» на пульте. */
    private fun dismissUrlBar() {
        closeUrlBar()
        if (ui.webView.url == null && !home.isVisible) showHome()
    }

    /** Пульт: пока открыто меню, курсора нет и нажать на страницу нечем, поэтому к ней уводит «вниз» с ряда кнопок. */
    private fun handleMenuExitKey(event: KeyEvent): Boolean {
        if (ui.urlBar.visibility != View.VISIBLE || event.keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return false
        // Только новое нажатие: удержание «вниз» в адресной строке не должно проскочить мимо кнопок
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return false
        if (ui.urlInput.hasFocus() || ui.goButton.hasFocus()) return false
        dismissUrlBar()
        return true
    }

    private fun submitUrl() {
        val url = UrlInput.toUrl(ui.urlInput.text.toString())
        if (url.isEmpty()) return
        closeUrlBar()
        loadUrl(url)
    }

    private fun loadUrl(url: String) {
        if (history.isVisible) { history.hide(); updateTouchUi() }
        hideHome()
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
                    ui.fsOffer.visibility == View.VISIBLE -> hideFullscreenOffer()
                    remote.isPicking -> remote.setMode(RemoteController.Mode.CURSOR)
                    history.isVisible -> hideHistory()
                    ui.urlBar.visibility == View.VISIBLE -> dismissUrlBar()
                    home.isVisible && ui.webView.url != null && ui.webView.url != "about:blank" -> hideHome()
                    !home.isVisible && ui.webView.canGoBack() -> ui.webView.goBack()
                    !home.isVisible -> showHome()
                    System.currentTimeMillis() - lastBackPressAt < 2000 -> finish()
                    else -> {
                        lastBackPressAt = System.currentTimeMillis()
                        Toast.makeText(this@MainActivity, R.string.press_back_again, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })
    }

    // ---------- «Смотреть на весь экран?» (планшет и проектор) ----------

    private val hideFsOffer = Runnable { hideFullscreenOffer() }
    private val checkFsResult = Runnable {
        if (fsArmToken != null || fullscreenView == null) {
            fsArmToken = null
            showHintText(getString(R.string.fs_offer_failed), 4000)
        }
    }

    private fun setupFullscreenOffer() {
        // На пульте кнопки не нужны: OK — да, Назад — нет. На планшете — обычные кнопки.
        ui.fsOfferText.setText(if (isTv) R.string.fs_offer_tv else R.string.fs_offer)
        ui.fsOfferYes.visibility = if (isTv) View.GONE else View.VISIBLE
        ui.fsOfferNo.visibility = if (isTv) View.GONE else View.VISIBLE
        ui.fsOfferYes.setOnClickListener { acceptFullscreenOffer() }
        ui.fsOfferNo.setOnClickListener { hideFullscreenOffer() }
    }

    override fun onFullscreenOffer(id: String) {
        // Каждому видео предлагаем один раз (это помнит скрипт страницы): «Нет» относится только к нему.
        if (!deviceKind.offersFullscreen || fullscreenView != null) return
        if (home.isVisible || history.isVisible || ui.urlBar.visibility == View.VISIBLE || remote.isPicking) return
        fsOfferId = id
        ui.fsOffer.visibility = View.VISIBLE
        ui.fsOffer.removeCallbacks(hideFsOffer)
        ui.fsOffer.postDelayed(hideFsOffer, FS_OFFER_MS)
    }

    private fun hideFullscreenOffer() {
        ui.fsOffer.removeCallbacks(hideFsOffer)
        ui.fsOffer.visibility = View.GONE
        fsOfferId = null
    }

    private fun acceptFullscreenOffer() {
        val id = fsOfferId ?: return
        hideFullscreenOffer()
        val token = (1..12).map { TOKEN_CHARS.random() }.joinToString("")
        fsArmToken = token
        ui.webView.evaluateJavascript(FullscreenOffer.armScript(id, token), null)
        ui.root.removeCallbacks(checkFsResult)
        ui.root.postDelayed(checkFsResult, FS_RESULT_CHECK_MS)
    }

    override fun onFullscreenArmed(token: String, fx: Float, fy: Float) {
        if (token != fsArmToken) return
        fsArmToken = null
        // Настоящее касание (как от курсора пульта) — только на него браузер разрешает полный экран
        TvWebView.tap(ui.webView, fx * ui.webView.width, fy * ui.webView.height)
    }

    /** Пока висит предложение, OK на пульте означает «да» (Назад — «нет», см. setupBackHandling). */
    private fun handleFullscreenOfferKey(event: KeyEvent): Boolean {
        if (ui.fsOffer.visibility != View.VISIBLE) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (event.action == KeyEvent.ACTION_UP) acceptFullscreenOffer()
                true
            }
            else -> false
        }
    }

    // ---------- Полноэкранное видео ----------

    override fun onEnterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (fullscreenView != null) {
            callback.onCustomViewHidden()
            return
        }
        fullscreenView = view
        fullscreenCallback = callback
        hideFullscreenOffer()
        fsArmToken = null
        ui.urlBar.visibility = View.GONE
        ui.blockedBadge.visibility = View.GONE
        ui.fullscreenContainer.addView(view)
        ui.fullscreenContainer.visibility = View.VISIBLE
        ui.webView.visibility = View.INVISIBLE
        hideSystemBars()
        remote.onVideoFullscreen(true)
        // На телефоне видео на весь экран — горизонтально
        if (!isTv) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        updateTouchUi()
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
        remote.onVideoFullscreen(false)
        if (!isTv) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        updateTouchUi()
        showBlockedCount(blockedOnPage.get())
        // При выходе WebView заново спрашивает, видно ли окно; при заблокированном экране отвечаем «да»
        if (keepPlaying) ui.webView.post { if (keepPlaying) ui.webView.dispatchWindowVisibilityChanged(View.VISIBLE) }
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
        blockedOnPage.set(0)
        filterNanosOnPage.set(0)
        hideFullscreenOffer()
        if (PlaybackService.active) {
            if (PlaybackBridge.isYouTube(Domains.hostOf(url.lowercase()))) PlaybackService.update(this, false, playbackTitle())
            else endPlayback()
        }
        pageStartedAt = SystemClock.elapsedRealtime()
        showBlockedCount(0)
    }

    override fun onVisited(url: String) {
        History.record(url, ui.webView.title)
    }

    override fun onTitle(url: String, title: String) {
        History.updateTitle(url, title)
        PlaybackService.updateTitle(playbackTitle())
    }

    override fun onPageFinished(url: String) {
        History.updateTitle(url, ui.webView.title)
        if (pageStartedAt == 0L) return
        lastLoadSeconds = (SystemClock.elapsedRealtime() - pageStartedAt) / 1000f
        pageStartedAt = 0L
        Log.i(
            TAG, "Страница %s: загрузка %.1f с, заблокировано %d, время фильтра %d мс".format(
                url, lastLoadSeconds, blockedOnPage.get(), filterNanosOnPage.get() / 1_000_000,
            )
        )
        updateStats()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    companion object {
        private const val KEY_LAST_URL = "last_url"
        private const val TAG = "ClearTV"
        private const val PICK_HINT_MS = 10_000L
        private const val FS_OFFER_MS = 10_000L
        private const val FS_RESULT_CHECK_MS = 3_000L
        private const val TOKEN_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"
    }
}
