package com.cleartv.browser.home

import android.app.AlertDialog
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.GridLayout
import android.widget.TextView
import com.cleartv.adblock.Domains
import com.cleartv.browser.R
import com.cleartv.browser.data.UserData

/**
 * Главный экран: строка поиска и плитки закладок.
 * Навигация — обычным фокусом Android (стрелки переходят между плитками сами).
 */
class HomeScreen(
    private val root: View,
    private val search: EditText,
    private val grid: GridLayout,
    private val open: (String) -> Unit,
) {
    private val context = root.context
    private val density = context.resources.displayMetrics.density

    val isVisible get() = root.visibility == View.VISIBLE

    init {
        search.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE || enter) {
                val url = UrlInput.toUrl(search.text.toString())
                if (url.isNotEmpty()) open(url)
                true
            } else false
        }
        // Пересчитываем плитки, когда главный экран реально получил новый размер (поворот, вырез камеры).
        // Раньше пересчёт шёл из onConfigurationChanged через post{}, но в этот момент разметка
        // ещё старая — ширина бралась от прошлой ориентации, и плитки оставались «альбомными».
        root.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) root.post { relayout() }
        }
    }

    fun show(continueUrl: String?) {
        rebuild(continueUrl)
        root.visibility = View.VISIBLE
        search.setText("")
        (grid.getChildAt(0) ?: search).requestFocus()
    }

    /** Экран повернули — пересчитать плитки. */
    fun relayout() {
        if (!isVisible) return
        val focused = grid.indexOfChild(grid.focusedChild)
        rebuild(lastContinueUrl)
        if (focused >= 0) grid.getChildAt(focused)?.requestFocus()
    }

    fun hide() {
        root.visibility = View.GONE
    }

    private var lastContinueUrl: String? = null

    /** Ширина плитки и число колонок считаются от ширины экрана, чтобы ряд всегда помещался целиком. */
    private var tileWidth = 0
    private var tileMargin = 0

    private fun computeLayout() {
        tileMargin = (8 * density).toInt()
        // Фактическая ширина главного экрана (уже без отступов под вырез камеры и системные панели)
        val width = if (root.width > 0) root.width else context.resources.displayMetrics.widthPixels
        val available = width - root.paddingLeft - root.paddingRight
        // Узкий экран (телефон в портрете) — плитки поменьше, минимум 2 в ряд
        val narrow = available < 600 * density
        val minTile = ((if (narrow) 140 else 190) * density).toInt()
        val columns = (available / (minTile + 2 * tileMargin)).coerceIn(2, 6)
        grid.columnCount = columns
        tileWidth = available / columns - 2 * tileMargin
    }

    private fun rebuild(continueUrl: String?) {
        lastContinueUrl = continueUrl
        // Сначала убираем старые плитки, потом меняем число колонок. GridLayout запоминает у каждой
        // плитки номер её колонки, и уменьшение columnCount при живых плитках (было 5, стало 2)
        // бросает IllegalArgumentException — это и был вылет при повороте.
        grid.removeAllViews()
        computeLayout()
        if (!continueUrl.isNullOrEmpty()) {
            grid.addView(tile(context.getString(R.string.continue_tile), Domains.hostOf(continueUrl)) { open(continueUrl) })
        }
        UserData.bookmarks.forEach { b ->
            grid.addView(tile(b.title, Domains.hostOf(b.url).removePrefix("www.")) { open(b.url) }.apply {
                setOnLongClickListener { showBookmarkMenu(b); true }
            })
        }
    }

    private fun tile(title: String, subtitle: String, onClick: () -> Unit) = TextView(context).apply {
        text = "$title\n$subtitle"
        textSize = 17f
        setTextColor(0xFFFFFFFF.toInt())
        gravity = Gravity.CENTER
        maxLines = 3
        setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
        setBackgroundResource(R.drawable.focus_bg)
        isFocusable = true
        isClickable = true
        setOnClickListener { onClick() }
        ellipsize = android.text.TextUtils.TruncateAt.END
        // По умолчанию GridLayout выравнивает плитки в ряду по базовой линии текста:
        // плитка с двухстрочным названием «съезжает» вниз. Выравниваем по верху.
        layoutParams = GridLayout.LayoutParams(
            GridLayout.spec(GridLayout.UNDEFINED, GridLayout.TOP),
            GridLayout.spec(GridLayout.UNDEFINED, GridLayout.LEFT),
        ).apply {
            width = tileWidth
            height = (tileWidth * 0.5f).toInt().coerceAtLeast((80 * density).toInt())
            setMargins(tileMargin, tileMargin, tileMargin, tileMargin)
        }
    }

    private fun showBookmarkMenu(b: UserData.Bookmark) {
        val items = arrayOf(
            context.getString(R.string.bm_open),
            context.getString(R.string.bm_left),
            context.getString(R.string.bm_right),
            context.getString(R.string.bm_delete),
        )
        AlertDialog.Builder(context)
            .setTitle(b.title)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> open(b.url)
                    1 -> { UserData.moveBookmark(b, -1); refocus(b) }
                    2 -> { UserData.moveBookmark(b, 1); refocus(b) }
                    3 -> { UserData.removeBookmark(b); rebuild(lastContinueUrl); (grid.getChildAt(0) ?: search).requestFocus() }
                }
            }
            .show()
    }

    private fun refocus(b: UserData.Bookmark) {
        rebuild(lastContinueUrl)
        val offset = if (lastContinueUrl.isNullOrEmpty()) 0 else 1
        val i = UserData.bookmarks.indexOf(b)
        grid.getChildAt(i + offset)?.requestFocus()
    }
}
