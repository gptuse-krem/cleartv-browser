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
}
