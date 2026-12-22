package com.cleartv.browser.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import com.cleartv.browser.MainActivity
import com.cleartv.browser.R

/**
 * Держит приложение живым, пока играет YouTube, и показывает плеер в шторке и на экране блокировки.
 *
 * Сам звук играет WebView в MainActivity. Но без foreground service Android усыпляет приложение вскоре после
 * блокировки экрана (ближайший аналог в .NET — фоновый сервис, о котором система обязана показать уведомление).
 * Запускается, пока приложение ещё на экране: из фона новые Android такой запуск запрещают.
 */
class PlaybackService : Service() {

    /** Кто на самом деле управляет плеером — MainActivity. */
    interface Controller {
        fun onPlaybackCommand(play: Boolean)
        /** Пауза длится слишком долго — пора освобождать ресурсы. */
        fun onPlaybackIdle()
    }

    private val handler = Handler(Looper.getMainLooper())
    private val idle = Runnable { controller?.onPlaybackIdle() ?: stop() }
    private var stopping = false
    private lateinit var session: MediaSession
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.playback_channel), NotificationManager.IMPORTANCE_LOW)
        )
        // Не даёт процессору уснуть при выключенном экране: иначе следующий кусок видео не загрузится.
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ClearTV:playback")
            .apply { setReferenceCounted(false) }
        session = MediaSession(this, "ClearTV").apply {
            // Имя класса обязательно: просто controller здесь — это MediaSession.getController()
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { PlaybackService.controller?.onPlaybackCommand(true) }
                override fun onPause() { PlaybackService.controller?.onPlaybackCommand(false) }
            })
            isActive = true
        }
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        starting = false
        // После startForegroundService система требует startForeground, даже если работа уже не нужна.
        render()
        if (!active) stopNow()
        else if (intent?.action == ACTION_TOGGLE) controller?.onPlaybackCommand(!playing)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        if (!stopping) active = false // остановила система, а не мы
        handler.removeCallbacks(idle)
        session.release()
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    private fun stopNow() {
        stopping = true
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun render() {
        handler.removeCallbacks(idle)
        if (playing) {
            wakeLock.acquire()
        } else {
            wakeLock.acquire(PAUSE_WAKE_MS) // запас на переход к следующему треку
            handler.postDelayed(idle, IDLE_MS)
        }
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).build())
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                    if (playing) 1f else 0f,
                )
                .build()
        )
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val toggle = PendingIntent.getService(
            this, 0, Intent(this, PlaybackService::class.java).setAction(ACTION_TOGGLE), PendingIntent.FLAG_IMMUTABLE,
        )
        val action = Notification.Action.Builder(
            Icon.createWithResource(this, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),
            getString(if (playing) R.string.playback_pause else R.string.playback_play),
            toggle,
        ).build()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_playback)
            .setContentTitle(title)
            .setContentText(getString(R.string.app_name))
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(playing)
            .setShowWhen(false)
            .addAction(action)
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0))
            .build()
    }

    /** Всё состояние читается и меняется только на главном потоке. */
    companion object {
        private const val TAG = "ClearTV"
        private const val CHANNEL = "playback"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_TOGGLE = "com.cleartv.browser.TOGGLE_PLAYBACK"
        private const val PAUSE_WAKE_MS = 60_000L
        private const val IDLE_MS = 10 * 60_000L

        private var instance: PlaybackService? = null
        /** Запуск запрошен, но onStartCommand ещё не было: останавливать сервис в этот момент нельзя — система уронит приложение. */
        private var starting = false
        private var playing = false
        private var title = ""

        var controller: Controller? = null

        /** Есть что продолжать: YouTube играет или недавно поставлен на паузу. */
        var active = false
            private set

        fun update(context: Context, playing: Boolean, title: String) {
            if (active && this.playing == playing && this.title == title) return
            this.playing = playing
            this.title = title
            if (active) {
                if (!starting) instance?.render() // иначе свежее состояние возьмёт onStartCommand
                return
            }
            try {
                context.startForegroundService(Intent(context, PlaybackService::class.java))
                active = true
                starting = true
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Система не разрешила фоновое воспроизведение", e)
            }
        }

        /** YouTube меняет заголовок уже после начала следующего видео. */
        fun updateTitle(title: String) {
            if (!active || this.title == title) return
            this.title = title
            if (!starting) instance?.render()
        }

        fun stop() {
            active = false
            if (!starting) instance?.stopNow() // иначе остановится сам в onStartCommand
        }
    }
}
