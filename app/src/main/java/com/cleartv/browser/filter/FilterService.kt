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

    private val ready = CountDownLatch(1)
    @Volatile private var started = false
    @Volatile var engine: AdblockEngine? = null
        private set
    @Volatile var loadTimeMs: Long = 0
        private set

    fun init(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        thread(name = "adblock-init", priority = Thread.NORM_PRIORITY) {
            val t0 = SystemClock.elapsedRealtime()
            try {
                val builder = AdblockEngine.Builder()
                val files = app.assets.list("filters").orEmpty().filter { it.endsWith(".txt") }
                for (name in files) {
                    app.assets.open("filters/$name").bufferedReader().useLines { builder.addLines(it) }
                }
                val e = builder.build()
                // Прогреваем общий CSS, чтобы первая страница не ждала его построения.
                e.cosmeticCss("https://example.com/", topFrame = true)
                engine = e
                loadTimeMs = SystemClock.elapsedRealtime() - t0
                Log.i(TAG, "Фильтры загружены за $loadTimeMs мс: $files, ${e.stats}")
            } catch (t: Throwable) {
                Log.e(TAG, "Не удалось загрузить фильтры", t)
            } finally {
                ready.countDown()
            }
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
