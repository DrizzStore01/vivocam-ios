package com.vivocam.ios

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

object LiveEncoder {
    fun encode(frames: List<Frame>, w: Int, h: Int, rotation: Int, out: File, applyTone: Boolean = true, rawPresentationUs: Long = 0L): Long {
        if (frames.size < 6) return -1L
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var started = false
        try {
            if (applyTone) {
                // Use a single consistent average luma across the whole clip so brightness never flickers frame-to-frame
                val clipLuma = frames.sumOf { it.luma } / frames.size
                Tone.applyYuvI420Clip(frames, w, h, clipLuma)
            }
            val fmt = MediaFormat.createVideoFormat("video/avc", w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 10_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            codec = MediaCodec.createEncoderByType("video/avc")
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer.setOrientationHint(rotation)

            // Build smooth monotonic timestamps (clamping any ISP stall gap > 75ms during high-res JPEG capture
            // so No-Flash Live Photo plays back completely smooth without a freeze in the middle).
            val rawBaseTs = frames[0].ts
            val targetPhotoRawUs = rawPresentationUs
            val ptsListUs = LongArray(frames.size)
            var accUs = 0L
            var mappedPresentationUs = 0L
            var bestDiff = Long.MAX_VALUE
            for (i in frames.indices) {
                if (i > 0) {
                    val rawDtUs = (frames[i].ts - frames[i - 1].ts) / 1000L
                    // Clamp any camera HAL pause (e.g. 400ms stall while taking JPEG) to a smooth ~42ms step
                    val stepUs = rawDtUs.coerceIn(24_000L, 48_000L)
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
            while (!outDone && guard++ < 25000) {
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
