package com.cleartv.browser.remote

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/**
 * Прозрачный слой поверх WebView, который только рисует указатель.
 * Сам ничего не нажимает и не перехватывает касания — клики делает [RemoteController].
 */
class CursorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val size = 22f * density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); style = Paint.Style.FILL
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF000000.toInt(); style = Paint.Style.STROKE; strokeWidth = 2f * density
        strokeJoin = Paint.Join.ROUND
    }
    private val arrow = Path()

    /** Координаты острия стрелки в пикселях этого View. */
    var pointerX = -1f
        private set
    var pointerY = -1f
        private set

    private val hideRunnable = Runnable { animate().alpha(0f).setDuration(300).start() }

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (pointerX < 0) moveTo(w / 2f, h / 2f) else moveTo(pointerX, pointerY)
    }

    /** Двигает указатель, не выпуская за края. Возвращает, на сколько упёрлись в край (для прокрутки). */
    fun moveBy(dx: Float, dy: Float): Pair<Float, Float> {
        val tx = pointerX + dx
        val ty = pointerY + dy
        moveTo(tx, ty)
        return Pair(tx - pointerX, ty - pointerY)
    }

    fun moveTo(x: Float, y: Float) {
        pointerX = x.coerceIn(0f, (width - 1).coerceAtLeast(0).toFloat())
        pointerY = y.coerceIn(0f, (height - 1).coerceAtLeast(0).toFloat())
        wake()
        invalidate()
    }

    /** Показать указатель и спрятать его снова через несколько секунд бездействия (удобно при просмотре видео). */
    fun wake() {
        removeCallbacks(hideRunnable)
        animate().cancel()
        alpha = 1f
        postDelayed(hideRunnable, HIDE_AFTER_MS)
    }

    override fun onDraw(canvas: Canvas) {
        if (pointerX < 0) return
        val x = pointerX
        val y = pointerY
        arrow.reset()
        arrow.moveTo(x, y)
        arrow.lineTo(x, y + size)
        arrow.lineTo(x + size * 0.28f, y + size * 0.74f)
        arrow.lineTo(x + size * 0.48f, y + size * 1.1f)
        arrow.lineTo(x + size * 0.62f, y + size * 1.03f)
        arrow.lineTo(x + size * 0.43f, y + size * 0.68f)
        arrow.lineTo(x + size * 0.75f, y + size * 0.68f)
        arrow.close()
        canvas.drawPath(arrow, fill)
        canvas.drawPath(arrow, stroke)
    }

    companion object {
        private const val HIDE_AFTER_MS = 5000L
    }
}
