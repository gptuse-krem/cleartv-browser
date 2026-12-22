package com.cleartv.browser.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.text.format.Formatter
import android.util.Log
import android.webkit.CookieManager
import android.widget.Toast
import com.cleartv.browser.R
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.concurrent.thread

/**
 * Скачивает видео в фоне. Foreground service — служба с постоянным уведомлением: Android не останавливает её,
 * когда приложение свёрнуто или экран заблокирован (≈ Windows-служба, но с видимым индикатором).
 * Видео скачиваются по очереди, готовые лежат в «Загрузки/ClearTV».
 * Очередь меняется только на главном потоке, само скачивание — в отдельном.
 */
class DownloadService : Service() {

    class Job(val url: String, val audioUrl: String?, val hls: Boolean, val name: String, val ext: String, val headers: Map<String, String>) {
        @Volatile var cancelled = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Job>()
    private var current: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotifyAt = 0L
    private var lastStartId = 0
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val http = Http { url -> runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull() }
    private val tempRoot by lazy { File(externalCacheDir ?: cacheDir, "video-download") }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.dl_channel), NotificationManager.IMPORTANCE_LOW)
        )
        tempRoot.deleteRecursively() // остатки, если прошлый раз систему выключили посреди загрузки
        // Процессор не засыпает при заблокированном экране, пока идёт загрузка
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ClearTV:download")
            .apply { acquire(MAX_TIME_MS) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_CANCEL) {
            cancelAll()
            if (current == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val job = intent?.let(::readJob)
        if (job != null) queue += job
        startForeground(NOTIFICATION_PROGRESS, progressNotification(current ?: job, "", 0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (current == null) startNext()
        return START_NOT_STICKY
    }

    /** Android 15+: фоновые загрузки ограничены 6 часами в сутки. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelAll()
        Toast.makeText(this, R.string.dl_timeout, Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onDestroy() {
        cancelAll()
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    private fun cancelAll() {
        queue.clear()
        current?.cancelled = true
    }

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId) // если уже пришла новая загрузка, служба продолжит работать
    }

    private fun startNext() {
        val job = queue.removeFirstOrNull() ?: return finish()
        current = job
        thread(name = "video-download") {
            var error: String? = null
            var uri: Uri? = null
            // Папка у каждой загрузки своя: после ошибки или отмены прежние запросы ещё могут доживать
            // и не должны писать в файлы следующего видео
            val tempDir = File(tempRoot, "job-${SystemClock.elapsedRealtimeNanos()}")
            try {
                uri = if (job.hls) downloadHls(job, tempDir) else downloadFile(job)
            } catch (e: CancellationException) {
                Log.i(TAG, "Скачивание отменено: ${job.name}")
            } catch (e: Throwable) {
                Log.w(TAG, "Не удалось скачать ${job.name}", e)
                error = describe(e)
            } finally {
                tempDir.deleteRecursively()
            }
            main.post {
                when {
                    uri != null -> showResult(job, uri, null)
                    !job.cancelled -> showResult(job, null, error ?: "")
                }
                current = null
                startNext()
            }
        }
    }

    // ---------- Само скачивание (фоновый поток) ----------

    private fun downloadFile(job: Job): Uri = save(job.name, job.ext) { uri ->
        val out = contentResolver.openOutputStream(uri) ?: throw IOException("Не удалось создать файл")
        out.use {
            Downloader(http, job.headers) { job.cancelled }.file(job.url, it) { bytes, total ->
                notifyProgress(job, bytes, (bytes / 1024).toInt(), (total / 1024).toInt())
            }
        }
    }

    private fun downloadHls(job: Job, tempDir: File): Uri {
        val downloader = Downloader(http, job.headers) { job.cancelled }
        val video = loadMedia(job.url, job)
        val audio = job.audioUrl?.let { loadMedia(it, job) }
        val total = video.segments.size + (audio?.segments?.size ?: 0)
        tempDir.mkdirs()
        val videoFile = File(tempDir, "video")
        val audioFile = audio?.let { File(tempDir, "audio") }
        downloader.hls(video, videoFile, File(tempDir, "v")) { done, _, bytes -> notifyProgress(job, bytes, done, total) }
        if (audio != null && audioFile != null) {
            val before = videoFile.length()
            downloader.hls(audio, audioFile, File(tempDir, "a")) { done, _, bytes ->
                notifyProgress(job, before + bytes, video.segments.size + done, total)
            }
        }
        main.post { if (current === job) notifications.notify(NOTIFICATION_PROGRESS, progressNotification(job, getString(R.string.dl_saving), 0, 0)) }

        try {
            return save(job.name, "mp4") { uri ->
                val fd = contentResolver.openFileDescriptor(uri, "rw") ?: throw IOException("Не удалось создать файл")
                fd.use { Mp4Remuxer.remux(videoFile, audioFile, it.fileDescriptor, video.durationSec) { job.cancelled } }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (audioFile != null) throw IOException("Не удалось соединить видео и звук", e)
            // Необычный кодек: сохраняем поток как есть, VLC и большинство плееров его откроют
            Log.w(TAG, "Не удалось переложить в mp4, сохраняю как есть", e)
        }
        return save(job.name, if (video.init != null) "mp4" else "ts") { uri ->
            val out = contentResolver.openOutputStream(uri) ?: throw IOException("Не удалось создать файл")
            out.use { o -> videoFile.inputStream().use { it.copyTo(o, 256 * 1024) } }
        }
    }

    private fun loadMedia(url: String, job: Job): Hls.Media {
        val (text, finalUrl) = http.text(url, job.headers)
        return Hls.parse(text, finalUrl) as? Hls.Media ?: throw UnsupportedVideo("Формат видео не поддерживается")
    }

    /**
     * Создаёт файл в «Загрузки/ClearTV» через MediaStore — системный каталог файлов, разрешения не нужны.
     * Пока [write] не закончит, файл скрыт от других приложений; при ошибке он удаляется.
     */
    private fun save(name: String, ext: String, write: (Uri) -> Unit): Uri {
        val uri = contentResolver.insert(
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "$name.$ext")
                put(MediaStore.Downloads.MIME_TYPE, VideoFinder.mimeFor(ext))
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
                put(MediaStore.Downloads.IS_PENDING, 1)
            },
        ) ?: throw IOException("Не удалось создать файл")
        try {
            write(uri)
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Throwable) {
            runCatching { contentResolver.delete(uri, null, null) }
            throw e
        }
    }

    private fun describe(e: Throwable): String = when {
        generateSequence(e) { it.cause }.any { it.message.orEmpty().contains("ENOSPC") } -> getString(R.string.dl_no_space)
        e is HttpException || e is UnsupportedVideo -> e.message.orEmpty()
        e is IOException && e.javaClass == IOException::class.java -> e.message.orEmpty()
        else -> getString(R.string.dl_network_error)
    }

    // ---------- Уведомления ----------

    /** Вызывается часто с фонового потока; уведомление обновляем не чаще раза в секунду. */
    private fun notifyProgress(job: Job, bytes: Long, done: Int, total: Int) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotifyAt < 1000) return
        lastNotifyAt = now
        val percent = if (total > 0) "${done * 100L / total}% · " else ""
        val text = percent + Formatter.formatShortFileSize(this, bytes)
        main.post { if (current === job && !job.cancelled) notifications.notify(NOTIFICATION_PROGRESS, progressNotification(job, text, done, total)) }
    }

    private fun progressNotification(job: Job?, text: String, done: Int, total: Int): Notification {
        val cancel = PendingIntent.getService(
            this, 0, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        val waiting = if (queue.isNotEmpty() && current != null) " · " + getString(R.string.dl_queue, queue.size) else ""
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(job?.name ?: getString(R.string.app_name))
            .setContentText(text + waiting)
            .setProgress(total.coerceAtLeast(0), done, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.pick_cancel), cancel).build())
            .build()
    }

    private fun showResult(job: Job, uri: Uri?, error: String?) {
        val title = getString(if (uri != null) R.string.dl_done else R.string.dl_failed)
        // На проекторе уведомлений почти не видно, поэтому ещё и всплывающий текст
        Toast.makeText(this, "$title: ${error?.ifEmpty { null } ?: job.name}", Toast.LENGTH_LONG).show()
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(if (uri != null) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
            .setContentTitle(title)
            .setContentText(if (error.isNullOrEmpty()) job.name else "${job.name}: $error")
            .setAutoCancel(true)
        val id = nextResultId++
        if (uri != null) {
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, contentResolver.getType(uri) ?: "video/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            builder.setContentIntent(PendingIntent.getActivity(this, id, view, PendingIntent.FLAG_IMMUTABLE))
        }
        notifications.notify(id, builder.build())
    }

    companion object {
        const val FOLDER = "ClearTV"
        private const val TAG = "ClearTV"
        private const val CHANNEL = "downloads"
        private const val ACTION_CANCEL = "com.cleartv.browser.CANCEL_DOWNLOADS"
        private const val NOTIFICATION_PROGRESS = 100
        private const val MAX_TIME_MS = 6 * 60 * 60 * 1000L
        private var nextResultId = 1000

        fun start(context: Context, job: Job) {
            context.startForegroundService(
                Intent(context, DownloadService::class.java)
                    .putExtra("url", job.url).putExtra("audio", job.audioUrl).putExtra("hls", job.hls)
                    .putExtra("name", job.name).putExtra("ext", job.ext)
                    .putExtra("headers", job.headers.flatMap { listOf(it.key, it.value) }.toTypedArray())
            )
        }

        private fun readJob(i: Intent): Job? {
            val url = i.getStringExtra("url") ?: return null
            val h = i.getStringArrayExtra("headers").orEmpty()
            return Job(
                url, i.getStringExtra("audio"), i.getBooleanExtra("hls", false),
                i.getStringExtra("name") ?: "Видео", i.getStringExtra("ext") ?: "mp4",
                h.toList().chunked(2).associate { it[0] to it[1] },
            )
        }
    }
}
