package com.cleartv.browser.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackBridgeTest {
    @Test fun youtubeSites() {
        for (host in listOf("youtube.com", "m.youtube.com", "www.youtube.com", "music.youtube.com"))
            assertTrue(host, PlaybackBridge.isYouTube(host))
    }

    @Test fun otherSites() {
        for (host in listOf("", "notyoutube.com", "youtube.com.evil.net", "uakino.best"))
            assertFalse(host, PlaybackBridge.isYouTube(host))
    }
}
