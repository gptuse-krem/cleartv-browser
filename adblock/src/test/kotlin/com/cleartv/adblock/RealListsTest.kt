package com.cleartv.adblock

import org.junit.Assume.assumeTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Прогон на настоящих EasyList + RuAdList (если они скачаны в app/src/main/assets/filters).
 * Печатает статистику и скорость — это замер для этапа 2.
 */
class RealListsTest {
    @Test fun realLists() {
        val dir = File(System.getProperty("filtersDir") ?: "")
        val files = dir.listFiles { f -> f.name.endsWith(".txt") }?.sortedBy { it.name }.orEmpty()
        assumeTrue("Списки фильтров не скачаны: $dir", files.isNotEmpty())

        val t0 = System.nanoTime()
        val builder = AdblockEngine.Builder()
        files.forEach { f -> f.useLines { builder.addLines(it) } }
        val engine = builder.build()
        val buildMs = (System.nanoTime() - t0) / 1_000_000
        println("Списки: ${files.joinToString { "${it.name} (${it.length() / 1024} КБ)" }}")
        println("Разбор: $buildMs мс, ${engine.stats}")

        val urls = listOf(
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js" to true,
            "https://securepubads.g.doubleclick.net/tag/js/gpt.js" to true,
            "https://an.yandex.ru/system/context.js" to true,
            "https://yandex.ru/ads/system/context.js" to true,
            "https://www.google.com/recaptcha/api.js" to false,
            "https://code.jquery.com/jquery-3.7.1.min.js" to false,
            "https://cdn.jsdelivr.net/npm/hls.js@1" to false,
        )
        for ((url, expected) in urls) {
            val r = engine.match(url, "https://example-kino.ru/film/1", RequestType.SCRIPT)
            println("${if (r.blocked) "BLOCK" else "allow"}  $url  ${r.rule ?: ""} ${r.exception?.let { "(исключение $it)" } ?: ""}")
            if (expected) assertTrue("Должно блокироваться: $url", r.blocked)
            else assertFalse("Не должно блокироваться: $url", r.blocked)
        }

        // Скорость: 20 тыс. разных URL
        val sample = (0 until 20_000).map { i ->
            if (i % 2 == 0) "https://cdn$i.example$i.com/static/js/app.$i.js?v=$i"
            else "https://img.site$i.ru/uploads/2026/12/photo-$i-banner.jpg"
        }
        sample.take(1000).forEach { engine.match(it, "https://site.ru/", RequestType.UNKNOWN) } // прогрев
        val t1 = System.nanoTime()
        var blocked = 0
        sample.forEach { if (engine.match(it, "https://site.ru/", RequestType.UNKNOWN).blocked) blocked++ }
        val perReqUs = (System.nanoTime() - t1) / 1000.0 / sample.size
        println("Проверка запроса: %.1f мкс в среднем (заблокировано $blocked из ${sample.size})".format(perReqUs))

        val t2 = System.nanoTime()
        val css = engine.cosmeticCss("https://www.example-kino.ru/", topFrame = true)
        println("CSS для страницы: ${css.length / 1024} КБ, ${(System.nanoTime() - t2) / 1_000_000} мс")
        assertTrue(css.isNotEmpty())
    }
}
