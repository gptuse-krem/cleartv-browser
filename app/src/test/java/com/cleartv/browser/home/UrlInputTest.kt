package com.cleartv.browser.home

import org.junit.Assert.assertEquals
import org.junit.Test

class UrlInputTest {
    @Test fun keepsFullUrl() =
        assertEquals("https://example.com/a?b=1", UrlInput.toUrl("https://example.com/a?b=1"))

    @Test fun keepsHttp() =
        assertEquals("http://example.com", UrlInput.toUrl("  http://example.com "))

    @Test fun addsHttpsToDomain() =
        assertEquals("https://kinopoisk.ru", UrlInput.toUrl("kinopoisk.ru"))

    @Test fun addsHttpsToDomainWithPath() =
        assertEquals("https://m.youtube.com/watch?v=1", UrlInput.toUrl("m.youtube.com/watch?v=1"))

    @Test fun addsHttpsToIpWithPort() =
        assertEquals("https://192.168.1.10:8080", UrlInput.toUrl("192.168.1.10:8080"))

    @Test fun searchesPhrase() =
        assertEquals(UrlInput.SEARCH_URL + "%D1%84%D0%B8%D0%BB%D1%8C%D0%BC+2024", UrlInput.toUrl("фильм 2024"))

    @Test fun searchesSingleWord() =
        assertEquals(UrlInput.SEARCH_URL + "weather", UrlInput.toUrl("weather"))

    @Test fun emptyStaysEmpty() = assertEquals("", UrlInput.toUrl("   "))
}
