package com.cleartv.browser.download

import java.net.URI

/**
 * Разбор плейлистов HLS (.m3u8) — так большинство онлайн-кинотеатров отдаёт видео:
 * главный плейлист перечисляет качества, плейлист качества — сотни маленьких кусочков видео.
 * Без Android, покрыт unit-тестами.
 */
object Hls {
    data class Audio(val name: String, val url: String?, val default: Boolean)

    data class Variant(val url: String, val height: Int, val bandwidth: Long, val audios: List<Audio>)

    /** Кусочек файла: весь [url] или только байты [offset, offset + length). */
    data class Part(val url: String, val offset: Long = 0, val length: Long = -1)

    sealed interface Playlist
    /** [allUrls] — все вложенные плейлисты, включая резервные и звуковые. */
    data class Master(val variants: List<Variant>, val allUrls: Set<String>) : Playlist
    data class Media(
        val init: Part?,
        val segments: List<Part>,
        val durationSec: Double,
        /** Поток зашифрован (защита от копирования) — такие не скачиваем. */
        val encrypted: Boolean,
        /** Прямой эфир: у плейлиста нет конца. */
        val live: Boolean,
        /** Куски склеены из разных файлов fMP4 — простой склейкой их не собрать. */
        val mixedInit: Boolean,
    ) : Playlist

    fun isPlaylist(text: String) = text.trimStart('\uFEFF', ' ', '\r', '\n').startsWith("#EXTM3U")

    fun parse(text: String, baseUrl: String): Playlist {
        require(isPlaylist(text)) { "Это не плейлист HLS" }
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        return if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) parseMaster(lines, baseUrl) else parseMedia(lines, baseUrl)
    }

    private fun parseMaster(lines: List<String>, base: String): Master {
        val audios = lines.filter { it.startsWith("#EXT-X-MEDIA:") }.map(::attributes)
            .filter { it["TYPE"] == "AUDIO" }
            .groupBy({ it["GROUP-ID"].orEmpty() }) {
                Audio(it["NAME"].orEmpty(), it["URI"]?.let { u -> resolve(base, u) }, it["DEFAULT"] == "YES")
            }
        val variants = mutableListOf<Variant>()
        var info: Map<String, String>? = null
        for (line in lines) {
            if (line.startsWith("#EXT-X-STREAM-INF:")) info = attributes(line)
            else if (!line.startsWith("#")) {
                val i = info ?: continue
                info = null
                variants += Variant(
                    url = resolve(base, line),
                    height = i["RESOLUTION"]?.substringAfter('x', "")?.toIntOrNull() ?: 0,
                    bandwidth = (i["AVERAGE-BANDWIDTH"] ?: i["BANDWIDTH"])?.toLongOrNull() ?: 0,
                    audios = i["AUDIO"]?.let { audios[it] }.orEmpty(),
                )
            }
        }
        // Лучшее качество — первым; одинаковые по высоте варианты (резервные серверы) не повторяем
        return Master(
            variants.sortedWith(compareByDescending<Variant> { it.height }.thenByDescending { it.bandwidth })
                .distinctBy { if (it.height > 0) "h${it.height}" else it.url },
            allUrls = (variants.map { it.url } + audios.values.flatten().mapNotNull { it.url }).toSet(),
        )
    }

    private fun parseMedia(lines: List<String>, base: String): Media {
        val segments = mutableListOf<Part>()
        val inits = mutableListOf<Part>()
        var duration = 0.0
        var encrypted = false
        var range: String? = null
        // BYTERANGE без смещения продолжает предыдущий кусок того же файла
        var lastUrl: String? = null
        var nextOffset = 0L
        for (line in lines) {
            when {
                line.startsWith("#EXTINF:") ->
                    duration += line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                line.startsWith("#EXT-X-KEY:") -> if (attributes(line)["METHOD"] != "NONE") encrypted = true
                line.startsWith("#EXT-X-BYTERANGE:") -> range = line.substringAfter(':')
                line.startsWith("#EXT-X-MAP:") -> {
                    val a = attributes(line)
                    val url = resolve(base, a["URI"].orEmpty())
                    val r = a["BYTERANGE"]
                    inits += if (r == null) Part(url)
                        else Part(url, r.substringAfter('@', "0").toLong(), r.substringBefore('@').toLong())
                }
                !line.startsWith("#") -> {
                    val url = resolve(base, line)
                    val r = range
                    range = null
                    segments += if (r == null) Part(url) else {
                        val length = r.substringBefore('@').trim().toLong()
                        val offset = r.substringAfter('@', "").trim().toLongOrNull() ?: if (url == lastUrl) nextOffset else 0
                        nextOffset = offset + length
                        Part(url, offset, length)
                    }
                    lastUrl = url
                }
            }
        }
        return Media(
            init = inits.firstOrNull(),
            segments = segments,
            durationSec = duration,
            encrypted = encrypted,
            live = lines.none { it == "#EXT-X-ENDLIST" },
            mixedInit = inits.distinct().size > 1,
        )
    }

    private val ATTRIBUTE = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")

    private fun attributes(line: String): Map<String, String> =
        ATTRIBUTE.findAll(line.substringAfter(':')).associate { it.groupValues[1] to it.groupValues[2].trim().trim('"') }

    private fun resolve(base: String, ref: String): String =
        if (ref.startsWith("http://") || ref.startsWith("https://")) ref
        else runCatching { URI(base).resolve(ref).toString() }.getOrElse { java.net.URL(java.net.URL(base), ref).toString() }
}
