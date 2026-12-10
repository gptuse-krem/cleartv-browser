package com.cleartv.browser.filter

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.cleartv.adblock.AdblockEngine
import com.cleartv.adblock.RequestType
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Связка движка блокировщика с Android: загрузка списков из assets в фоне,
 * определение типа запроса, пустой ответ вместо рекламы.
 * object в Kotlin ≈ static class / singleton в C#.
 */
object FilterService {
    private const val TAG = "ClearTV"
    private const val UPDATE_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000
    private const val PREFS = "filters"
    private const val KEY_UPDATED_AT = "updated_at"

    /** Те же адреса, что в задаче downloadFilters (app/build.gradle.kts). */
    val LISTS = mapOf(
        "easylist.txt" to "https://easylist.to/easylist/easylist.txt",
        "ruadlist.txt" to "https://easylist-downloads.adblockplus.org/advblock.txt",
    )

    private val ready = CountDownLatch(1)
    @Volatile private var started = false
    @Volatile private var updating = false
    private lateinit var app: Context

    @Volatile var engine: AdblockEngine? = null
        private set
    @Volatile var loadTimeMs: Long = 0
        private set
    /** Когда списки последний раз обновлялись (скачаны или пришли с новой версией APK), мс. */
    @Volatile var listsDate: Long = 0
        private set

    private val downloadedDir get() = java.io.File(app.filesDir, "filters")

    fun init(context: Context) {
        if (started) return
        started = true
        app = context.applicationContext
        thread(name = "adblock-init") {
            try {
                engine = buildEngine()
            } catch (t: Throwable) {
                Log.e(TAG, "Не удалось загрузить фильтры", t)
            } finally {
                ready.countDown()
            }
            if (System.currentTimeMillis() - listsDate > UPDATE_INTERVAL_MS) update(null)
        }
    }

    /**
     * Списки берутся из скачанных обновлений, если они новее встроенных в APK, иначе из assets.
     */
    private fun buildEngine(): AdblockEngine {
        val t0 = SystemClock.elapsedRealtime()
        val apkTime = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
        val downloadedAt = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_UPDATED_AT, 0)
        val useDownloaded = downloadedAt > apkTime && LISTS.keys.all { java.io.File(downloadedDir, it).length() > 0 }
        val builder = AdblockEngine.Builder()
        val names = if (useDownloaded) LISTS.keys.toList()
            else app.assets.list("filters").orEmpty().filter { it.endsWith(".txt") }
        for (name in names) {
            val stream = if (useDownloaded) java.io.File(downloadedDir, name).inputStream() else app.assets.open("filters/$name")
            stream.bufferedReader().useLines { builder.addLines(it) }
        }
        // Собственные правила ClearTV (лежат в APK, в git: app/src/main/assets/rules)
        app.assets.list("rules").orEmpty().filter { it.endsWith(".txt") }.forEach { name ->
            app.assets.open("rules/$name").bufferedReader().useLines { builder.addLines(it) }
        }
        val e = builder.build()
        // Прогреваем общий CSS, чтобы первая страница не ждала его построения.
        e.cosmeticCss("https://example.com/", topFrame = true)
        listsDate = if (useDownloaded) downloadedAt else apkTime
        loadTimeMs = SystemClock.elapsedRealtime() - t0
        Log.i(TAG, "Фильтры (${if (useDownloaded) "обновлённые" else "из APK"}) загружены за $loadTimeMs мс: ${e.stats}")
        return e
    }

    /**
     * Скачивает свежие списки и пересобирает движок. Старый движок работает, пока строится новый.
     * [onDone] вызывается с фонового потока: null — успех, иначе текст ошибки.
     */
    fun update(onDone: ((String?) -> Unit)?) {
        if (updating) { onDone?.invoke("Обновление уже идёт"); return }
        updating = true
        thread(name = "adblock-update") {
            val failure = try {
                downloadedDir.mkdirs()
                for ((name, url) in LISTS) {
                    val tmp = java.io.File(downloadedDir, "$name.part")
                    val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 15_000
                    conn.readTimeout = 30_000
                    conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                    check(tmp.length() > 10_000) { "Слишком маленький файл: $url" }
                    if (!tmp.renameTo(java.io.File(downloadedDir, name))) error("Не удалось сохранить $name")
                }
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_UPDATED_AT, System.currentTimeMillis()).commit()
                engine = buildEngine()
                null
            } catch (t: Throwable) {
                Log.w(TAG, "Обновление фильтров не удалось", t)
                t.message ?: t.javaClass.simpleName
            } finally {
                updating = false
            }
            onDone?.invoke(failure)
        }
    }

    /** Ждёт загрузки списков (только в первые секунды после запуска). Нельзя вызывать с UI-потока. */
    fun await(timeoutMs: Long = 4000): AdblockEngine? {
        engine?.let { return it }
        ready.await(timeoutMs, TimeUnit.MILLISECONDS)
        return engine
    }

    /** Пустой ответ: для страницы это как будто ресурс загрузился, но в нём ничего нет. */
    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private val imageExt = setOf("png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "ico", "bmp")
    private val mediaExt = setOf("mp4", "webm", "m3u8", "ts", "m4s", "mp3", "aac", "mpd", "m4a", "ogg")
    private val fontExt = setOf("woff", "woff2", "ttf", "otf", "eot")

    /** WebView не говорит тип запроса — угадываем по заголовку Accept и расширению. */
    fun inferType(request: WebResourceRequest): RequestType {
        val headers = request.requestHeaders
        val accept = (headers["Accept"] ?: headers["accept"] ?: "").lowercase()
        if (headers.keys.any { it.equals("Upgrade", true) }) return RequestType.WEBSOCKET
        if (accept.startsWith("text/html")) return RequestType.SUBDOCUMENT
        if (accept.startsWith("text/css")) return RequestType.STYLESHEET
        if (accept.startsWith("image/")) return RequestType.IMAGE
        val path = request.url.path?.lowercase().orEmpty()
        val ext = path.substringAfterLast('/').substringAfterLast('.', "")
        return when {
            ext == "js" || ext == "mjs" -> RequestType.SCRIPT
            ext == "css" -> RequestType.STYLESHEET
            ext in imageExt -> RequestType.IMAGE
            ext in mediaExt -> RequestType.MEDIA
            ext in fontExt -> RequestType.FONT
            else -> RequestType.UNKNOWN
        }
    }
}
