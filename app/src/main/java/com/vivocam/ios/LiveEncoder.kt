package com.vivocam.ios

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

object LiveEncoder {
    fun encode(rawFrames: List<Frame>, w: Int, h: Int, rotation: Int, out: File, applyTone: Boolean = true, rawPresentationUs: Long = 0L): Long {
        if (rawFrames.size < 6) return -1L
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var started = false
        try {
            // 1) Apply iPhone tone on the raw 30fps frames first (2x faster than grading after 60fps doubling)
            if (applyTone) {
                val clipLuma = rawFrames.sumOf { it.luma } / rawFrames.size
                Tone.applyYuvI420Clip(rawFrames, w, h, clipLuma)
            }
            // 2) Run In-App EIS Video Stabilizer + 60 FPS Motion Interpolation Engine
            val frames = LiveStabilizer.stabilizeAndInterpolate60Fps(rawFrames, w, h)

            val fmt = MediaFormat.createVideoFormat("video/avc", w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 14_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 60)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            codec = MediaCodec.createEncoderByType("video/avc")
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer.setOrientationHint(rotation)

            // Build smooth 60fps monotonic timestamps (~16,667 us per frame)
            val rawBaseTs = frames[0].ts
            val targetPhotoRawUs = rawPresentationUs
            val ptsListUs = LongArray(frames.size)
            var accUs = 0L
            var mappedPresentationUs = 0L
            var bestDiff = Long.MAX_VALUE
            for (i in frames.indices) {
                if (i > 0) {
                    val rawDtUs = (frames[i].ts - frames[i - 1].ts) / 1000L
                    // At 60fps, nominal step is ~16,667us; clamp any ISP pause so playback is locked at silky 60fps
                    val stepUs = rawDtUs.coerceIn(13_000L, 22_000L)
                    accUs += stepUs
                }
                ptsListUs[i] = accUs
                val rawUsFromStart = (frames[i].ts - rawBaseTs) / 1000L
                val diff = kotlin.math.abs(rawUsFromStart - targetPhotoRawUs)
                if (diff < bestDiff) {
                    bestDiff = diff
                    mappedPresentationUs = accUs
                }
            }

            val info = MediaCodec.BufferInfo()
            var idx = 0; var inDone = false; var outDone = false; var track = -1
            var guard = 0
            while (!outDone && guard++ < 40000) {
                if (!inDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        if (idx < frames.size) {
                            val f = frames[idx]
                            fill(codec.getInputImage(i)!!, f.data, w, h)
                            codec.queueInputBuffer(i, 0, w * h * 3 / 2, ptsListUs[idx], 0)
                            idx++
                        } else {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat); muxer.start(); started = true
                    }
                    o >= 0 -> {
                        val buf = codec.getOutputBuffer(o)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && started) {
                            buf.position(info.offset); buf.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buf, info)
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                    }
                }
            }
            return if (started && outDone) mappedPresentationUs else -1L
        } catch (e: Exception) {
            return -1L
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { if (started) muxer?.stop() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
        }
    }

    private fun fill(img: Image, d: ByteArray, w: Int, h: Int) {
        val p = img.planes
        copy(p[0], d, 0, w, h)
        copy(p[1], d, w * h, w / 2, h / 2)
        copy(p[2], d, w * h + (w / 2) * (h / 2), w / 2, h / 2)
    }

    private fun copy(p: Image.Plane, d: ByteArray, off: Int, pw: Int, ph: Int) {
        val buf = p.buffer; val rs = p.rowStride; val ps = p.pixelStride
        for (r in 0 until ph) {
            val rowStart = r * rs
            if (ps == 1) {
                buf.position(rowStart)
                buf.put(d, off + r * pw, pw)
            } else {
                for (c in 0 until pw) {
                    buf.put(rowStart + c * ps, d[off + r * pw + c])
                }
            }
        }
    }
}
