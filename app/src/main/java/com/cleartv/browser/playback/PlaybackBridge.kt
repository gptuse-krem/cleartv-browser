package com.cleartv.browser.playback

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface

/**
 * Мост «страница YouTube → приложение»: сообщает, играет ли сейчас видео или музыка.
 * По этому сигналу приложение решает, продолжать ли звук после блокировки телефона (см. PlaybackService).
 *
 * Методы вызываются на фоновом потоке WebView, поэтому передаём на главный.
 */
class PlaybackBridge(private val onState: (playing: Boolean) -> Unit) {

    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun state(playing: Boolean) {
        main.post { onState(playing) }
    }

    companion object {
        const val JS_NAME = "ClearTVPlayback"

        /** YouTube и YouTube Music. Встроенные плееры на чужих сайтах сюда не входят. */
        fun isYouTube(host: String) = host == "youtube.com" || host.endsWith(".youtube.com")

        fun command(play: Boolean) = "window.__ctvPlay && window.__ctvPlay.${if (play) "play" else "pause"}();"

        fun setLocked(locked: Boolean) = "window.__ctvPlay && window.__ctvPlay.lock($locked);"

        /**
         * Следит за плеером и не даёт YouTube остановить его из-за блокировки экрана:
         *  - прячет от страницы потерю фокуса окном;
         *  - если страница всё же поставила паузу сразу после блокировки — один раз снимает её;
         *  - пока телефон заблокирован, раз в минуту изображает активность, чтобы не появлялся
         *    вопрос «Продолжить просмотр?» (тот же приём, что в дополнении Mozilla Video Background Play Fix).
         * Беззвучные превью в ленте воспроизведением не считаются.
         */
        const val SCRIPT = """
(function () {
  try {
    if (window !== window.top || window.__ctvPlay || typeof ClearTVPlayback === 'undefined') return;
    var AUTO_PAUSE_MS = 3000, ACTIVITY_MS = 60000;
    var cur = null, locked = false, lockedAt = 0, resumed = false, timer = 0;

    function swallow(e) { if (e.target === window || e.target === document) e.stopImmediatePropagation(); }
    window.addEventListener('blur', swallow, true);
    document.hasFocus = function () { return true; };

    function playing() { return !!cur && !cur.paused && !cur.ended; }
    function report() { ClearTVPlayback.state(playing()); }
    function start(v) { var p = v.play(); if (p && p.catch) p.catch(function () {}); }
    function onStop(e) {
      if (e.target !== cur) return;
      if (e.type === 'pause' && locked && !resumed && !cur.ended && Date.now() - lockedAt < AUTO_PAUSE_MS) {
        resumed = true;
        start(cur);
        return;
      }
      report();
    }
    function adopt(e) {
      var v = e.target;
      if (!(v instanceof HTMLMediaElement) || v.paused || (v.muted && v !== cur)) return;
      if (v !== cur) {
        cur = v;
        // Слушаем сам элемент: если страница уберёт его из документа, событие до document не дойдёт
        ['pause', 'ended', 'emptied'].forEach(function (t) { v.addEventListener(t, onStop); });
      }
      report();
    }
    document.addEventListener('playing', adopt, true);
    document.addEventListener('volumechange', adopt, true);

    function activity() {
      ['keydown', 'keyup'].forEach(function (t) {
        document.dispatchEvent(new KeyboardEvent(t, { bubbles: true, cancelable: true, keyCode: 18, which: 18 }));
      });
    }
    window.__ctvPlay = {
      play: function () { if (cur) start(cur); },
      pause: function () { resumed = true; if (cur) cur.pause(); },
      lock: function (on) {
        locked = on;
        lockedAt = Date.now();
        resumed = false;
        clearInterval(timer);
        if (on) timer = setInterval(activity, ACTIVITY_MS);
        if (cur) report();
      }
    };
  } catch (e) {}
})();
"""
    }
}
