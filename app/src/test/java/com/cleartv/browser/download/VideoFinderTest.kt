package com.cleartv.browser.download

import com.cleartv.browser.download.VideoFinder.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoFinderTest {
    @Test fun recognisesVideoUrls() {
        assertEquals(Kind.FILE, VideoFinder.kindOf("https://e.com/a/film.MP4?token=1"))
        assertEquals(Kind.PLAYLIST, VideoFinder.kindOf("https://e.com/film.mp4:hls:manifest.m3u8"))
        assertNull(VideoFinder.kindOf("https://e.com/seg-1.ts"))
        assertNull(VideoFinder.kindOf("https://e.com/page?file=film.mp4"))
        assertNull(VideoFinder.kindOf("https://film.mp4"))
        assertNull(VideoFinder.kindOf("https://r1.googlevideo.com/x.mp4"))
        assertNull(VideoFinder.kindOf("blob:https://e.com/x.mp4"))
    }

    @Test fun keepsUsefulHeadersAndClearsOnNewPage() {
        val f = VideoFinder()
        f.onPage("https://e.com/1")
        f.onRequest("https://e.com/a.mp4", mapOf("referer" to "https://e.com/", "Range" to "bytes=0-"))
        f.onPage("https://e.com/1") // та же страница
        assertEquals(mapOf("referer" to "https://e.com/"), f.candidates().single().headers)
        f.onPage("https://e.com/2")
        assertTrue(f.candidates().isEmpty())
    }

    @Test fun playlistSurvivesManySegments() {
        val f = VideoFinder()
        f.onRequest("https://e.com/m.m3u8", emptyMap())
        repeat(100) { f.onRequest("https://e.com/seg$it.mp4", emptyMap()) }
        assertTrue(f.candidates().any { it.playlist })
    }

    @Test fun fileNames() {
        assertEquals("Дюна Часть 2", VideoFinder.fileName("Дюна: Часть 2?"))
        assertEquals("Видео", VideoFinder.fileName(" /// "))
        assertEquals("webm", VideoFinder.extensionFor("video/webm", "https://e.com/x"))
        assertEquals("mkv", VideoFinder.extensionFor("application/octet-stream", "https://e.com/x.mkv?a=b.c"))
        assertEquals("mp4", VideoFinder.extensionFor("", "https://e.com/x"))
    }
}
