package com.cleartv.adblock

/**
 * Движок блокировщика. Строится один раз из списков (EasyList, RuAdList), дальше только читается,
 * поэтому безопасен для вызова из нескольких потоков (WebView зовёт shouldInterceptRequest из пула потоков).
 */
class AdblockEngine private constructor(
    private val blocking: NetworkIndex,
    private val exceptions: NetworkIndex,
    private val pageRules: List<NetworkRule>,
    private val cosmetic: CosmeticFilter,
    val stats: Stats,
) {
    data class Stats(
        val blockingRules: Int,
        val exceptionRules: Int,
        val hostRules: Int,
        val tokenRules: Int,
        val fallbackRules: Int,
        val genericHideRules: Int,
        val specificHideRules: Int,
        val skippedLines: Int,
    ) {
        val networkRules get() = blockingRules + exceptionRules
        val cosmeticRules get() = genericHideRules + specificHideRules
    }

    data class Result(val blocked: Boolean, val rule: NetworkRule?, val exception: NetworkRule? = null)

    @Volatile private var lastPage: Pair<String, Int>? = null

    /**
     * Блокировать ли запрос [url], сделанный со страницы [pageUrl].
     * Главный документ (то, что пользователь открыл сам) сюда передавать не нужно.
     */
    fun match(url: String, pageUrl: String, type: RequestType): Result {
        if (!url.startsWith("http", ignoreCase = true) && !url.startsWith("ws", ignoreCase = true)) {
            return NOT_BLOCKED
        }
        if (pageFlags(pageUrl) and NetworkRule.FLAG_DOCUMENT != 0) return NOT_BLOCKED
        val ctx = RequestContext(url, pageUrl, type)
        val rule = blocking.find(ctx) ?: return NOT_BLOCKED
        val exception = exceptions.find(ctx)
        return if (exception != null) Result(false, rule, exception) else Result(true, rule)
    }

    /** Флаги @@...$document / $elemhide / $generichide для страницы. Кэш на последнюю страницу. */
    fun pageFlags(pageUrl: String): Int {
        lastPage?.let { (url, flags) -> if (url == pageUrl) return flags }
        if (pageUrl.isEmpty() || pageRules.isEmpty()) return 0
        val ctx = RequestContext(pageUrl, pageUrl, RequestType.DOCUMENT)
        var flags = 0
        for (r in pageRules) {
            if (r.pageFlags and flags.inv() == 0) continue
            if (r.matchesDomain(ctx.pageHost) && r.matchesUrl(ctx)) flags = flags or r.pageFlags
        }
        lastPage = pageUrl to flags
        return flags
    }

    /**
     * CSS для скрытия элементов на странице [pageUrl].
     * [topFrame] = false (iframe) — только правила конкретного сайта, без общих: так дешевле
     * и меньше шансов спрятать элементы встроенного видеоплеера.
     */
    fun cosmeticCss(pageUrl: String, topFrame: Boolean): String {
        val flags = pageFlags(pageUrl)
        if (flags and (NetworkRule.FLAG_DOCUMENT or NetworkRule.FLAG_ELEMHIDE) != 0) return ""
        val host = Domains.hostOf(pageUrl.lowercase())
        if (host.isEmpty()) return ""
        val withGeneric = topFrame && flags and NetworkRule.FLAG_GENERICHIDE == 0
        return cosmetic.cssFor(host, withGeneric)
    }

    class Builder {
        private val blocking = NetworkIndex()
        private val exceptions = NetworkIndex()
        private val pageRules = ArrayList<NetworkRule>()
        private val cosmetic = CosmeticFilter()
        private var blockingCount = 0
        private var exceptionCount = 0
        private var skipped = 0

        fun addLine(line: String): Builder {
            val t = line.trim()
            if (t.isEmpty() || t[0] == '!' || t[0] == '[') return this
            if (cosmetic.addLine(t)) return this
            val rule = NetworkRule.parse(t)
            when {
                rule == null -> skipped++
                rule.pageFlags != 0 -> {
                    pageRules += rule
                    // @@||site^$document,script — кроме флагов страницы может быть и обычным исключением
                    if (rule.typeMask and RequestType.DOCUMENT.bit.inv() != 0 &&
                        rule.typeMask != RequestType.DEFAULT_MASK
                    ) { exceptions.add(rule); exceptionCount++ }
                }
                rule.isException -> { exceptions.add(rule); exceptionCount++ }
                else -> { blocking.add(rule); blockingCount++ }
            }
            return this
        }

        fun addLines(lines: Sequence<String>): Builder {
            lines.forEach { addLine(it) }
            return this
        }

        fun build() = AdblockEngine(
            blocking, exceptions, pageRules, cosmetic,
            Stats(
                blockingRules = blockingCount,
                exceptionRules = exceptionCount + pageRules.size,
                hostRules = blocking.hostRuleCount + exceptions.hostRuleCount,
                tokenRules = blocking.tokenRuleCount + exceptions.tokenRuleCount,
                fallbackRules = blocking.fallbackRuleCount + exceptions.fallbackRuleCount,
                genericHideRules = cosmetic.genericCount,
                specificHideRules = cosmetic.specificCount,
                skippedLines = skipped,
            ),
        )
    }

    companion object {
        private val NOT_BLOCKED = Result(false, null)
    }
}
