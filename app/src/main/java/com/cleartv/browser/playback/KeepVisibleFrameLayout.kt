package com.cleartv.browser.playback

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

/**
 * Контейнер полноэкранного видео. В полноэкранном режиме WebView рисует в свой внутренний View,
 * который мы создать сами не можем, поэтому «окно скрыто» приходится перехватывать у его родителя.
 */
class KeepVisibleFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    /** true — вложенные View не узнают, что окно скрыто (экран заблокирован, но звук должен играть). */
    var keepVisible = false

    override fun dispatchWindowVisibilityChanged(visibility: Int) {
        super.dispatchWindowVisibilityChanged(if (keepVisible) View.VISIBLE else visibility)
    }
}
