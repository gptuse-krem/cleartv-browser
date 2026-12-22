package com.cleartv.browser.download

/**
 * Помнит адреса видео, которые запрашивала текущая страница. Сетевые запросы приходят с фоновых потоков,
 * поэтому всё под lock (synchronized ≈ lock в C#).
 */
class VideoFinder {
    data class Candidate(val url: String, val headers: Map<String, String>, val playlist: Boolean)

    private val found = LinkedHashMap<String, Candidate>()
    private var page = ""

    /** Открыта новая страница — прежние находки больше не нужны. */
    @Synchronized
    fun onPage(url: String) {
        if (url == page) return
        page = url
        found.clear()
    }

    /** Любой сетевой запрос страницы; берём только похожие на видео. */
    fun onRequest(url: String, headers: Map<String, String>) {
        val kind = kindOf(url) ?: return
        add(Candidate(url, headers.filterKeys { k -> KEEP_HEADERS.any { it.equals(k, true) } }, kind == Kind.PLAYLIST))
    }

    /** Адрес, который сообщил плеер страницы: расширения в нём может и не быть. */
    fun onPlaying(url: String, headers: Map<String, String>) {
        if (!url.startsWith("http://") && !url.startsWith("https://") || isYouTube(url)) return
        add(Candidate(url, headers, kindOf(url) == Kind.PLAYLIST))
    }

    @Synchronized
    private fun add(c: Candidate) {
        if (c.url in found) return
        found[c.url] = c
        if (found.size > MAX) {
            // Плейлисты ценнее: отдельные файлы могут оказаться кусочками того же видео
            val victim = found.values.firstOrNull { !it.playlist } ?: found.values.first()
            found.remove(victim.url)
        }
    }

    /** Последние найденные — первыми. */
    @Synchronized
    fun candidates(): List<Candidate> = found.values.reversed()

    enum class Kind { PLAYLIST, FILE }

    companion object {
        private const val MAX = 30
        private val KEEP_HEADERS = listOf("Referer", "Origin", "User-Agent")
        private val FILE_EXT = setOf("mp4", "m4v", "webm", "mkv", "mov", "avi")

        fun kindOf(url: String): Kind? {
            if (!url.startsWith("http://") && !url.startsWith("https://") || isYouTube(url)) return null
            val path = url.substringBefore('#').substringBefore('?').substringAfter("://").substringAfter('/', "").lowercase()
            if (".m3u8" in path) return Kind.PLAYLIST
            return if (extension(path) in FILE_EXT) Kind.FILE else null
        }

        private fun extension(path: String) = path.trimEnd('/').substringAfterLast('/').substringAfterLast('.', "")

        /** YouTube не отдаёт видео обычным файлом и запрещает скачивание. */
        fun isYouTube(url: String): Boolean {
            val host = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore(':').lowercase()
            return listOf("youtube.com", "youtube-nocookie.com", "youtu.be", "googlevideo.com").any { host == it || host.endsWith(".$it") }
        }

        /** Имя файла из заголовка страницы: без символов, запрещённых в файловых системах. */
        fun fileName(title: String, suffix: String = ""): String {
            val clean = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim(' ', '.')
            return clean.take(100).trim().ifEmpty { "Видео" } + if (suffix.isEmpty()) "" else " $suffix"
        }

        fun extensionFor(contentType: String, url: String): String = when (contentType) {
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/x-matroska" -> "mkv"
            "video/quicktime" -> "mov"
            else -> extension(url.substringBefore('#').substringBefore('?').substringAfter("://").lowercase())
                .takeIf { it in FILE_EXT } ?: "mp4"
        }

        fun mimeFor(ext: String) = when (ext) {
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "ts" -> "video/mp2ts"
            else -> "video/mp4"
        }
    }
}
