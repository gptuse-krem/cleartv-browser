package com.cleartv.browser.download

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

class HttpException(val code: Int) : IOException("Сервер ответил ошибкой $code")

/**
 * Запросы «от имени страницы»: с её Referer, User-Agent и cookie, иначе многие сайты видео не отдают.
 * Перенаправления проходим сами, чтобы cookie каждого сайта уходили только ему.
 */
class Http(private val cookies: (String) -> String?) {

    class Response(private val conn: HttpURLConnection, val url: String) : Closeable {
        val code: Int = conn.responseCode
        val contentType: String = conn.contentType.orEmpty().substringBefore(';').trim().lowercase()
        val length: Long = conn.contentLengthLong
        /** Полный размер файла, даже если запрошена только его часть; -1 — неизвестен. */
        val totalLength: Long =
            if (code == 206) conn.getHeaderField("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull() ?: -1 else length
        val gzip = conn.contentEncoding.equals("gzip", true)
        val body: InputStream by lazy { conn.inputStream.let { if (gzip) GZIPInputStream(it) else it } }
        override fun close() = conn.disconnect()
    }

    fun open(url: String, headers: Map<String, String>, range: String? = null): Response {
        var current = url
        repeat(MAX_REDIRECTS) {
            val target = URL(current)
            if (target.protocol != "http" && target.protocol != "https") throw IOException("Неподдерживаемый адрес")
            val conn = target.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.setRequestProperty("Accept-Encoding", "identity") // нужны точные размеры
            range?.let { conn.setRequestProperty("Range", "bytes=$it") }
            cookies(current)?.takeIf { it.isNotEmpty() }?.let { conn.setRequestProperty("Cookie", it) }
            val code = try { conn.responseCode } catch (e: IOException) { conn.disconnect(); throw e }
            when (code) {
                200, 206 -> return Response(conn, current)
                301, 302, 303, 307, 308 -> {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    current = URL(target, location ?: throw HttpException(code)).toString()
                }
                else -> { conn.disconnect(); throw HttpException(code) }
            }
        }
        throw IOException("Слишком много перенаправлений")
    }

    /** Возвращает текст и адрес после перенаправлений (от него считаются относительные ссылки плейлиста). */
    fun text(url: String, headers: Map<String, String>): Pair<String, String> = open(url, headers).use { r ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = r.body.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_TEXT) throw IOException("Слишком большой плейлист")
        }
        out.toString("UTF-8") to r.url
    }

    private companion object {
        const val MAX_REDIRECTS = 10
        const val MAX_TEXT = 8 * 1024 * 1024
    }
}
