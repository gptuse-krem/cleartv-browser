package com.cleartv.browser.browser

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface

/**
 * «Открыть фильм на весь экран?» — мост между страницей и приложением.
 *
 * Как это работает:
 *  1. [SCRIPT] внедряется в каждую страницу и каждый iframe (плееры кинотеатров обычно живут в iframe).
 *     Когда начинает играть большое видео со звуком длиннее минуты, он вызывает [offer].
 *  2. Приложение показывает предложение. Если пользователь согласен — вызывает в странице [armScript].
 *  3. Фрейм с этим видео кладёт поверх себя прозрачный слой и сообщает, где он ([armed]).
 *     Браузеры разрешают requestFullscreen() только в ответ на настоящее касание/клик,
 *     поэтому приложение «касается» этой точки так же, как курсор пульта, а клик по слою
 *     открывает видео на весь экран. Плеер этого касания не видит (пауза не срабатывает).
 *
 * Методы вызываются на фоновом потоке WebView, поэтому всё передаём на главный поток.
 */
class FullscreenOffer(private val listener: Listener) {

    interface Listener {
        /** На странице начал играть фильм. [id] — номер видео внутри его фрейма. */
        fun onFullscreenOffer(id: String)
        /** Слой готов: коснуться точки (fx, fy) — доли ширины и высоты WebView. */
        fun onFullscreenArmed(token: String, fx: Float, fy: Float)
    }

    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun offer(id: String?) {
        if (id == null || !ID.matches(id)) return
        main.post { listener.onFullscreenOffer(id) }
    }

    @JavascriptInterface
    fun armed(token: String?, fx: Float, fy: Float) {
        if (token == null || fx.isNaN() || fy.isNaN()) return
        main.post { listener.onFullscreenArmed(token, fx.coerceIn(0f, 1f), fy.coerceIn(0f, 1f)) }
    }

    companion object {
        const val JS_NAME = "ClearTVVideo"
        val ID = Regex("[a-z0-9]{1,16}")

        /** Выполняется в главном фрейме; сообщение по цепочке postMessage доходит до нужного iframe. */
        fun armScript(id: String, token: String): String {
            require(ID.matches(id) && ID.matches(token))
            return "window.__clearTvFsArm && window.__clearTvFsArm('$id', '$token');"
        }

        const val SCRIPT = """
(function () {
  try {
    if (window.__clearTvFs || typeof ClearTVVideo === 'undefined') return;
    window.__clearTvFs = true;
    var KEY = '__ctvFs';
    var MIN_SECONDS = 60, MIN_AREA = 0.15;
    var pending = null;
    function rnd() { return Math.random().toString(36).slice(2, 10) || 'v'; }
    function fsElement() { return document.fullscreenElement || document.webkitFullscreenElement; }
    function visible(v) {
      var r = v.getBoundingClientRect();
      var vw = innerWidth || 1, vh = innerHeight || 1;
      var w = Math.min(r.right, vw) - Math.max(r.left, 0);
      var h = Math.min(r.bottom, vh) - Math.max(r.top, 0);
      return w > 160 && h > 90 && w * h >= MIN_AREA * vw * vh;
    }
    function check(e) {
      var v = e.target;
      if (!v || v.tagName !== 'VIDEO' || v.paused || v.muted || fsElement()) return;
      var src = v.currentSrc || v.src || '-';
      if (v.__ctvFsSrc === src) return;          // этому видео уже предлагали
      var d = v.duration;
      if (!(d === Infinity || d >= MIN_SECONDS)) return; // реклама, превью, заставки
      if (!visible(v)) return;
      v.__ctvFsSrc = src;
      v.__ctvFsId = rnd();
      pending = v;
      ClearTVVideo.offer(v.__ctvFsId);
    }
    // 'playing' и 'timeupdate' не всплывают, но ловятся на этапе захвата
    document.addEventListener('playing', check, true);
    document.addEventListener('timeupdate', check, true);

    function report(token, x, y) {
      if (window === window.top) ClearTVVideo.armed(token, x / (innerWidth || 1), y / (innerHeight || 1));
      else { var m = {}; m[KEY] = 'at'; m.token = token; m.x = x; m.y = y; parent.postMessage(m, '*'); }
    }
    function arm(id, token) {
      var v = pending;
      if (!v || v.__ctvFsId !== id || !v.isConnected) return false;
      var o = document.createElement('div');
      o.style.cssText = 'position:fixed;left:0;top:0;right:0;bottom:0;width:100vw;height:100vh;' +
        'margin:0;padding:0;border:0;background:transparent;z-index:2147483647;pointer-events:auto;';
      function swallow(ev) { ev.stopPropagation(); }
      ['pointerdown', 'pointerup', 'touchstart', 'touchend', 'mousedown', 'mouseup'].forEach(function (t) {
        o.addEventListener(t, swallow, true);
      });
      o.addEventListener('click', function (ev) {
        ev.stopPropagation();
        ev.preventDefault();
        if (o.parentNode) o.parentNode.removeChild(o);
        try {
          var p = v.requestFullscreen ? v.requestFullscreen() : v.webkitRequestFullscreen && v.webkitRequestFullscreen();
          if (p && p.catch) p.catch(function () {});
        } catch (x) {}
      }, true);
      (document.body || document.documentElement).appendChild(o);
      setTimeout(function () { if (o.parentNode) o.parentNode.removeChild(o); }, 3000);
      var r = v.getBoundingClientRect();
      var x = Math.max(1, Math.min(innerWidth - 1, (Math.max(r.left, 0) + Math.min(r.right, innerWidth)) / 2));
      var y = Math.max(1, Math.min(innerHeight - 1, (Math.max(r.top, 0) + Math.min(r.bottom, innerHeight)) / 2));
      report(token, x, y);
      return true;
    }
    function toChildren(m) {
      for (var i = 0; i < window.frames.length; i++) { try { window.frames[i].postMessage(m, '*'); } catch (x) {} }
    }
    function armOrForward(id, token) {
      if (arm(id, token)) return;
      var m = {}; m[KEY] = 'arm'; m.id = id; m.token = token;
      toChildren(m);
    }
    if (window === window.top) window.__clearTvFsArm = armOrForward;

    window.addEventListener('message', function (e) {
      var m = e.data;
      if (!m || typeof m !== 'object' || !m[KEY]) return;
      if (m[KEY] === 'arm' && e.source === parent) {
        armOrForward(String(m.id), String(m.token));
      } else if (m[KEY] === 'at') {
        // Координаты пришли из дочернего iframe: переводим их в координаты этого фрейма
        var fs = document.querySelectorAll('iframe, frame');
        for (var i = 0; i < fs.length; i++) {
          if (fs[i].contentWindow === e.source) {
            var r = fs[i].getBoundingClientRect();
            report(String(m.token), r.left + fs[i].clientLeft + Number(m.x), r.top + fs[i].clientTop + Number(m.y));
            return;
          }
        }
      }
    });
  } catch (e) {}
})();
"""
    }
}
