package com.cleartv.browser.home

import java.net.URLEncoder

/**
 * Превращает то, что пользователь ввёл в адресную строку, в URL.
 * Чистая функция без Android-зависимостей — поэтому покрыта обычным JUnit-тестом
 * (аналог xUnit-теста на статический хелпер в .NET).
 */
object UrlInput {
    const val SEARCH_URL = "https://www.google.com/search?q="

    private val hostLikeRegex = Regex("^(localhost|[\\w-]+(\\.[\\w-]+)+|\\d{1,3}(\\.\\d{1,3}){3})(:\\d+)?(/.*)?$")

    fun toUrl(raw: String): String {
        val text = raw.trim()
        if (text.isEmpty()) return ""
        if (text.contains(' ')) return search(text)
        if (text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)) return text
        if (hostLikeRegex.matches(text)) return "https://$text"
        return search(text)
    }

    private fun search(query: String) = SEARCH_URL + URLEncoder.encode(query, "UTF-8")
}
