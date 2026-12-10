package com.cleartv.adblock

/** Тип ресурса, как его понимают опции правил ($script, $image, ...). */
enum class RequestType(val bit: Int) {
    DOCUMENT(1 shl 0),
    SUBDOCUMENT(1 shl 1),
    SCRIPT(1 shl 2),
    IMAGE(1 shl 3),
    STYLESHEET(1 shl 4),
    XHR(1 shl 5),
    MEDIA(1 shl 6),
    FONT(1 shl 7),
    OBJECT(1 shl 8),
    PING(1 shl 9),
    WEBSOCKET(1 shl 10),
    OTHER(1 shl 11),
    POPUP(1 shl 12),

    /**
     * WebView не сообщает тип запроса, а по заголовкам и расширению он угадывается не всегда.
     * Такой запрос считаем совпавшим с правилами для «невидимых» типов (скрипты, XHR, медиа...),
     * но не с правилами только для картинок/стилей/фреймов — чтобы не ломать вёрстку.
     */
    UNKNOWN(0);

    companion object {
        /** Типы, на которые действует правило без опций типа (как в Adblock Plus: всё, кроме popup). */
        val DEFAULT_MASK: Int = entries.filter { it != POPUP && it != UNKNOWN }.fold(0) { m, t -> m or t.bit }

        val UNKNOWN_COMPATIBLE: Int =
            SCRIPT.bit or XHR.bit or OTHER.bit or MEDIA.bit or FONT.bit or OBJECT.bit or PING.bit or WEBSOCKET.bit

        fun fromOption(name: String): RequestType? = when (name) {
            "document", "doc" -> DOCUMENT
            "subdocument", "frame" -> SUBDOCUMENT
            "script" -> SCRIPT
            "image" -> IMAGE
            "stylesheet", "css" -> STYLESHEET
            "xmlhttprequest", "xhr" -> XHR
            "media" -> MEDIA
            "font" -> FONT
            "object", "object-subrequest" -> OBJECT
            "ping", "beacon" -> PING
            "websocket" -> WEBSOCKET
            "other" -> OTHER
            "popup" -> POPUP
            else -> null
        }
    }
}
