package com.cleartv.adblock

/**
 * Косметические правила: example.com##.banner, ##.ad-box, example.com#@#.ad-box.
 * Возвращает CSS, который скрывает подходящие элементы на странице.
 */
class CosmeticFilter {
    private class Entry(val selector: String, val excludeDomains: List<String>)

    /** Общие правила (##sel) без исключений по доменам — общий CSS строится один раз. */
    private val generic = LinkedHashSet<String>()
    /** Общие правила вида ~example.com##sel. */
    private val genericWithExclusions = ArrayList<Entry>()
    private val specific = HashMap<String, MutableList<Entry>>()
    private val exceptions = HashMap<String, MutableSet<String>>()
    private val globalExceptions = HashSet<String>()

    val genericCount get() = generic.size + genericWithExclusions.size
    var specificCount = 0; private set

    private val genericCss: String by lazy { buildCss(generic.asSequence().filter { it !in globalExceptions }) }
    private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 64
    }

    /** true, если строка — косметическое правило (даже неподдерживаемое): сетевым его разбирать нельзя. */
    fun addLine(line: String): Boolean {
        val m = COSMETIC.find(line) ?: return false
        val (domainsPart, separator, selectorRaw) = m.destructured
        val selector = selectorRaw.trim()
        if (separator != "##" && separator != "#@#") return true // расширенный синтаксис: пропускаем
        if (!isSupportedSelector(selector)) return true
        val (include, exclude) = NetworkRule.parseDomainList(domainsPart, ',')
        if (include.any { it.contains('*') } || exclude.any { it.contains('*') }) return true

        if (separator == "#@#") {
            if (include.isEmpty()) globalExceptions += selector
            else include.forEach { exceptions.getOrPut(it) { HashSet() }.add(selector) }
            return true
        }
        when {
            include.isEmpty() && exclude.isEmpty() -> generic += selector
            include.isEmpty() -> genericWithExclusions += Entry(selector, exclude)
            else -> {
                val entry = Entry(selector, exclude)
                include.forEach { specific.getOrPut(it) { ArrayList(2) }.add(entry) }
                specificCount++
            }
        }
        return true
    }

    /** CSS для страницы на хосте [host]. [withGeneric] = false — только правила для этого сайта. */
    fun cssFor(host: String, withGeneric: Boolean): String {
        val key = "$withGeneric|$host"
        synchronized(cache) { cache[key]?.let { return it } }

        val excepted = HashSet<String>()
        Domains.forEachSuffix(host) { s -> exceptions[s]?.let { excepted += it } }

        val selectors = LinkedHashSet<String>()
        Domains.forEachSuffix(host) { s ->
            specific[s]?.forEach { e ->
                if (e.selector !in excepted && e.excludeDomains.none { Domains.matches(host, it) }) selectors += e.selector
            }
        }
        val sb = StringBuilder()
        if (withGeneric) {
            if (excepted.none { it in generic }) sb.append(genericCss)
            else sb.append(buildCss(generic.asSequence().filter { it !in globalExceptions && it !in excepted }))
            genericWithExclusions.forEach { e ->
                if (e.selector !in excepted && e.selector !in globalExceptions &&
                    e.excludeDomains.none { Domains.matches(host, it) }
                ) selectors += e.selector
            }
        }
        sb.append(buildCss(selectors.asSequence()))
        val css = sb.toString()
        synchronized(cache) { cache[key] = css }
        return css
    }

    companion object {
        private val COSMETIC = Regex("^([^\\s/#|@\$\"'^]*?)(##|#@#|#\\?#|#@\\?#|#\\$#|#@\\$#|#%#|#@%#|#\\$\\?#|#@\\$\\?#)(.+)$")

        /** Процедурные псевдоклассы AdGuard/uBO, которые браузер не понимает. */
        private val PROCEDURAL = listOf(
            ":-abp-", ":has-text(", ":contains(", ":xpath(", ":matches-css", ":upward(", ":remove(", ":style(",
            ":min-text-length(", ":watch-attr(", ":others(", ":matches-path(", ":matches-attr(", ":matches-prop(",
            ":nth-ancestor(", ":if(", ":if-not(", ":remove-attr(", ":remove-class(", ":shadow(", ":matches-media(",
        )

        fun isSupportedSelector(s: String): Boolean {
            if (s.isEmpty() || s.startsWith("+js(") || s.startsWith('^') || s.contains('{') || s.contains('}')) return false
            return PROCEDURAL.none { s.contains(it) }
        }

        /** Каждый селектор — отдельное правило: некорректный селектор браузер выбросит, не трогая остальные. */
        fun buildCss(selectors: Sequence<String>): String {
            val sb = StringBuilder()
            for (s in selectors) sb.append(s).append("{display:none!important}\n")
            return sb.toString()
        }
    }
}
