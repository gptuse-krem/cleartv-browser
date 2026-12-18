package com.cleartv.adblock

/**
 * Одно сетевое правило в формате Adblock Plus / EasyList, например:
 *   ||ads.example.com^$third-party
 *   /banner/img^
 *   @@||example.com/ads.js$script,domain=example.com
 */
class NetworkRule(
    val text: String,
    val isException: Boolean,
    /** Шаблон без опций и без @@. */
    val pattern: String,
    val matchCase: Boolean,
    val typeMask: Int,
    /** true — только сторонние, false — только свои, null — любые. */
    val thirdParty: Boolean?,
    val includeDomains: List<String>,
    val excludeDomains: List<String>,
    /** Флаги исключений для страницы целиком: $document, $elemhide, $generichide. */
    val pageFlags: Int,
) {
    /** Регулярное выражение строится лениво: из ~80 тыс. правил реально проверяется малая часть. */
    private val regex: Regex? by lazy { compilePattern(pattern, matchCase) }

    fun matches(ctx: RequestContext): Boolean {
        if (!matchesType(ctx.type)) return false
        if (thirdParty != null && thirdParty != ctx.thirdParty) return false
        if (!matchesDomain(ctx.pageHost)) return false
        return matchesUrl(ctx)
    }

    fun matchesType(type: RequestType): Boolean =
        if (type == RequestType.UNKNOWN) typeMask and RequestType.UNKNOWN_COMPATIBLE != 0
        else typeMask and type.bit != 0

    fun matchesDomain(pageHost: String): Boolean {
        if (includeDomains.isNotEmpty() && includeDomains.none { Domains.matches(pageHost, it) }) return false
        if (excludeDomains.isNotEmpty() && excludeDomains.any { Domains.matches(pageHost, it) }) return false
        return true
    }

    fun matchesUrl(ctx: RequestContext): Boolean {
        val r = regex ?: return pattern.isEmpty() || pattern == "*"
        return r.containsMatchIn(if (matchCase) ctx.url else ctx.urlLower)
    }

    override fun toString() = text

    companion object {
        const val FLAG_DOCUMENT = 1
        const val FLAG_ELEMHIDE = 2
        const val FLAG_GENERICHIDE = 4

        private val OPTIONS_REGEX = Regex("^~?[a-z0-9_-]+(=[^,]*)?(,~?[a-z0-9_-]+(=[^,]*)?)*$", RegexOption.IGNORE_CASE)

        /** Опции, которые мы не умеем выполнять: правило с ними пропускаем, чтобы не сломать сайт. */
        private val UNSUPPORTED = setOf(
            "csp", "removeparam", "queryprune", "header", "permissions", "replace", "urltransform", "uritransform",
            "badfilter", "empty", "mp4", "cname", "inline-script", "inline-font", "to", "method", "denyallow",
            "strict1p", "strict3p", "strict-first-party", "strict-third-party", "webrtc", "urlskip", "genericblock",
            "redirect-rule", "sitekey", "rewrite", "jsonprune", "hls", "network", "stealth", "cookie", "app",
            "content", "extension", "jsinject", "urlblock", "specifichide", "shide", "ipaddress",
        )

        /** Разбирает строку списка. null — комментарий, косметика или неподдерживаемое правило. */
        fun parse(line: String): NetworkRule? {
            var text = line.trim()
            if (text.isEmpty() || text[0] == '!' || text[0] == '[') return null
            val original = text
            val exception = text.startsWith("@@")
            if (exception) text = text.substring(2)

            var optionsPart: String? = null
            val dollar = text.lastIndexOf('$')
            if (dollar >= 0) {
                val candidate = text.substring(dollar + 1)
                if (OPTIONS_REGEX.matches(candidate)) {
                    optionsPart = candidate
                    text = text.substring(0, dollar)
                }
            }

            var matchCase = false
            var thirdParty: Boolean? = null
            var include = emptyList<String>()
            var exclude = emptyList<String>()
            var positiveTypes = 0
            var negativeTypes = 0
            var pageFlags = 0

            optionsPart?.split(',')?.forEach { opt ->
                val eq = opt.indexOf('=')
                val rawName = (if (eq >= 0) opt.substring(0, eq) else opt).lowercase()
                val value = if (eq >= 0) opt.substring(eq + 1) else ""
                val negated = rawName.startsWith('~')
                val name = rawName.removePrefix("~")
                when (name) {
                    "third-party", "3p" -> thirdParty = !negated
                    "first-party", "1p" -> thirdParty = negated
                    "match-case" -> matchCase = true
                    "important", "all" -> Unit
                    "domain", "from" -> {
                        val (inc, exc) = parseDomainList(value, '|')
                        include = inc; exclude = exc
                    }
                    "redirect" -> Unit // uBO: блокировать с подменой ответа — для нас просто блокировка
                    "elemhide", "ehide" -> pageFlags = pageFlags or FLAG_ELEMHIDE
                    "generichide", "ghide" -> pageFlags = pageFlags or FLAG_GENERICHIDE
                    in UNSUPPORTED -> return null
                    else -> {
                        val type = RequestType.fromOption(name) ?: return null // неизвестная опция
                        if (type == RequestType.DOCUMENT && exception && !negated) pageFlags = pageFlags or FLAG_DOCUMENT
                        if (negated) negativeTypes = negativeTypes or type.bit
                        else positiveTypes = positiveTypes or type.bit
                    }
                }
            }
            // Блокирующие $elemhide/$generichide не имеют смысла.
            if (!exception && pageFlags != 0) return null
            // Неподдерживаемые домены вида example.* приводят к ложным срабатываниям — пропускаем.
            if (include.any { it.endsWith(".*") } || exclude.any { it.endsWith(".*") }) return null

            var mask = if (positiveTypes != 0) positiveTypes else RequestType.DEFAULT_MASK
            mask = mask and negativeTypes.inv()
            if (mask == 0 && pageFlags == 0) return null

            // Правило без шаблона и без ограничений по доменам блокировало бы всё подряд.
            val bare = text.isEmpty() || text == "*" || text == "|" || text == "||"
            if (bare && include.isEmpty() && pageFlags == 0) return null

            return NetworkRule(
                text = original,
                isException = exception,
                pattern = if (bare) "" else text,
                matchCase = matchCase,
                typeMask = mask,
                thirdParty = thirdParty,
                includeDomains = include,
                excludeDomains = exclude,
                pageFlags = pageFlags,
            )
        }

        fun parseDomainList(value: String, separator: Char): Pair<List<String>, List<String>> {
            val inc = ArrayList<String>()
            val exc = ArrayList<String>()
            for (d in value.split(separator)) {
                val t = d.trim().lowercase()
                if (t.isEmpty()) continue
                if (t.startsWith('~')) exc += t.substring(1) else inc += t
            }
            return inc to exc
        }

        /** Переводит шаблон ABP в регулярное выражение. */
        fun compilePattern(pattern: String, matchCase: Boolean): Regex? {
            if (pattern.isEmpty() || pattern == "*") return null
            if (pattern.length > 2 && pattern.startsWith('/') && pattern.endsWith('/')) {
                return try {
                    val opts = if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
                    Regex(pattern.substring(1, pattern.length - 1), opts)
                } catch (e: Exception) {
                    Regex("(?!)") // некорректная регулярка: никогда не совпадает
                }
            }
            val p = if (matchCase) pattern else pattern.lowercase()
            val sb = StringBuilder()
            var i = 0
            var end = p.length
            if (p.endsWith('|')) end--
            when {
                p.startsWith("||") -> { sb.append("^[a-z][a-z0-9+.-]*://(?:[^/?#]*\\.)?"); i = 2 }
                p.startsWith("|") -> { sb.append('^'); i = 1 }
            }
            while (i < end) {
                when (val c = p[i]) {
                    '*' -> sb.append(".*")
                    '^' -> sb.append("(?:[^\\w\\-.%]|$)")
                    else -> {
                        if (c.isLetterOrDigit() || c == '_') sb.append(c) else sb.append('\\').append(c)
                    }
                }
                i++
            }
            if (end < p.length) sb.append('$')
            return Regex(sb.toString())
        }
    }
}

/** Всё, что известно о запросе. urlLower и хосты считаются один раз на запрос. */
class RequestContext(
    val url: String,
    pageUrl: String,
    val type: RequestType,
) {
    val urlLower: String = url.lowercase()
    val host: String = Domains.hostOf(urlLower)
    val pageHost: String = Domains.hostOf(pageUrl.lowercase()).ifEmpty { host }
    val thirdParty: Boolean = Domains.isThirdParty(host, pageHost)
}
