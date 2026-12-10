package com.cleartv.browser.remote

import android.view.KeyEvent
import android.view.View

/**
 * Превращает нажатия пульта в действия браузера.
 *
 * Режимы:
 *  - CURSOR: стрелки двигают указатель (с ускорением при удержании), OK — клик под указателем,
 *    у края экрана страница прокручивается.
 *  - SCROLL: стрелки прокручивают страницу, OK возвращает в режим курсора.
 *
 * Кнопка «Меню» переключает режим. Долгое нажатие OK (или кнопка «Поиск») открывает адресную строку.
 *
 * Аналогия с .NET: это что-то вроде обработчика PreviewKeyDown на уровне окна,
 * который решает, что делать с клавишей, до того как её получит контрол.
 */
class RemoteController(
    private val cursor: CursorView,
    private val host: Host,
) {
    interface Host {
        /** Клик в точке (x, y) в координатах [CursorView]. */
        fun clickAt(x: Float, y: Float)

        /**
         * Прокрутка того, что находится в точке (fx, fy), на (dx, dy).
         * Все значения — доли видимой области (0..1), чтобы не зависеть от масштаба страницы.
         */
        fun scrollPage(fx: Float, fy: Float, dx: Float, dy: Float, smooth: Boolean)

        fun openUrlBar()
        fun showHint(textRes: Int)
    }

    enum class Mode { CURSOR, SCROLL }

    var mode = Mode.CURSOR
        private set

    private val density = cursor.resources.displayMetrics.density
    private var longPressFired = false

    /** Возвращает true, если клавиша обработана и дальше её передавать не нужно. */
    fun handleKey(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (down) onArrow(event.keyCode, event.repeatCount)
                true
            }

            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down) {
                    if (event.repeatCount == 0) {
                        longPressFired = false
                    } else if (!longPressFired && event.eventTime - event.downTime >= LONG_PRESS_MS) {
                        longPressFired = true
                        host.openUrlBar()
                    }
                } else if (up && !longPressFired) {
                    when (mode) {
                        Mode.CURSOR -> host.clickAt(cursor.pointerX, cursor.pointerY)
                        Mode.SCROLL -> setMode(Mode.CURSOR)
                    }
                }
                true
            }

            KeyEvent.KEYCODE_MENU -> {
                if (up) setMode(if (mode == Mode.CURSOR) Mode.SCROLL else Mode.CURSOR)
                true
            }

            KeyEvent.KEYCODE_SEARCH -> {
                if (up) host.openUrlBar()
                true
            }

            else -> false
        }
    }

    fun setMode(newMode: Mode) {
        mode = newMode
        cursor.visibility = if (newMode == Mode.CURSOR) View.VISIBLE else View.GONE
        if (newMode == Mode.CURSOR) cursor.wake()
        host.showHint(
            if (newMode == Mode.CURSOR) com.cleartv.browser.R.string.mode_cursor
            else com.cleartv.browser.R.string.mode_scroll
        )
    }

    private fun onArrow(keyCode: Int, repeat: Int) {
        val (ux, uy) = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> 0 to -1
            KeyEvent.KEYCODE_DPAD_DOWN -> 0 to 1
            KeyEvent.KEYCODE_DPAD_LEFT -> -1 to 0
            else -> 1 to 0
        }
        when (mode) {
            Mode.CURSOR -> moveCursor(ux, uy, repeat)
            Mode.SCROLL -> host.scrollPage(
                0.5f, 0.5f,
                ux * SCROLL_MODE_STEP_X,
                uy * (if (repeat == 0) SCROLL_MODE_STEP_Y else SCROLL_MODE_REPEAT_STEP_Y),
                smooth = repeat == 0,
            )
        }
    }

    private fun moveCursor(ux: Int, uy: Int, repeat: Int) {
        // Ускорение при удержании: первое нажатие — точное, дальше быстрее.
        val stepDp = (BASE_STEP_DP + ACCEL_DP * repeat.coerceAtMost(MAX_ACCEL_REPEATS))
        val step = stepDp * density
        val (overX, overY) = cursor.moveBy(ux * step, uy * step)
        if (overX != 0f || overY != 0f) {
            // Упёрлись в край — прокручиваем то, что под указателем.
            val w = cursor.width.toFloat().coerceAtLeast(1f)
            val h = cursor.height.toFloat().coerceAtLeast(1f)
            host.scrollPage(
                cursor.pointerX / w, cursor.pointerY / h,
                if (overX != 0f) ux * EDGE_SCROLL_STEP else 0f,
                if (overY != 0f) uy * EDGE_SCROLL_STEP else 0f,
                smooth = false,
            )
        }
    }

    companion object {
        private const val LONG_PRESS_MS = 600L
        private const val BASE_STEP_DP = 10f
        private const val ACCEL_DP = 3f
        private const val MAX_ACCEL_REPEATS = 15
        private const val EDGE_SCROLL_STEP = 0.08f
        private const val SCROLL_MODE_STEP_X = 0.3f
        private const val SCROLL_MODE_STEP_Y = 0.4f
        private const val SCROLL_MODE_REPEAT_STEP_Y = 0.15f
    }
}
