package com.cleartv.browser.download

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Intent
import android.text.format.Formatter
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast
import com.cleartv.browser.R
import kotlin.concurrent.thread

/** Диалоги скачивания: поиск видео на странице, выбор качества и озвучки, запуск загрузки. */
class DownloadUi(
    private val activity: Activity,
    private val webView: WebView,
    private val finder: VideoFinder,
    /** Вызывается перед первой загрузкой: на Android 13+ нужно разрешение на уведомления. */
    private val beforeStart: () -> Unit,
) {
    private val resolver = VideoResolver(Http { CookieManager.getInstance().getCookie(it) })

    /** Кнопка «Скачать» на самом сайте: WebView сам ничего не скачивает, а только сообщает сюда. */
    fun attach() {
        webView.setDownloadListener { url, userAgent, disposition, mime, length ->
            val video = mime.orEmpty().startsWith("video/") || VideoFinder.kindOf(url) == VideoFinder.Kind.FILE
            if (!video || VideoFinder.isYouTube(url)) return@setDownloadListener
            val headers = buildMap {
                put("User-Agent", userAgent)
                webView.url?.takeIf { it.startsWith("http") }?.let { put("Referer", it.substringBefore('#')) }
            }
            val file = URLUtil.guessFileName(url, disposition, mime)
            val option = VideoResolver.Option(url, headers, false, 0, length.coerceAtLeast(0), VideoFinder.extensionFor(mime.orEmpty(), url))
            // Спрашиваем: загрузку могла начать и реклама
            AlertDialog.Builder(activity)
                .setTitle(R.string.dl_confirm)
                .setMessage(listOf(file, sizeText(option)).filter { it.isNotEmpty() }.joinToString("\n"))
                .setPositiveButton(R.string.dl_start) { _, _ -> start(option, null, VideoFinder.fileName(file.substringBeforeLast('.'))) }
                .setNegativeButton(R.string.pick_cancel, null)
                .show()
        }
    }

    fun show() {
        val page = webView.url.orEmpty()
        if (VideoFinder.isYouTube(page)) return message(R.string.dl_youtube)
        val candidates = finder.candidates()
        if (candidates.isEmpty()) return message(R.string.dl_nothing)
        val title = VideoFinder.fileName(webView.title.orEmpty())
        var closed = false
        val searching = AlertDialog.Builder(activity)
            .setMessage(R.string.dl_searching)
            .setNegativeButton(R.string.pick_cancel, null)
            .setOnDismissListener { closed = true }
            .show()
        thread(name = "video-resolve") {
            val result = resolver.resolve(candidates)
            activity.runOnUiThread {
                if (closed || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                searching.dismiss()
                if (result.options.isNotEmpty()) choose(result.options, title)
                else message(result.problem ?: activity.getString(R.string.dl_nothing))
            }
        }
    }

    private fun choose(options: List<VideoResolver.Option>, title: String) {
        val labels = options.map { o ->
            val quality = if (o.height > 0) "${o.height}p" else activity.getString(if (o.hls) R.string.dl_stream else R.string.dl_file, o.ext)
            listOf(quality, sizeText(o)).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setItems(labels.toTypedArray()) { _, i -> chooseAudio(options[i], title) }
            .setNeutralButton(R.string.dl_open_folder) { _, _ -> openDownloads() }
            .setNegativeButton(R.string.pick_cancel, null)
            .show()
    }

    /** Несколько озвучек — спрашиваем, какую скачать. */
    private fun chooseAudio(option: VideoResolver.Option, title: String) {
        val name = title + if (option.height > 0) " ${option.height}p" else ""
        if (option.audios.size < 2) return start(option, option.audios.firstOrNull()?.url, name)
        AlertDialog.Builder(activity)
            .setTitle(R.string.dl_audio)
            .setItems(option.audios.map { it.name.ifEmpty { "—" } }.toTypedArray()) { _, i -> start(option, option.audios[i].url, name) }
            .setNegativeButton(R.string.pick_cancel, null)
            .show()
    }

    private fun start(option: VideoResolver.Option, audioUrl: String?, name: String) {
        beforeStart()
        DownloadService.start(activity, DownloadService.Job(option.url, audioUrl, option.hls, name, option.ext, option.headers))
        Toast.makeText(activity, R.string.dl_started, Toast.LENGTH_LONG).show()
    }

    private fun sizeText(o: VideoResolver.Option): String {
        if (o.size <= 0) return ""
        return (if (o.hls) "≈ " else "") + Formatter.formatShortFileSize(activity, o.size)
    }

    private fun openDownloads() {
        try {
            activity.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
        } catch (e: android.content.ActivityNotFoundException) {
            message(R.string.dl_folder_hint)
        }
    }

    private fun message(text: Int) = message(activity.getString(text))

    private fun message(text: String) {
        AlertDialog.Builder(activity)
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.dl_open_folder) { _, _ -> openDownloads() }
            .show()
    }
}
