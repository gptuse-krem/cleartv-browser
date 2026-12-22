package com.cleartv.browser.device

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration

/**
 * На чём запущено приложение. Определяем один раз при старте.
 *
 *  - TV: Android TV, приставка, проектор (XGIMI MoGo Pro и т. п.). Система сама сообщает
 *    «режим телевизора» (UiModeManager), а у дешёвых проекторов на обычном Android нет сенсорного экрана.
 *  - TABLET: сенсорный экран, у которого меньшая сторона ≥ 600 dp (стандартная граница планшета в Android).
 *  - PHONE: всё остальное.
 */
enum class DeviceKind {
    TV, TABLET, PHONE;

    /** Предлагать ли открыть фильм на весь экран, когда он начинает играть. На телефоне это мешает. */
    val offersFullscreen: Boolean get() = this != PHONE

    companion object {
        const val TABLET_MIN_WIDTH_DP = 600

        /** Чистая логика без Android — её проверяют unit-тесты. */
        fun classify(television: Boolean, touchscreen: Boolean, smallestWidthDp: Int): DeviceKind = when {
            television || !touchscreen -> TV
            smallestWidthDp >= TABLET_MIN_WIDTH_DP -> TABLET
            else -> PHONE
        }

        fun of(context: Context): DeviceKind {
            val uiMode = context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
            return classify(
                television = uiMode.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION,
                touchscreen = context.packageManager.hasSystemFeature("android.hardware.touchscreen"),
                smallestWidthDp = context.resources.configuration.smallestScreenWidthDp,
            )
        }
    }
}
