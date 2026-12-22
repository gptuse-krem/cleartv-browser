package com.cleartv.browser.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsTest {
    @Test fun masterSortsQualitiesAndResolvesUrls() {
        val m = Hls.parse(
            """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Дубляж, полный",DEFAULT=YES,URI="audio/ua.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Original",DEFAULT=NO,URI="audio/en.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.4d,mp4a.40.2",AUDIO="a"
            360/index.m3u8?t=1
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,AUDIO="a"
            /hd/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080,AUDIO="a"
            https://backup.example/hd.m3u8
            """.trimIndent(), "https://cdn.example/film/master.m3u8",
        ) as Hls.Master
        assertEquals(listOf(1080, 360), m.variants.map { it.height })
        assertEquals("https://cdn.example/hd/index.m3u8", m.variants[0].url)
        assertEquals("https://cdn.example/film/360/index.m3u8?t=1", m.variants[1].url)
        assertEquals(listOf("Дубляж, полный", "Original"), m.variants[0].audios.map { it.name })
        assertEquals("https://cdn.example/film/audio/ua.m3u8", m.variants[0].audios[0].url)
        assertTrue("https://backup.example/hd.m3u8" in m.allUrls)
    }

    @Test fun mediaWithByteRanges() {
        val m = Hls.parse(
            """
            #EXTM3U
            #EXT-X-MAP:URI="v.mp4",BYTERANGE="100@0"
            #EXTINF:4.0,
            #EXT-X-BYTERANGE:500@100
            v.mp4
            #EXTINF:2.5,
            #EXT-X-BYTERANGE:300
            v.mp4
            #EXT-X-ENDLIST
            """.trimIndent(), "https://e.com/a/p.m3u8",
        ) as Hls.Media
        assertEquals(Hls.Part("https://e.com/a/v.mp4", 0, 100), m.init)
        assertEquals(listOf(100L to 500L, 600L to 300L), m.segments.map { it.offset to it.length })
        assertEquals(6.5, m.durationSec, 0.001)
        assertFalse(m.encrypted || m.live || m.mixedInit)
    }

    @Test fun encryptedAndLiveAreRecognised() {
        val m = Hls.parse("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\na.ts", "https://e.com/p.m3u8") as Hls.Media
        assertTrue(m.encrypted)
        assertTrue(m.live)
        val open = Hls.parse("#EXTM3U\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST", "https://e.com/p.m3u8") as Hls.Media
        assertFalse(open.encrypted || open.live)
    }
}
