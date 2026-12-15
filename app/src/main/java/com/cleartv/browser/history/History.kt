package com.cleartv.browser.history

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * История просмотра: хранится в файле history.json в личной папке приложения.
 * Записей может быть сотни, поэтому не в SharedPreferences (как закладки), а отдельным файлом,
 * и пишется он в фоновом потоке, чтобы не тормозить интерфейс.
 * Все вызовы — с главного потока.
 */
object History {
    private lateinit var file: File
    private var list = HistoryList()
    private val writer = Executors.newSingleThreadExecutor()

    val entries: List<HistoryList.Entry> get() = list.entries

    fun init(context: Context) {
        if (::file.isInitialized) return
        file = File(context.filesDir, "history.json")
        list = HistoryList(load())
    }

    fun record(url: String, title: String?) {
        if (list.record(url, title, System.currentTimeMillis())) save()
    }

    fun updateTitle(url: String, title: String?) {
        if (list.updateTitle(url, title)) save()
    }

    fun remove(url: String) {
        if (list.remove(url)) save()
    }

    fun clear() {
        list.clear()
        save()
    }

    private fun load(): List<HistoryList.Entry> = runCatching {
        if (!file.exists()) return emptyList()
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            HistoryList.Entry(o.optString("title"), o.getString("url"), o.getLong("time"))
        }
    }.getOrDefault(emptyList())

    private fun save() {
        val arr = JSONArray()
        list.entries.forEach { arr.put(JSONObject().put("title", it.title).put("url", it.url).put("time", it.time)) }
        val text = arr.toString()
        writer.execute {
            // Пишем во временный файл и переименовываем: при сбое старая история не потеряется
            runCatching {
                val tmp = File(file.parentFile, "history.json.tmp")
                tmp.writeText(text)
                tmp.renameTo(file)
            }
        }
    }
}
