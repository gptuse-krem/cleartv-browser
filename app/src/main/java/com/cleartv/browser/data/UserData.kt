package com.cleartv.browser.data

import android.content.Context
import android.content.SharedPreferences
import com.cleartv.adblock.Domains
import org.json.JSONArray
import org.json.JSONObject

/**
 * Всё, что пользователь настроил сам: закладки, белый список, свои правила скрытия, масштаб, ПК-версия.
 * Хранится в SharedPreferences (≈ маленький key-value файл настроек, как user settings в .NET):
 * данных мало, Room/DataStore здесь были бы лишней сложностью.
 * Читается в том числе из фоновых потоков WebView, поэтому разобранные значения лежат в @Volatile-полях.
 */
object UserData {
    data class Bookmark(val title: String, val url: String)

    private lateinit var prefs: SharedPreferences

    @Volatile var bookmarks: List<Bookmark> = emptyList(); private set
    @Volatile private var whitelist: Set<String> = emptySet()
    /** host → селекторы, которые пользователь скрыл сам. */
    @Volatile private var hideRules: Map<String, List<String>> = emptyMap()
    @Volatile private var zoom: Map<String, Int> = emptyMap()
    @Volatile var desktopMode = false; private set

    private val DEFAULT_BOOKMARKS = listOf(
        Bookmark("YouTube", "https://m.youtube.com/"),
        Bookmark("Google", "https://www.google.com/"),
        Bookmark("Kinogo", "https://kinogo.pl/"),
        Bookmark("UASerials", "https://uaserials.com/"),
        Bookmark("Kinokrad", "https://kinokrad.im/"),
        Bookmark("UAKino", "https://uakino.best/"),
        Bookmark("Filmix", "https://filmix.gg/"),
    )

