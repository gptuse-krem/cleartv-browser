package com.cleartv.browser.download

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Скачивание байтов: обычный файл (с докачкой после обрыва) и поток HLS (кусочки по порядку в один файл).
 * Без Android, чтобы проверять на обычной JVM с настоящим HTTP-сервером.
 */
class Downloader(
    private val http: Http,
    private val headers: Map<String, String>,
    private val retryDelayMs: Long = 2_000,
    private val cancelled: () -> Boolean = { false },
) {
    /** [onProgress] получает (скачано байт, всего байт или -1). */
    fun file(url: String, out: OutputStream, onProgress: (Long, Long) -> Unit) {
        var pos = 0L
        var total = -1L
        var failures = 0
        while (true) {
            val before = pos
            try {
                http.open(url, headers, if (pos > 0) "$pos-" else null).use { r ->
                    if (pos == 0L) {
                        if (r.contentType == "text/html") throw UnsupportedVideo("Сайт вместо видео прислал страницу")
                        total = r.totalLength
                    } else if (r.code != 206 || total >= 0 && r.totalLength != total) {
                        throw UnsupportedVideo("Связь прервалась, а сайт не умеет продолжать загрузку")
                    }
                    copy(r.body, out) { n -> pos += n; onProgress(pos, total) }
                }
                if (total < 0 || pos >= total) return
                throw IOException("Соединение прервано")
            } catch (e: IOException) {
                failures = if (pos > before) 1 else failures + 1
                // Размер неизвестен — не поймём, всё ли докачали, поэтому не продолжаем
                if (isFinal(e) || failures > MAX_RETRIES || pos > 0 && total < 0) throw e
                pause(failures)
            }
        }
    }

    /** Скачивает все кусочки в [out]. [onProgress] получает (готово кусочков, всего кусочков, скачано байт). */
    fun hls(media: Hls.Media, out: File, tempDir: File, onProgress: (Int, Int, Long) -> Unit) {
        checkSupported(media)
        tempDir.mkdirs()
        val parts = listOfNotNull(media.init) + media.segments
        val pool = Executors.newFixedThreadPool(PARALLEL)
        try {
            out.outputStream().buffered().use { output ->
                val queue = ArrayDeque<Future<File>>()
                var next = 0
                var done = 0
                var bytes = 0L
                while (done < parts.size) {
                    // Держим в работе несколько кусочков сразу, но пишем строго по порядку
                    while (next < parts.size && queue.size < PARALLEL * 2) {
                        val index = next++
                        queue += pool.submit<File> { part(parts[index], File(tempDir, "part-$index")) }
                    }
                    val file = try { queue.removeFirst().get() } catch (e: ExecutionException) { throw e.cause ?: e }
                    checkCancelled()
                    file.inputStream().use { it.copyTo(output, BUFFER) }
                    bytes += file.length()
                    file.delete()
                    onProgress(++done, parts.size, bytes)
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun part(part: Hls.Part, target: File): File {
        var failures = 0
        while (true) {
            try {
                val range = if (part.length >= 0) "${part.offset}-${part.offset + part.length - 1}" else null
                http.open(part.url, headers, range).use { r ->
                    if (range != null && r.code != 206) throw UnsupportedVideo("Сайт не отдаёт видео по частям")
                    target.outputStream().use { out -> copy(r.body, out) {} }
                    if (!r.gzip && r.length >= 0 && target.length() != r.length) throw IOException("Соединение прервано")
                }
                return target
            } catch (e: IOException) {
                if (isFinal(e) || ++failures > MAX_RETRIES) throw e
                pause(failures)
            }
        }
    }

    private inline fun copy(input: java.io.InputStream, out: OutputStream, onBytes: (Int) -> Unit) {
        val buf = ByteArray(BUFFER)
        while (true) {
            checkCancelled()
            val n = input.read(buf)
            if (n < 0) return
            out.write(buf, 0, n)
            onBytes(n)
        }
    }

    private fun isFinal(e: IOException) =
        e is UnsupportedVideo || e is HttpException && e.code in 400..499 && e.code != 408 && e.code != 429

    private fun pause(failures: Int) {
        repeat(failures * 4) { checkCancelled(); Thread.sleep(retryDelayMs / 4) }
    }

    private fun checkCancelled() {
        if (cancelled()) throw CancellationException()
    }

    companion object {
        private const val PARALLEL = 4
        private const val MAX_RETRIES = 5
        private const val BUFFER = 64 * 1024

        fun checkSupported(media: Hls.Media) {
            when {
                media.encrypted -> throw UnsupportedVideo("Видео защищено от копирования")
                media.live -> throw UnsupportedVideo("Это прямой эфир, его нельзя скачать")
                media.mixedInit || media.segments.isEmpty() -> throw UnsupportedVideo("Формат видео не поддерживается")
            }
        }
    }
}

/** Видео в принципе нельзя скачать: повторять бессмысленно, текст показываем пользователю. */
class UnsupportedVideo(message: String) : IOException(message)
