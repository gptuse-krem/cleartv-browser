package com.cleartv.adblock

/** Работа с доменами без внешних библиотек (упрощённо, без полного Public Suffix List). */
object Domains {
    private val TWO_LEVEL_SUFFIXES = setOf(
        "co.uk", "org.uk", "ac.uk", "com.au", "net.au", "co.jp", "com.br", "com.tr", "co.il", "co.kr",
        "com.ua", "org.ua", "net.ua", "kiev.ua", "in.ua", "com.ru", "org.ru", "net.ru", "msk.ru", "spb.ru",
        "com.by", "com.kz", "org.kz", "com.pl", "com.cn", "com.tw", "com.mx", "com.ar", "co.in", "co.za",
    )

    /** Хост из URL в нижнем регистре, без порта и логина. Пустая строка, если хоста нет. */
    fun hostOf(url: String): String {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return ""
        var start = schemeEnd + 3
        var end = url.length
        for (i in start until url.length) {
            val c = url[i]
            if (c == '/' || c == '?' || c == '#') { end = i; break }
        }
        val at = url.lastIndexOf('@', end - 1)
        if (at >= start) start = at + 1
        var hostEnd = end
        if (url.getOrNull(start) == '[') {
            val close = url.indexOf(']', start)
            if (close in start until end) return url.substring(start, close + 1).lowercase()
        }
        val colon = url.indexOf(':', start)
        if (colon in start until end) hostEnd = colon
        return url.substring(start, hostEnd).lowercase().trimEnd('.')
    }

    /** «Сайт» для сравнения first-party / third-party: example.com, bbc.co.uk. */
    fun siteOf(host: String): String {
        if (host.isEmpty() || host.all { it.isDigit() || it == '.' } || host.startsWith('[')) return host
        val parts = host.split('.')
        if (parts.size <= 2) return host
        val last2 = parts[parts.size - 2] + "." + parts[parts.size - 1]
        return if (last2 in TWO_LEVEL_SUFFIXES) parts[parts.size - 3] + "." + last2 else last2
    }

    fun isThirdParty(requestHost: String, pageHost: String): Boolean =
        pageHost.isNotEmpty() && siteOf(requestHost) != siteOf(pageHost)

    /** host совпадает с domain или является его поддоменом. */
    fun matches(host: String, domain: String): Boolean =
        host == domain || (host.length > domain.length && host.endsWith(domain) && host[host.length - domain.length - 1] == '.')

    /** a.b.example.com → [a.b.example.com, b.example.com, example.com, com] */
    inline fun forEachSuffix(host: String, action: (String) -> Unit) {
        if (host.isEmpty()) return
        var h = host
        while (true) {
            action(h)
            val dot = h.indexOf('.')
            if (dot < 0) return
            h = h.substring(dot + 1)
        }
    }
}
