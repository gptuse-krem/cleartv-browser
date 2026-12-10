package com.cleartv.adblock

/**
 * Быстрый поиск подходящего правила. Вместо перебора десятков тысяч правил:
 *  1) правила вида ||host^... лежат в хеш-таблице по хосту — проверяем только суффиксы хоста запроса;
 *  2) остальные — по «токену» (кусок текста, который обязательно есть в URL): режем URL на токены
 *     и смотрим только правила с этими токенами;
 *  3) немногие правила без токена (регулярки, короткие шаблоны) проверяются перебором.
 */
class NetworkIndex {
    private val byHost = HashMap<String, MutableList<NetworkRule>>()
    private val byToken = HashMap<String, MutableList<NetworkRule>>()
    private val fallback = ArrayList<NetworkRule>()

    var hostRuleCount = 0; private set
    var tokenRuleCount = 0; private set
    val fallbackRuleCount get() = fallback.size

    fun add(rule: NetworkRule) {
        val host = anchoredHost(rule.pattern)
        if (host != null) {
            byHost.getOrPut(host) { ArrayList(1) }.add(rule)
            hostRuleCount++
            return
        }
        val token = bestToken(rule.pattern)
        if (token != null) {
            byToken.getOrPut(token) { ArrayList(1) }.add(rule)
            tokenRuleCount++
        } else {
            fallback.add(rule)
        }
    }

    fun find(ctx: RequestContext): NetworkRule? {
        Domains.forEachSuffix(ctx.host) { suffix ->
            byHost[suffix]?.let { list -> for (r in list) if (r.matches(ctx)) return r }
        }
        if (byToken.isNotEmpty()) {
            val seen = HashSet<String>()
            forEachToken(ctx.urlLower) { token ->
                if (seen.add(token)) byToken[token]?.let { list -> for (r in list) if (r.matches(ctx)) return r }
            }
        }
        for (r in fallback) if (r.matches(ctx)) return r
        return null
    }

    companion object {
        private val IGNORED_TOKENS = setOf("http", "https", "www", "com", "net", "org", "html", "php", "js")

        private fun isTokenChar(c: Char) = c in 'a'..'z' || c in '0'..'9' || c == '%' || c in 'а'..'я' || c == 'ё'

        /** Для ||ads.example.com^ возвращает ads.example.com; для остальных шаблонов — null. */
        fun anchoredHost(pattern: String): String? {
            if (!pattern.startsWith("||")) return null
            val rest = pattern.substring(2).lowercase()
            var n = 0
            while (n < rest.length && (rest[n].isLetterOrDigit() || rest[n] == '.' || rest[n] == '-' || rest[n] == '_')) n++
            val host = rest.substring(0, n)
            if (!host.contains('.') || host.startsWith('.') || host.endsWith('.')) return null
            if (n < rest.length && rest[n] !in "^/:|") return null
            return host
        }

        /**
         * Самый длинный токен шаблона, который гарантированно встречается в URL целиком:
         * с обеих сторон не '*' и не «открытый» край шаблона.
         */
        fun bestToken(pattern: String): String? {
            if (pattern.length > 2 && pattern.startsWith('/') && pattern.endsWith('/')) return null
            val p = pattern.lowercase()
            var end = p.length
            if (p.endsWith('|')) end--
            var best: String? = null
            var i = 0
            while (i < end) {
                if (!isTokenChar(p[i])) { i++; continue }
                val s = i
                while (i < end && isTokenChar(p[i])) i++
                val e = i
                // Слева/справа должен стоять конкретный символ шаблона (или якорь |), а не '*' и не край.
                val leftOk = s > 0 && p[s - 1] != '*'
                val rightOk = if (e == end) end < p.length else p[e] != '*'
                val tok = p.substring(s, e)
                if (leftOk && rightOk && tok.length >= 3 && tok !in IGNORED_TOKENS &&
                    (best == null || tok.length > best.length)
                ) best = tok
            }
            return best
        }

        inline fun forEachToken(urlLower: String, action: (String) -> Unit) {
            var i = 0
            val n = urlLower.length
            while (i < n) {
                val c = urlLower[i]
                if (!(c in 'a'..'z' || c in '0'..'9' || c == '%' || c in 'а'..'я' || c == 'ё')) { i++; continue }
                val s = i
                while (i < n) {
                    val d = urlLower[i]
                    if (d in 'a'..'z' || d in '0'..'9' || d == '%' || d in 'а'..'я' || d == 'ё') i++ else break
                }
                action(urlLower.substring(s, i))
            }
        }
    }
}
