package com.cleartv.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdblockEngineTest {
    private fun engine(vararg lines: String) = AdblockEngine.Builder().addLines(lines.asSequence()).build()

    private fun AdblockEngine.blocks(url: String, page: String = "https://site.com/", type: RequestType = RequestType.SCRIPT) =
        match(url, page, type).blocked

    @Test fun hostRuleBlocksDomainAndSubdomains() {
        val e = engine("||ads.example.com^")
        assertTrue(e.blocks("https://ads.example.com/x.js"))
        assertTrue(e.blocks("https://cdn.ads.example.com/x.js"))
        assertFalse(e.blocks("https://example.com/ads.js"))
        assertFalse(e.blocks("https://badads.example.com/x.js"))
        assertFalse(e.blocks("https://ads.example.com.evil.org/x.js"))
    }

    @Test fun hostRuleWithPath() {
        val e = engine("||example.com/banners/")
        assertTrue(e.blocks("https://example.com/banners/1.png"))
        assertTrue(e.blocks("https://www.example.com/banners/1.png"))
        assertFalse(e.blocks("https://example.com/news/1.png"))
    }

    @Test fun genericPatternWithWildcardAndSeparator() {
        val e = engine("/adframe/*/banner^")
        assertTrue(e.blocks("https://any.com/adframe/123/banner?x=1"))
        assertTrue(e.blocks("https://any.com/adframe/123/banner"))
        assertFalse(e.blocks("https://any.com/adframe/123/bannerx"))
    }

    @Test fun unanchoredSubstringMatchesInsideWords() {
        val e = engine("-ad-banner.")
        assertTrue(e.blocks("https://x.com/img/top-ad-banner.gif"))
    }

    @Test fun startAndEndAnchors() {
        val e = engine("|https://track.", ".gif|")
        assertTrue(e.blocks("https://track.foo.com/p"))
        assertFalse(e.blocks("https://foo.com/?u=https://track.x"))
        assertTrue(e.blocks("https://foo.com/pixel.gif"))
        assertFalse(e.blocks("https://foo.com/pixel.gif?x=1"))
    }

    @Test fun regexRule() {
        val e = engine("/^https?:\\/\\/[a-z]{8}\\.xyz\\//")
        assertTrue(e.blocks("https://abcdefgh.xyz/a"))
        assertFalse(e.blocks("https://abc.xyz/a"))
    }

    @Test fun exceptionOverridesBlock() {
        val e = engine("||ads.example.com^", "@@||ads.example.com/allowed.js")
        assertTrue(e.blocks("https://ads.example.com/other.js"))
        assertFalse(e.blocks("https://ads.example.com/allowed.js"))
    }

    @Test fun thirdPartyOption() {
        val e = engine("||cdn.net^\$third-party")
        assertTrue(e.blocks("https://cdn.net/a.js", page = "https://site.com/"))
        assertFalse(e.blocks("https://cdn.net/a.js", page = "https://www.cdn.net/"))
    }

    @Test fun domainOption() {
        val e = engine("/popunder.js\$domain=movies.com|~free.movies.com")
        assertTrue(e.blocks("https://x.com/popunder.js", page = "https://movies.com/film"))
        assertTrue(e.blocks("https://x.com/popunder.js", page = "https://www.movies.com/film"))
        assertFalse(e.blocks("https://x.com/popunder.js", page = "https://free.movies.com/film"))
        assertFalse(e.blocks("https://x.com/popunder.js", page = "https://other.com/"))
    }

    @Test fun typeOptions() {
        val e = engine("||img.ads.com^\$image", "||js.ads.com^\$~image")
        assertTrue(e.blocks("https://img.ads.com/a", type = RequestType.IMAGE))
        assertFalse(e.blocks("https://img.ads.com/a", type = RequestType.SCRIPT))
        assertFalse(e.blocks("https://img.ads.com/a", type = RequestType.UNKNOWN))
        assertTrue(e.blocks("https://js.ads.com/a", type = RequestType.SCRIPT))
        assertFalse(e.blocks("https://js.ads.com/a", type = RequestType.IMAGE))
        assertTrue(e.blocks("https://js.ads.com/a", type = RequestType.UNKNOWN))
    }

    @Test fun popupOnlyRuleDoesNotBlockResources() {
        val e = engine("||pop.com^\$popup")
        assertFalse(e.blocks("https://pop.com/a", type = RequestType.SCRIPT))
        assertTrue(e.blocks("https://pop.com/a", type = RequestType.POPUP))
    }

    @Test fun documentExceptionDisablesBlockingOnPage() {
        val e = engine("||ads.com^", "@@||trusted.org^\$document")
        assertTrue(e.blocks("https://ads.com/a", page = "https://news.org/"))
        assertFalse(e.blocks("https://ads.com/a", page = "https://trusted.org/page"))
    }

    @Test fun negatedDocumentExceptionDoesNotDisablePage() {
        val e = engine("||ads.com^", "@@||news.org^\$~document")
        assertTrue(e.blocks("https://ads.com/a", page = "https://news.org/"))
        assertFalse(e.blocks("https://news.org/app.js", page = "https://news.org/"))
    }

    @Test fun unsupportedOptionsAreSkipped() {
        val e = engine("||site.com^\$csp=script-src 'none'", "||x.com^\$removeparam=utm", "\$popup")
        assertFalse(e.blocks("https://site.com/a"))
        assertFalse(e.blocks("https://x.com/a?utm=1"))
        assertEquals(3, e.stats.skippedLines)
    }

    @Test fun commentsAndHeadersIgnored() {
        val e = engine("[Adblock Plus 2.0]", "! Title: test", "")
        assertEquals(0, e.stats.networkRules)
        assertEquals(0, e.stats.skippedLines)
    }

    @Test fun cosmeticGenericAndSpecific() {
        val e = engine("##.ad-banner", "kino.ru##.promo", "~good.com##.sponsored", "kino.ru#@#.ad-banner")
        val other = e.cosmeticCss("https://news.com/", topFrame = true)
        assertTrue(other.contains(".ad-banner{"))
        assertTrue(other.contains(".sponsored{"))
        assertFalse(other.contains(".promo{"))

        val kino = e.cosmeticCss("https://www.kino.ru/film/1", topFrame = true)
        assertTrue(kino.contains(".promo{"))
        assertFalse(kino.contains(".ad-banner{"))

        assertFalse(e.cosmeticCss("https://good.com/", topFrame = true).contains(".sponsored{"))
    }

    @Test fun cosmeticInIframeOnlySpecific() {
        val e = engine("##.ad-banner", "player.com##.overlay-ad")
        val css = e.cosmeticCss("https://player.com/embed/1", topFrame = false)
        assertTrue(css.contains(".overlay-ad{"))
        assertFalse(css.contains(".ad-banner{"))
    }

    @Test fun proceduralCosmeticSkipped() {
        val e = engine("site.com##div:has-text(Реклама)", "site.com##+js(nowoif)", "site.com#?#.a:-abp-has(.b)")
        assertEquals("", e.cosmeticCss("https://site.com/", topFrame = true))
        assertEquals(0, e.stats.skippedLines) // косметику не пытаемся разобрать как сетевые правила
    }

    @Test fun elemhideException() {
        val e = engine("##.ad", "@@||clean.com^\$elemhide", "@@||nogeneric.com^\$generichide", "nogeneric.com##.own")
        assertEquals("", e.cosmeticCss("https://clean.com/", topFrame = true))
        val ng = e.cosmeticCss("https://nogeneric.com/", topFrame = true)
        assertFalse(ng.contains(".ad{"))
        assertTrue(ng.contains(".own{"))
    }

    @Test fun cyrillicDomainsAndPaths() {
        val e = engine("||реклама.рф^", "/баннер/")
        assertTrue(e.blocks("https://реклама.рф/a.js"))
        assertTrue(e.blocks("https://site.ru/баннер/1.png"))
    }

    @Test fun nonHttpIgnored() {
        val e = engine("*\$domain=site.com", "data")
        assertFalse(e.blocks("data:image/png;base64,AAA"))
    }

    @Test fun tokenSelection() {
        assertEquals("adframe", NetworkIndex.bestToken("/adframe/*/banner^"))
        assertEquals(null, NetworkIndex.bestToken("ad*"))
        assertEquals("banner", NetworkIndex.bestToken("/banner."))
        assertEquals("ads.example.com", NetworkIndex.anchoredHost("||ads.example.com^"))
        assertEquals(null, NetworkIndex.anchoredHost("||ads."))
        assertEquals(null, NetworkIndex.anchoredHost("||ads.example.com*"))
    }

    @Test fun hostParsing() {
        assertEquals("a.b.com", Domains.hostOf("https://user:pw@A.b.com:8080/x?y#z"))
        assertEquals("b.co.uk", Domains.siteOf("a.b.co.uk"))
        assertTrue(Domains.isThirdParty("cdn.other.com", "www.site.com"))
        assertFalse(Domains.isThirdParty("img.site.com", "www.site.com"))
    }
}
