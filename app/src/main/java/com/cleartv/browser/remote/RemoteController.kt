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
 *  - VIDEO (включается сам при полноэкранном видео): ←/→ перемотка, OK пауза, ↑/↓ — к курсору.
 *  - PICK / PICK_ADJUST — «скрыть элемент»: курсором выбираем элемент, ↑/↓ расширяем/сужаем, OK скрывает.
 *
 * Медиакнопки пульта (пауза, перемотка) работают в любом режиме.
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

        /** Управление видео на странице: [command] = "seek" (на [seconds]) или "toggle" (пауза/воспроизведение). */
        fun videoCommand(command: String, seconds: Int = 0)
        fun isVideoFullscreen(): Boolean

        /** «Скрыть элемент»: выбрать элемент под курсором. */
        fun pickAt(x: Float, y: Float)
        /** +1 — родитель (шире), -1 — обратно (уже). */
        fun pickAdjust(direction: Int)
        fun pickConfirm()
        fun pickCancel()
        fun onTouchModeChanged(touch: Boolean)
    }

    enum class Mode { CURSOR, SCROLL, VIDEO, PICK, PICK_ADJUST }

    val isPicking get() = mode == Mode.PICK || mode == Mode.PICK_ADJUST

    var mode = Mode.CURSOR
        private set

    private val density = cursor.resources.displayMetrics.density
    private var longPressFired = false

    /**
     * Сенсорный режим (телефон, или пользователь коснулся экрана): курсор спрятан, страница
     * управляется пальцем. Любая стрелка/OK пульта возвращает курсор.
     */
    var touchMode = false
        private set

    fun setTouchMode(enabled: Boolean) {
        if (touchMode == enabled) return
        touchMode = enabled
        updateCursorVisibility()
        host.onTouchModeChanged(enabled)
    }

    private fun updateCursorVisibility() {
        val cursorMode = mode == Mode.CURSOR || mode == Mode.PICK || mode == Mode.PICK_ADJUST
        val show = cursorMode && !touchMode
        cursor.visibility = if (show) View.VISIBLE else View.GONE
        if (show) cursor.wake()
    }

    /** Возвращает true, если клавиша обработана и дальше её передавать не нужно. */
    fun handleKey(event: KeyEvent): Boolean {
        if (touchMode && event.action == KeyEvent.ACTION_DOWN && event.keyCode in POINTER_KEYS) {
            setTouchMode(false) // взяли пульт — показываем курсор
        }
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
                        Mode.VIDEO -> host.videoCommand("toggle")
                        Mode.PICK -> host.pickAt(cursor.pointerX, cursor.pointerY)
                        Mode.PICK_ADJUST -> host.pickConfirm()
                    }
                }
                true
            }

            KeyEvent.KEYCODE_MENU -> {
                if (up) setMode(
                    when {
                        host.isVideoFullscreen() -> if (mode == Mode.VIDEO) Mode.CURSOR else Mode.VIDEO
                        mode == Mode.CURSOR -> Mode.SCROLL
                        else -> Mode.CURSOR
                    }
                )
                true
            }

            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (down && event.repeatCount == 0) host.videoCommand("toggle")
                true
            }

            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                if (down) host.videoCommand("seek", seekStep(event.repeatCount))
                true
            }

            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                if (down) host.videoCommand("seek", -seekStep(event.repeatCount))
                true
            }

            KeyEvent.KEYCODE_SEARCH -> {
                if (up) host.openUrlBar()
                true
            }

            else -> false
        }
    }

    private var modeBeforeVideo = Mode.CURSOR

    fun setMode(newMode: Mode, hint: Boolean = true) {
        val wasPicking = isPicking
        mode = newMode
        updateCursorVisibility()
        if (wasPicking && !isPicking) host.pickCancel()
        if (hint) host.showHint(
            when (newMode) {
                Mode.CURSOR -> com.cleartv.browser.R.string.mode_cursor
                Mode.SCROLL -> com.cleartv.browser.R.string.mode_scroll
                Mode.VIDEO -> com.cleartv.browser.R.string.mode_video
                Mode.PICK -> com.cleartv.browser.R.string.mode_pick
                Mode.PICK_ADJUST -> com.cleartv.browser.R.string.mode_pick_adjust
            }
        )
    }

    /** Видео ушло во весь экран — пульт переключается на управление плеером. */
    fun onVideoFullscreen(entered: Boolean) {
        if (entered) {
            if (mode != Mode.VIDEO) modeBeforeVideo = mode
            setMode(Mode.VIDEO)
        } else if (mode == Mode.VIDEO || mode == Mode.CURSOR) {
            setMode(modeBeforeVideo)
        }
    }

    /** Шаг перемотки: 10 с, при удержании — 30 с, потом 60 с. */
    private fun seekStep(repeat: Int) = when {
        repeat < 5 -> 10
        repeat < 15 -> 30
        else -> 60
    }

    private fun onArrow(keyCode: Int, repeat: Int) {
        val (ux, uy) = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> 0 to -1
            KeyEvent.KEYCODE_DPAD_DOWN -> 0 to 1
            KeyEvent.KEYCODE_DPAD_LEFT -> -1 to 0
            else -> 1 to 0
        }
        when (mode) {
            Mode.VIDEO -> {
                if (ux != 0) host.videoCommand("seek", ux * seekStep(repeat))
                else if (repeat == 0) setMode(Mode.CURSOR) // ↑/↓ — к кнопкам плеера (качество, субтитры)
            }
            Mode.CURSOR, Mode.PICK -> moveCursor(ux, uy, repeat)
            Mode.PICK_ADJUST -> if (uy != 0 && repeat == 0) host.pickAdjust(-uy)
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
        private val POINTER_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER,
        )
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
