package com.foodcam.app.preview

import android.graphics.Bitmap
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import kotlinx.coroutines.channels.Channel
import java.io.File

/** Encodes the actual camera bitmaps. The conflated queue bounds memory when encoding falls behind. */
internal class VideoRecording {
    private val frames = Channel<Bitmap>(Channel.CONFLATED)
    fun offer(frame: Bitmap) { frames.trySend(frame) }
    fun stop() { frames.close() }

    suspend fun write(file: File): File {
        val first = frames.receiveCatching().getOrNull() ?: error("没有收到可录制的画面")
        val width = first.width and -2
        val height = first.height and -2
        require(width > 0 && height > 0)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 15)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            try {
                codec.start()
                val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    val info = MediaCodec.BufferInfo()
                    var track = -1
                    var samples = 0
                    var originUs = 0L
                    fun drain(wait: Boolean): Boolean {
                        while (true) {
                            when (val index = codec.dequeueOutputBuffer(info, if (wait) 10_000 else 0)) {
                                MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                    track = muxer.addTrack(codec.outputFormat)
                                    muxer.start()
                                }
                                else -> if (index >= 0) {
                                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                                    try {
                                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                            val buffer = checkNotNull(codec.getOutputBuffer(index))
                                            buffer.position(info.offset)
                                            buffer.limit(info.offset + info.size)
                                            if (samples == 0) originUs = info.presentationTimeUs
                                            info.presentationTimeUs -= originUs
                                            muxer.writeSampleData(track, buffer, info)
                                            samples++
                                        }
                                    } finally { codec.releaseOutputBuffer(index, false) }
                                    if (eos) return true
                                }
                            }
                        }
                    }
                    var last = Long.MIN_VALUE / 2
                    val target = Rect(0, 0, width, height)
                    fun encode(frame: Bitmap) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - last < 66) return
                        drain(false)
                        val canvas = surface.lockHardwareCanvas()
                        try { canvas.drawBitmap(frame, null, target, null) }
                        finally { surface.unlockCanvasAndPost(canvas) }
                        last = now
                        drain(false)
                    }
                    encode(first)
                    for (frame in frames) encode(frame)
                    codec.signalEndOfInputStream()
                    val deadline = SystemClock.elapsedRealtime() + 5000
                    while (!drain(true)) check(SystemClock.elapsedRealtime() < deadline) { "视频编码收尾超时" }
                    check(samples > 0) { "录像为空" }
                    muxer.stop()
                } finally { muxer.release() }
            } finally { surface.release() }
        } finally { codec.release() }
        return file
    }
}
