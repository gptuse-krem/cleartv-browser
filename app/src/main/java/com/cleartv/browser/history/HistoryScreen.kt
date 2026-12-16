package com.cleartv.browser.history

import android.app.AlertDialog
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import com.cleartv.adblock.Domains
import com.cleartv.browser.R
import com.cleartv.browser.data.UserData
import java.util.Calendar
import java.util.Date

/**
 * Экран истории: список посещённых страниц, сгруппированный по дням.
 * ListView сам умеет ходить по строкам стрелками пульта (↑/↓), OK — открыть страницу,
 * долгий OK — меню записи. Заголовки дней пропускаются (isEnabled = false).
 */
class HistoryScreen(
    private val root: View,
    private val list: ListView,
    private val empty: TextView,
    private val clearButton: Button,
    private val open: (String) -> Unit,
) {
    private val context = root.context
    private val density = context.resources.displayMetrics.density
    private val adapter = Adapter()

    val isVisible get() = root.visibility == View.VISIBLE

    private sealed interface Row
    private data class Header(val label: String) : Row
    private data class Item(val entry: HistoryList.Entry) : Row

    private var rows: List<Row> = emptyList()

    init {
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            (rows.getOrNull(position) as? Item)?.let { open(it.entry.url) }
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            (rows.getOrNull(position) as? Item)?.let { showItemMenu(it.entry, position) }
            true
        }
        clearButton.setOnClickListener { confirmClear() }
    }

    fun show() {
        rebuild()
        root.visibility = View.VISIBLE
        focusRow(firstItemIndex())
    }

    fun hide() {
        root.visibility = View.GONE
    }

    private fun rebuild() {
        val now = Calendar.getInstance()
        val result = mutableListOf<Row>()
        var lastDay: String? = null
        History.entries.forEach { e ->
            val day = dayLabel(e.time, now)
            if (day != lastDay) { result += Header(day); lastDay = day }
            result += Item(e)
        }
        rows = result
        adapter.notifyDataSetChanged()
        val hasItems = rows.isNotEmpty()
        empty.visibility = if (hasItems) View.GONE else View.VISIBLE
        list.visibility = if (hasItems) View.VISIBLE else View.GONE
        clearButton.isEnabled = hasItems
    }

    private fun firstItemIndex() = rows.indexOfFirst { it is Item }

    private fun focusRow(position: Int) {
        if (position < 0) { clearButton.requestFocus(); return }
        list.requestFocus()
        list.setSelection(position)
    }

    private fun dayLabel(time: Long, now: Calendar): String {
        val c = Calendar.getInstance().apply { timeInMillis = time }
        fun sameDay(a: Calendar, b: Calendar) =
            a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
        val yesterday = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
        return when {
            sameDay(c, now) -> context.getString(R.string.history_today)
            sameDay(c, yesterday) -> context.getString(R.string.history_yesterday)
            else -> DateFormat.getLongDateFormat(context).format(Date(time))
        }
    }

    private fun showItemMenu(e: HistoryList.Entry, position: Int) {
        val items = arrayOf(
            context.getString(R.string.bm_open),
            context.getString(R.string.btn_bookmark),
            context.getString(R.string.history_remove),
        )
        AlertDialog.Builder(context)
            .setTitle(e.title.ifEmpty { e.url })
            .setItems(items) { _, which ->
                when (which) {
                    0 -> open(e.url)
                    1 -> {
                        val added = UserData.addBookmark(e.title, e.url)
                        Toast.makeText(context, if (added) R.string.bookmark_added else R.string.bookmark_exists, Toast.LENGTH_SHORT).show()
                    }
                    2 -> {
                        History.remove(e.url)
                        rebuild()
                        // Фокус — на соседнюю запись, а не в начало списка
                        val next = (position until rows.size).firstOrNull { rows[it] is Item }
                            ?: (position - 1 downTo 0).firstOrNull { rows[it] is Item } ?: -1
                        focusRow(next)
                    }
                }
            }
            .show()
    }

    private fun confirmClear() {
        AlertDialog.Builder(context)
            .setTitle(R.string.history_clear_title)
            .setMessage(R.string.history_clear_message)
            .setPositiveButton(R.string.history_clear_yes) { _, _ ->
                History.clear()
                rebuild()
                clearButton.requestFocus()
                Toast.makeText(context, R.string.history_cleared, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.pick_cancel, null)
            .show()
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (rows[position] is Header) 0 else 1
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = rows[position] is Item

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            when (val row = rows[position]) {
                is Header -> ((convertView as? TextView) ?: headerView()).apply { text = row.label }
                is Item -> ((convertView as? LinearLayout) ?: itemView()).apply { bind(this, row.entry) }
            }

        private fun headerView() = TextView(context).apply {
            textSize = 16f
            setTextColor(context.getColor(R.color.accent))
            setPadding(dp(8), dp(18), dp(8), dp(6))
        }

        private fun itemView() = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            addView(TextView(context).apply {
                textSize = 18f
                setTextColor(context.getColor(R.color.text))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(context).apply {
                textSize = 14f
                setTextColor(context.getColor(R.color.text_hint))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
            })
        }

        private fun bind(view: LinearLayout, e: HistoryList.Entry) {
            val time = DateFormat.getTimeFormat(context).format(Date(e.time))
            (view.getChildAt(0) as TextView).text = e.title.ifEmpty { Domains.hostOf(e.url).removePrefix("www.") }
            (view.getChildAt(1) as TextView).text = "$time · ${e.url.removePrefix("https://").removePrefix("http://")}"
        }
    }

    private fun dp(v: Int) = (v * density).toInt()
}
