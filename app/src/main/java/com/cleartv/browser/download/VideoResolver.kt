package com.cleartv.browser.download

import java.io.IOException

/**
 * Превращает найденные адреса в список «что можно скачать»: качества, размеры.
 * Работает в фоне, ходит в сеть.
 */
class VideoResolver(private val http: Http) {

    data class Option(
        val url: String,
        val headers: Map<String, String>,
        val hls: Boolean,
        /** Высота кадра (1080, 720…), 0 — неизвестна. */
        val height: Int,
        /** Размер в байтах; у HLS — оценка по битрейту. 0 — неизвестен. */
        val size: Long,
        val ext: String,
        val audios: List<Hls.Audio> = emptyList(),
        val fromMaster: Boolean = false,
    )

    /** [problem] — почему ничего нельзя скачать, если [options] пуст, а видео на странице было. */
    data class Result(val options: List<Option>, val problem: String?)

    private class Found(
        val options: List<Option>,
        /** Плейлисты, которые входят в этот: отдельно их не показываем. */
        val nested: Set<String> = emptySet(),
        /** Папки, где лежат кусочки потока. */
        val partDirs: Set<String> = emptySet(),
    )

    fun resolve(candidates: List<VideoFinder.Candidate>): Result {
        var problem: String? = null
        fun tryInspect(c: VideoFinder.Candidate): Found? = try {
            inspect(c)
        } catch (e: UnsupportedVideo) {
            problem = problem ?: e.message
            null
        } catch (e: IOException) {
            null // адрес устарел или это не видео — просто не показываем
        } catch (e: RuntimeException) {
            null // битый плейлист или адрес
        }

        val (playlists, files) = candidates.partition { it.playlist }
        val streams = playlists.take(MAX_CHECKS).mapNotNull(::tryInspect)
        // Кусочки потока тоже бывают .mp4 — не показываем их как отдельные видео
        val partDirs = streams.flatMap { it.partDirs }.toSet()
        val single = files.filter { directory(it.url) !in partDirs }.take(MAX_CHECKS).mapNotNull(::tryInspect)

        val nested = (streams + single).flatMap { it.nested }.toSet()
        val options = (streams + single).flatMap { it.options }.filter { it.url !in nested || it.fromMaster }.distinctBy { it.url }
        val (hls, direct) = options.partition { it.hls }
        return Result(hls + direct.sortedByDescending { it.size }, problem)
    }

    private fun inspect(c: VideoFinder.Candidate): Found {
        if (!c.playlist) {
            http.open(c.url, c.headers, "0-1023").use { r ->
                val head = ByteArray(16)
                var n = 0
                while (n < head.size) { val k = r.body.read(head, n, head.size - n); if (k < 0) break; n += k }
                val text = String(head, 0, n, Charsets.UTF_8)
                if (!Hls.isPlaylist(text)) {
                    if (r.contentType.startsWith("text/") || r.contentType.startsWith("audio/") || r.contentType.startsWith("image/")) {
                        throw IOException("Не видео")
                    }
                    val ext = VideoFinder.extensionFor(r.contentType, c.url)
                    return Found(listOf(Option(c.url, c.headers, false, 0, r.totalLength.coerceAtLeast(0), ext)))
                }
            }
        }
        val (text, url) = http.text(c.url, c.headers)
        return when (val playlist = Hls.parse(text, url)) {
            is Hls.Media -> {
                Downloader.checkSupported(playlist)
                Found(listOf(Option(c.url, c.headers, true, 0, 0, "mp4")), partDirs = partDirs(playlist))
            }
            is Hls.Master -> {
                val best = playlist.variants.firstOrNull() ?: throw UnsupportedVideo("Формат видео не поддерживается")
                val (mediaText, mediaUrl) = http.text(best.url, c.headers)
                val media = Hls.parse(mediaText, mediaUrl) as? Hls.Media ?: throw UnsupportedVideo("Формат видео не поддерживается")
                Downloader.checkSupported(media)
                Found(
                    playlist.variants.map {
                        val size = (it.bandwidth / 8 * media.durationSec).toLong()
                        Option(it.url, c.headers, true, it.height, size, "mp4", it.audios, fromMaster = true)
                    },
                    nested = playlist.allUrls,
                    partDirs = partDirs(media) + playlist.allUrls.map(::directory),
                )
            }
        }
    }

    private fun partDirs(media: Hls.Media) = (media.segments + listOfNotNull(media.init)).map { directory(it.url) }.toSet()

    private fun directory(url: String) = url.substringBefore('?').substringBeforeLast('/')

    private companion object {
        const val MAX_CHECKS = 8
    }
}
