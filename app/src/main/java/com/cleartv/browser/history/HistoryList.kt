package com.cleartv.browser.history

/**
 * Логика истории без Android: что записывать, как убирать повторы, сколько хранить.
 * Вынесена отдельно, чтобы покрыть обычными unit-тестами (как чистый класс в .NET без зависимостей от UI).
 *
 * Одна запись на адрес: повторное посещение поднимает запись наверх и обновляет время и заголовок.
 * Самая свежая запись — первая.
 */
class HistoryList(entries: List<Entry> = emptyList(), private val maxSize: Int = MAX_ENTRIES) {
    data class Entry(val title: String, val url: String, val time: Long)

    var entries: List<Entry> = entries.sortedByDescending { it.time }.take(maxSize)
        private set

    /** false — адрес не записываем (служебные страницы) или ничего не изменилось. */
    fun record(url: String, title: String?, time: Long): Boolean {
        if (!isRecordable(url)) return false
        val old = entries.firstOrNull { it.url == url }
        val newTitle = cleanTitle(title, url) ?: old?.title ?: ""
        if (old != null && entries.first() === old && old.title == newTitle && time - old.time < 60_000) return false
        entries = (listOf(Entry(newTitle, url, time)) + entries.filter { it.url != url }).take(maxSize)
        return true
    }

    /** Заголовок страницы часто приходит позже адреса — дописываем его в уже сохранённую запись. */
    fun updateTitle(url: String, title: String?): Boolean {
        val clean = cleanTitle(title, url) ?: return false
        val i = entries.indexOfFirst { it.url == url }
        if (i < 0 || entries[i].title == clean) return false
        entries = entries.toMutableList().also { it[i] = it[i].copy(title = clean) }
        return true
    }

    fun remove(url: String): Boolean {
        val before = entries.size
        entries = entries.filter { it.url != url }
        return entries.size != before
    }

    fun clear() {
        entries = emptyList()
    }

    companion object {
        const val MAX_ENTRIES = 500

        fun isRecordable(url: String): Boolean {
            val u = url.lowercase()
            return (u.startsWith("http://") || u.startsWith("https://")) && u.length > 8
        }

        /** Пустой заголовок или заголовок, совпадающий с адресом (WebView так делает до загрузки), не нужен. */
        private fun cleanTitle(title: String?, url: String): String? {
            val t = title?.trim()?.replace(Regex("\\s+"), " ")
            if (t.isNullOrEmpty()) return null
            if (t == url || url.contains(t) && t.contains("/")) return null
            return t.take(200)
        }
    }
}