    /** Закладки по умолчанию из старых версий, которые убираем у тех, у кого список уже сохранён. */
    private val REMOVED_DEFAULT_URLS = setOf(
        "https://rutube.ru/", "https://vkvideo.ru/",
        "https://megogo.net/ua", "https://tv.kyivstar.ua/ua/", "https://1plus1.video/",
        "https://watch.plex.tv/on-demand", "https://archive.org/details/feature_films",
    )

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences("user_data", Context.MODE_PRIVATE)
        bookmarks = prefs.getString(KEY_BOOKMARKS, null)?.let(::parseBookmarks) ?: DEFAULT_BOOKMARKS
        migrateDefaults()
        whitelist = prefs.getStringSet(KEY_WHITELIST, emptySet())!!.toSet()
        hideRules = prefs.getString(KEY_HIDE, null)?.let(::parseHideRules) ?: emptyMap()
        zoom = prefs.getString(KEY_ZOOM, null)?.let(::parseZoom) ?: emptyMap()
        desktopMode = prefs.getBoolean(KEY_DESKTOP, false)
    }

    // ---- Закладки ----

    /** false — такая закладка уже есть. */
    fun addBookmark(title: String, url: String): Boolean {
        if (bookmarks.any { it.url == url }) return false
        bookmarks = (bookmarks + Bookmark(title.ifBlank { Domains.hostOf(url) }.take(40), url)).takeLast(MAX_BOOKMARKS)
        saveBookmarks()
        return true
    }

    fun removeBookmark(b: Bookmark) {
        bookmarks = bookmarks - b
        saveBookmarks()
    }

    fun moveBookmark(b: Bookmark, delta: Int) {
        val list = bookmarks.toMutableList()
        val i = list.indexOf(b)
        val j = (i + delta).coerceIn(0, list.size - 1)
        if (i < 0 || i == j) return
        list.removeAt(i); list.add(j, b)
        bookmarks = list
        saveBookmarks()
    }

    /**
     * Разовая миграция (≈ EF-миграция по номеру версии): если пользователь уже сохранял закладки,
     * у него остались старые плитки по умолчанию — убираем их и дописываем новые.
     */
    private fun migrateDefaults() {
        if (prefs.getInt(KEY_DEFAULTS_VERSION, 0) >= DEFAULTS_VERSION) return
        if (prefs.contains(KEY_BOOKMARKS)) {
            val kept = bookmarks.filter { it.url !in REMOVED_DEFAULT_URLS }
            val urls = kept.map { it.url }.toSet()
            bookmarks = (kept + DEFAULT_BOOKMARKS.filter { it.url !in urls }).take(MAX_BOOKMARKS)
            saveBookmarks()
        }
        prefs.edit().putInt(KEY_DEFAULTS_VERSION, DEFAULTS_VERSION).apply()
    }

    private fun saveBookmarks() {
        val arr = JSONArray()
        bookmarks.forEach { arr.put(JSONObject().put("title", it.title).put("url", it.url)) }
        prefs.edit().putString(KEY_BOOKMARKS, arr.toString()).apply()
    }

    private fun parseBookmarks(json: String): List<Bookmark> = runCatching {
        val arr = JSONArray(json)
        (0 until arr.length()).map { arr.getJSONObject(it).let { o -> Bookmark(o.getString("title"), o.getString("url")) } }
    }.getOrDefault(DEFAULT_BOOKMARKS)

    // ---- Белый список ----

    fun isWhitelisted(host: String): Boolean = host.isNotEmpty() && whitelist.any { Domains.matches(host, it) }

    /** Включает/выключает блокировку для сайта. Возвращает новое состояние «в белом списке». */
    fun toggleWhitelist(host: String): Boolean {
        val site = Domains.siteOf(host)
        val now = if (isWhitelisted(host)) {
            whitelist = whitelist.filterNot { Domains.matches(host, it) }.toSet(); false
        } else {
            whitelist = whitelist + site; true
        }
        prefs.edit().putStringSet(KEY_WHITELIST, whitelist).apply()
        return now
    }

    // ---- Свои правила скрытия ----

    fun addHideRule(host: String, selector: String) {
        val site = Domains.siteOf(host)
        val list = hideRules[site].orEmpty()
        if (selector in list) return
        hideRules = hideRules + (site to (list + selector))
        saveHideRules()
    }

    fun hideRuleCount(host: String) = hideRules[Domains.siteOf(host)]?.size ?: 0

    fun clearHideRules(host: String) {
        hideRules = hideRules - Domains.siteOf(host)
        saveHideRules()
    }

    fun userCss(host: String): String {
        val sels = hideRules[Domains.siteOf(host)] ?: return ""
        return sels.joinToString("") { "$it{display:none!important}\n" }
    }

    private fun saveHideRules() {
        val o = JSONObject()
        hideRules.forEach { (k, v) -> o.put(k, JSONArray(v)) }
        prefs.edit().putString(KEY_HIDE, o.toString()).apply()
    }

    private fun parseHideRules(json: String): Map<String, List<String>> = runCatching {
        val o = JSONObject(json)
        o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> (0 until a.length()).map(a::getString) } }
    }.getOrDefault(emptyMap())

    // ---- Масштаб страницы (для каждого сайта свой) ----

    fun zoomFor(host: String): Int = zoom[Domains.siteOf(host)] ?: 100

    fun changeZoom(host: String, delta: Int): Int {
        val value = (zoomFor(host) + delta).coerceIn(50, 250)
        val site = Domains.siteOf(host)
        zoom = if (value == 100) zoom - site else zoom + (site to value)
        val o = JSONObject()
        zoom.forEach { (k, v) -> o.put(k, v) }
        prefs.edit().putString(KEY_ZOOM, o.toString()).apply()
        return value
    }

    private fun parseZoom(json: String): Map<String, Int> = runCatching {
        val o = JSONObject(json)
        o.keys().asSequence().associateWith { o.getInt(it) }
    }.getOrDefault(emptyMap())

    // ---- ПК-версия сайтов ----

    fun toggleDesktopMode(): Boolean {
        desktopMode = !desktopMode
        prefs.edit().putBoolean(KEY_DESKTOP, desktopMode).apply()
        return desktopMode
    }

    private const val MAX_BOOKMARKS = 20
    private const val KEY_BOOKMARKS = "bookmarks"
    private const val KEY_WHITELIST = "whitelist"
    private const val KEY_HIDE = "hide_rules"
    private const val KEY_ZOOM = "zoom"
    private const val KEY_DESKTOP = "desktop_mode"
    private const val KEY_DEFAULTS_VERSION = "defaults_version"
    private const val DEFAULTS_VERSION = 3
}
