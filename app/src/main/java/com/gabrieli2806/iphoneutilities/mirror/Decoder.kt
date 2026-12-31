package com.gabrieli2806.iphoneutilities.mirror

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Decodes the iPhone's HEVC straight onto a surface. Frames may come on any thread: a full queue waits for a key frame. */
class Decoder(private val surface: Surface, private val onSize: (Int, Int) -> Unit, private val onFirst: () -> Unit, private val onFailed: (Exception) -> Unit) {
    private class Frame(val data: ByteArray, val key: Boolean, val micros: Long)

    private val queue = ArrayBlockingQueue<Frame>(90)
    @Volatile private var on = true
    private var waiting = true
    private val input = thread(name = "hevc-input") { feed() }

    fun push(data: ByteArray, key: Boolean, micros: Long) {
        if (waiting && !key) return
        waiting = !queue.offer(Frame(data, key, micros))
    }

    fun release() {
        on = false
        input.join(1_500)
    }

    private fun feed() {
        var codec: MediaCodec? = null
        try {
            // The key frame carries the parameters, so nothing is configured apart. The real size comes with the first picture.
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, 1184, 2576).apply {
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4 shl 20)
            }
            val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC).also { codec = it }
            if (Build.VERSION.SDK_INT >= 30 && c.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC)
                    .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)) format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            c.configure(format, surface, null, 0)
            c.start()
            val output = thread(name = "hevc-output") { show(c) }
            while (on) {
                val f = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                var i = -1
                while (on && i < 0) i = c.dequeueInputBuffer(20_000)
                if (i < 0) break
                c.getInputBuffer(i)!!.run { clear(); put(f.data) }
                c.queueInputBuffer(i, 0, f.data.size, f.micros, if (f.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            }
            output.join(500)
        } catch (e: Exception) {
            if (on) { Log.w("Decoder", "Stopped", e); onFailed(e) }
        } finally {
            on = false
            runCatching { codec?.stop() }
            codec?.release()
        }
    }

    private fun show(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var first = true
        try {
            while (on) {
                val i = codec.dequeueOutputBuffer(info, 20_000)
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    fun of(name: String, other: Int) = if (f.containsKey(name)) f.getInteger(name) else other
                    onSize(of("crop-right", f.getInteger(MediaFormat.KEY_WIDTH) - 1) - of("crop-left", 0) + 1, of("crop-bottom", f.getInteger(MediaFormat.KEY_HEIGHT) - 1) - of("crop-top", 0) + 1)
                } else if (i >= 0) {
                    codec.releaseOutputBuffer(i, true)
                    if (first) { first = false; onFirst() }
                }
            }
        } catch (e: IllegalStateException) {
            if (on) Log.w("Decoder", "Output stopped", e)
        }
    }
}
