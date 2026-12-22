package com.cleartv.browser.download

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Перекладывает видео и звук в обычный .mp4 без перекодирования (как `ffmpeg -c copy`):
 * качество не меняется, а файл открывается в любой галерее и плеере.
 */
object Mp4Remuxer {
    private class Track(val extractor: MediaExtractor, val muxerIndex: Int, var baseUs: Long)

    /**
     * [audio] — отдельный файл со звуком, если сайт отдаёт его отдельно.
     * Бросает исключение, если формат не подходит или результат заметно короче [expectedSec].
     */
    fun remux(video: File, audio: File?, out: FileDescriptor, expectedSec: Double, cancelled: () -> Boolean) {
        val inputs = mutableListOf<MediaExtractor>()
        val muxer = MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            // На каждую дорожку — свой extractor, тогда их легко читать вперемешку по времени
            fun open(file: File, prefix: String): Pair<MediaExtractor, MediaFormat>? {
                val ex = MediaExtractor().also { inputs += it }
                ex.setDataSource(file.path)
                val index = (0 until ex.trackCount).firstOrNull {
                    ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith(prefix)
                } ?: return null
                ex.selectTrack(index)
                return ex to ex.getTrackFormat(index)
            }
            val v = open(video, "video/") ?: error("Нет видеодорожки")
            val a = open(audio ?: video, "audio/")
            if (audio != null) checkNotNull(a) { "Нет звуковой дорожки" }
            check(v.second.getString(MediaFormat.KEY_MIME) in VIDEO_OK) { "Видеокодек не для mp4" }
            if (a != null) check(a.second.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC) { "Аудиокодек не для mp4" }

            val tracks = listOfNotNull(v, a).map { (ex, format) -> Track(ex, muxer.addTrack(format), ex.sampleTime) }
            // Начало отсчёта общее, чтобы звук не разошёлся с картинкой
            if (tracks.size == 2 && abs(tracks[0].baseUs - tracks[1].baseUs) < 10_000_000) {
                val base = minOf(tracks[0].baseUs, tracks[1].baseUs)
                tracks.forEach { it.baseUs = base }
            }
            muxer.start()

            var buffer = ByteBuffer.allocateDirect(1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var lastUs = 0L
            while (true) {
                if (cancelled()) throw java.util.concurrent.CancellationException()
                val t = tracks.filter { it.extractor.sampleTime >= 0 }.minByOrNull { it.extractor.sampleTime - it.baseUs } ?: break
                val ex = t.extractor
                if (ex.sampleSize > buffer.capacity()) buffer = ByteBuffer.allocateDirect((ex.sampleSize * 2).toInt())
                val size = ex.readSampleData(buffer, 0)
                val time = ex.sampleTime - t.baseUs
                if (size > 0 && time >= 0) {
                    val key = ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                    info.set(0, size, time, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(t.muxerIndex, buffer, info)
                    if (t === tracks[0]) lastUs = maxOf(lastUs, time)
                }
                ex.advance()
            }
            muxer.stop()
            check(lastUs / 1e6 >= expectedSec * 0.95 - 2) { "Видео получилось короче, чем должно быть" }
        } finally {
            inputs.forEach { it.release() }
            runCatching { muxer.release() }
        }
    }

    private val VIDEO_OK = setOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC)
}
