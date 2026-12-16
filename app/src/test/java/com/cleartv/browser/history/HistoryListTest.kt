package com.cleartv.browser.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryListTest {
    @Test fun newestFirst() {
        val h = HistoryList()
        h.record("https://a.com/", "A", 1_000)
        h.record("https://b.com/", "B", 2_000)
        assertEquals(listOf("https://b.com/", "https://a.com/"), h.entries.map { it.url })
    }

    @Test fun skipsServicePages() {
        val h = HistoryList()
        assertFalse(h.record("about:blank", null, 1))
        assertFalse(h.record("data:text/html,x", null, 1))
        assertFalse(h.record("file:///android_asset/x.html", null, 1))
        assertTrue(h.entries.isEmpty())
    }

    @Test fun revisitMovesToTopWithoutDuplicate() {
        val h = HistoryList()
        h.record("https://a.com/", "A", 1_000)
        h.record("https://b.com/", "B", 2_000)
        h.record("https://a.com/", "A2", 300_000)
        assertEquals(2, h.entries.size)
        assertEquals(HistoryList.Entry("A2", "https://a.com/", 300_000), h.entries.first())
    }

    @Test fun keepsOldTitleWhenNewIsEmpty() {
        val h = HistoryList()
        h.record("https://a.com/", "Сайт А", 1_000)
        h.record("https://b.com/", "B", 2_000)
        h.record("https://a.com/", null, 3_000)
        assertEquals("Сайт А", h.entries.first().title)
    }

    @Test fun titleArrivesLater() {
        val h = HistoryList()
        h.record("https://a.com/x", "https://a.com/x", 1_000)
        assertEquals("", h.entries.first().title)
        assertTrue(h.updateTitle("https://a.com/x", "  Страница   X "))
        assertEquals("Страница X", h.entries.first().title)
        assertFalse(h.updateTitle("https://other.com/", "Y"))
    }

    @Test fun limitsSize() {
        val h = HistoryList(maxSize = 3)
        (1..5).forEach { h.record("https://s$it.com/", "S$it", it * 1_000L) }
        assertEquals(listOf("https://s5.com/", "https://s4.com/", "https://s3.com/"), h.entries.map { it.url })
    }

    @Test fun removeAndClear() {
        val h = HistoryList()
        h.record("https://a.com/", "A", 1_000)
        h.record("https://b.com/", "B", 2_000)
        assertTrue(h.remove("https://a.com/"))
        assertFalse(h.remove("https://a.com/"))
        assertEquals(1, h.entries.size)
        h.clear()
        assertTrue(h.entries.isEmpty())
    }

    @Test fun loadedEntriesSortedNewestFirst() {
        val h = HistoryList(listOf(HistoryList.Entry("A", "https://a.com/", 1), HistoryList.Entry("B", "https://b.com/", 5)))
        assertEquals("https://b.com/", h.entries.first().url)
    }
}
