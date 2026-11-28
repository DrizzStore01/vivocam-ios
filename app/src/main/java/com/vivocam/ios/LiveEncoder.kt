package com.vivocam.ios

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

object LiveEncoder {
    fun encode(frames: List<Frame>, w: Int, h: Int, rotation: Int, out: File, applyTone: Boolean = true): Boolean {
        if (frames.size < 6) return false
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var started = false
        try {
            if (applyTone) {
                frames.forEach { Tone.applyYuvI420(it.data, w, h, it.luma) }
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

            val t0 = frames[0].ts
            var lastPtsUs = -1L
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
                            var ptsUs = (f.ts - t0) / 1000
                            if (ptsUs <= lastPtsUs) ptsUs = lastPtsUs + 1000L
                            lastPtsUs = ptsUs
                            codec.queueInputBuffer(i, 0, w * h * 3 / 2, ptsUs, 0)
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
            return started && outDone
        } catch (e: Exception) {
            return false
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
        if (ps == 1 && rs == pw) { buf.position(0); buf.put(d, off, pw * ph); return }
        for (r in 0 until ph) {
            if (ps == 1) { buf.position(r * rs); buf.put(d, off + r * pw, pw) }
            else for (c in 0 until pw) buf.put(r * rs + c * ps, d[off + r * pw + c])
        }
    }
}
