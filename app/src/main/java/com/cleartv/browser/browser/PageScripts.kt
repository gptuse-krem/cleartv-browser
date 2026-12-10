package com.cleartv.browser.browser

/** Скрипты, которые внедряются в начало каждой страницы. */
object PageScripts {
    /**
     * Запрещаем сайтам выбирать кодек AV1.
     * У большинства TV-приставок и проекторов (в том числе MoGo Pro) нет аппаратного декодера AV1,
     * а YouTube в свежем WebView охотно отдаёт AV1 — видео декодируется процессором и тормозит уже на 720p.
     * Без AV1 YouTube переключается на VP9/H.264, которые декодируются аппаратно.
     * (Тот же приём, что в расширениях h264ify / enhanced-h264ify.)
     */
    const val CODEC_FIX = """
(function () {
  try {
    if (window.__clearTvCodec) return;
    window.__clearTvCodec = true;
    var bad = /av01|av1/i;
    function patchMs(MS) {
      if (!MS || !MS.isTypeSupported) return;
      var orig = MS.isTypeSupported.bind(MS);
      MS.isTypeSupported = function (t) { return bad.test(t || '') ? false : orig(t); };
    }
    patchMs(window.MediaSource);
    patchMs(window.ManagedMediaSource);
    patchMs(window.WebKitMediaSource);
    var cpt = HTMLMediaElement.prototype.canPlayType;
    HTMLMediaElement.prototype.canPlayType = function (t) { return bad.test(t || '') ? '' : cpt.call(this, t); };
    var mc = navigator.mediaCapabilities;
    if (mc && mc.decodingInfo) {
      var di = mc.decodingInfo.bind(mc);
      mc.decodingInfo = function (cfg) {
        var ct = (cfg && cfg.video && cfg.video.contentType) || '';
        if (bad.test(ct)) return Promise.resolve({ supported: false, smooth: false, powerEfficient: false });
        return di(cfg);
      };
    }
  } catch (e) {}
})();
"""

    val YOUTUBE_ORIGINS = setOf("https://youtube.com", "https://*.youtube.com", "https://*.youtube-nocookie.com")

    /**
     * Реклама YouTube приходит с тех же серверов, что и видео, поэтому сетевой фильтр её не видит.
     * 1) Вырезаем рекламные блоки (adPlacements, playerAds, adSlots) из ответов плеера —
     *    тот же приём, что json-prune в uBlock Origin.
     * 2) Если реклама всё же началась (YouTube часто меняет формат) — глушим звук,
     *    проматываем её до конца и жмём «Пропустить».
     */
    const val YOUTUBE_ADS = """
(function () {
  try {
    if (window.__clearTvYt) return;
    if (!/(^|\.)youtube(-nocookie)?\.com$/.test(location.hostname)) return;
    window.__clearTvYt = true;
    var KEYS = ['adPlacements', 'playerAds', 'adSlots', 'adBreakHeartbeatParams'];
    function prune(o) {
      try {
        if (!o || typeof o !== 'object') return o;
        for (var i = 0; i < KEYS.length; i++) if (KEYS[i] in o) delete o[KEYS[i]];
        if (o.playerResponse && typeof o.playerResponse === 'object') prune(o.playerResponse);
        if (Array.isArray(o)) for (var j = 0; j < o.length && j < 10; j++) if (o[j] && o[j].playerResponse) prune(o[j].playerResponse);
      } catch (e) {}
      return o;
    }
    var jp = JSON.parse;
    JSON.parse = function () { return prune(jp.apply(this, arguments)); };
    var rj = Response.prototype.json;
    Response.prototype.json = function () { return rj.apply(this, arguments).then(prune); };
    var ipr;
    try {
      Object.defineProperty(window, 'ytInitialPlayerResponse', {
        configurable: true,
        get: function () { return ipr; },
        set: function (v) { ipr = prune(v); }
      });
    } catch (e) {}

    var inAd = false;
    setInterval(function () {
      var player = document.querySelector('.ad-showing, .ad-interrupting');
      var v;
      if (player) {
        v = player.querySelector('video') || document.querySelector('video');
        if (v) {
          v.muted = true;
          if (isFinite(v.duration) && v.duration > 0 && v.currentTime < v.duration - 0.2) v.currentTime = v.duration - 0.1;
        }
        var b = document.querySelector('.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button, .ytp-ad-skip-button-container button, .ytm-skip-ad-button');
        if (b) b.click();
        inAd = true;
      } else if (inAd) {
        inAd = false;
        v = document.querySelector('video');
        if (v) v.muted = false;
      }
    }, 300);
  } catch (e) {}
})();
"""

    /** Команда первому (играющему или самому большому) видео на странице. Возвращает строку для подсказки. */
    fun videoCommand(command: String, seconds: Int) = """
(function (cmd, arg) {
  var vs = [].slice.call(document.querySelectorAll('video'));
  if (!vs.length) return '';
  function score(v) { return (v.paused ? 0 : 2) + (v.offsetWidth * v.offsetHeight > 0 ? 1 : 0); }
  vs.sort(function (a, b) { return score(b) - score(a); });
  var v = vs[0];
  if (cmd === 'seek') {
    var t = v.currentTime + arg;
    if (isFinite(v.duration)) t = Math.min(t, v.duration - 0.5);
    v.currentTime = Math.max(0, t);
  } else if (cmd === 'toggle') {
    if (v.paused) v.play(); else v.pause();
  }
  function f(s) {
    if (!isFinite(s)) return '--:--';
    s = Math.floor(s);
    var h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), x = s % 60;
    return (h ? h + ':' + (m < 10 ? '0' : '') : '') + m + ':' + (x < 10 ? '0' : '') + x;
  }
  var sign = cmd === 'seek' ? (arg > 0 ? '  +' : '  ') + arg + ' с' : '';
  return (v.paused ? '⏸ ' : '▶ ') + f(v.currentTime) + ' / ' + f(v.duration) + sign;
})('$command', $seconds);
"""
}
