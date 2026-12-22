package com.cleartv.browser.download

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.random.Random

/** Скачивание с настоящего локального HTTP-сервера, в том числе с обрывами связи. */
class DownloaderTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var server: ServerSocket
    private val base get() = "http://127.0.0.1:${server.localPort}"
    private val files = ConcurrentHashMap<String, Pair<String, ByteArray>>()
    private val failOnce = ConcurrentHashMap.newKeySet<String>()
    private val hits = ConcurrentHashMap<String, Int>()
    private val seenCookies = ConcurrentHashMap<String, String>()

    @Before fun start() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val socket = try { server.accept() } catch (e: java.io.IOException) { break } // сервер закрыт
                thread(isDaemon = true) { socket.use { runCatching { serve(it) } } }
            }
        }
    }

    @After fun stop() = server.close()

    /** Один запрос на соединение. В тестах Android нет com.sun.net.httpserver, поэтому сервер свой. */
    private fun serve(socket: Socket) {
        val input = socket.getInputStream().bufferedReader()
        val path = input.readLine().split(' ')[1]
        val headers = generateSequence { input.readLine()?.takeIf { it.isNotEmpty() } }
            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val out = socket.getOutputStream()
        fun head(status: String, vararg lines: String) =
            out.write((listOf("HTTP/1.1 $status", "Connection: close") + lines).joinToString("\r\n", postfix = "\r\n\r\n").toByteArray())

        hits.merge(path, 1, Int::plus)
        headers["cookie"]?.let { seenCookies[path] = it }
        if (path == "/redirect") return head("302 Found", "Location: /film.mp4", "Content-Length: 0")
        val (type, data) = files[path] ?: return head("404 Not Found", "Content-Length: 0")
        val range = headers["range"]?.removePrefix("bytes=")
        val from = range?.substringBefore('-')?.toInt() ?: 0
        val to = range?.substringAfter('-')?.toIntOrNull()?.coerceAtMost(data.size - 1) ?: (data.size - 1)
        val size = to - from + 1
        if (range != null) head("206 Partial Content", "Content-Type: $type", "Content-Length: $size", "Content-Range: bytes $from-$to/${data.size}")
        else head("200 OK", "Content-Type: $type", "Content-Length: $size")
        // failOnce: соединение рвётся на середине
        out.write(data, from, if (failOnce.remove(path)) size / 2 else size)
        out.flush()
    }

    private fun http() = Http { "for=" + java.net.URL(it).path }
    private fun downloader(cancelled: () -> Boolean = { false }) = Downloader(http(), emptyMap(), 4, cancelled)

    @Test fun fileResumesAfterDisconnect() {
        val data = Random(1).nextBytes(3_000_000)
        files["/film.mp4"] = "video/mp4" to data
        failOnce += "/film.mp4"
        val out = ByteArrayOutputStream()
        var last = 0L to 0L
        downloader().file("$base/redirect", out) { a, b -> last = a to b }
        assertArrayEquals(data, out.toByteArray())
        assertEquals(3_000_000L to 3_000_000L, last)
        assertEquals(2, hits["/film.mp4"])
        assertEquals("cookie считаются для каждого адреса заново", "for=/film.mp4", seenCookies["/film.mp4"])
    }

    @Test fun missingFileFailsWithoutRetries() {
        val e = assertThrows(HttpException::class.java) { downloader().file("$base/none.mp4", ByteArrayOutputStream()) { _, _ -> } }
        assertEquals(404, e.code)
        assertEquals(1, hits["/none.mp4"])
    }

    @Test fun hlsJoinsPartsInOrder() {
        val parts = List(25) { Random(it).nextBytes(50_000 + it) }
        parts.forEachIndexed { i, b -> files["/v/$i.ts"] = "video/mp2t" to b }
        failOnce += "/v/7.ts"
        val text = "#EXTM3U\n" + parts.indices.joinToString("") { "#EXTINF:4,\n$it.ts\n" } + "#EXT-X-ENDLIST"
        val out = temp.newFile()
        val dir = temp.newFolder()
        var progress = 0 to 0
        downloader().hls(Hls.parse(text, "$base/v/p.m3u8") as Hls.Media, out, dir) { a, b, _ -> progress = a to b }
        assertArrayEquals(parts.reduce { a, b -> a + b }, out.readBytes())
        assertEquals(25 to 25, progress)
        assertTrue("временные файлы удалены", dir.list()!!.isEmpty())
    }

    @Test fun cancelStops() {
        files["/film.mp4"] = "video/mp4" to ByteArray(1_000_000)
        var got = 0L
        assertThrows(CancellationException::class.java) {
            downloader { got > 0 }.file("$base/film.mp4", ByteArrayOutputStream()) { n, _ -> got = n }
        }
        assertTrue(got < 1_000_000)
    }

    @Test fun resolverListsQualitiesOnceAndHidesSegments() {
        val media = "#EXTM3U\n#EXTINF:100,\nseg1.mp4\n#EXT-X-ENDLIST"
        files["/m/master.m3u8"] = "x/y" to ("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=1920x1080\nhd/p.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\nsd/p.m3u8").toByteArray()
        listOf("hd", "sd").forEach {
            files["/m/$it/p.m3u8"] = "x/y" to media.toByteArray()
            files["/m/$it/seg1.mp4"] = "video/mp4" to ByteArray(5000)
        }
        files["/trailer"] = "video/webm" to ByteArray(7000)
        files["/secret.m3u8"] = "x/y" to "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST".toByteArray()

        fun candidate(path: String) = VideoFinder.Candidate(base + path, emptyMap(), path.endsWith("m3u8"))
        val r = VideoResolver(http()).resolve(
            listOf("/m/hd/seg1.mp4", "/m/sd/seg1.mp4", "/m/sd/p.m3u8", "/m/master.m3u8", "/trailer", "/gone.mp4").map(::candidate)
        )
        assertEquals(listOf("/m/hd/p.m3u8", "/m/sd/p.m3u8", "/trailer"), r.options.map { it.url.removePrefix(base) })
        assertEquals(100_000_000L, r.options[0].size)
        assertEquals(7000L, r.options[2].size)
        assertEquals("webm", r.options[2].ext)

        val secret = VideoResolver(http()).resolve(listOf(candidate("/secret.m3u8")))
        assertTrue(secret.options.isEmpty())
        assertEquals("Видео защищено от копирования", secret.problem)
    }
}
