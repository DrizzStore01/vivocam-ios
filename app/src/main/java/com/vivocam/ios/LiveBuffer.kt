package com.vivocam.ios

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.camera.core.ImageProxy
import kotlin.math.abs

class Frame(val ts: Long, val data: ByteArray, val luma: Int)

/** Ring buffer of preview frames (I420) + full flash cycle capture + main-flash burst frame injection. */
class LiveBuffer(private val preNs: Long = 1_500_000_000L) {
    var width = 0; private set
    var height = 0; private set
    var rotation = 0; private set
    @Volatile var avgLuma = 128; private set

    private val ring = ArrayDeque<Frame>()
    private var lastTs = 0L
    private var session: Session? = null

    private class Session(
        val frames: ArrayList<Frame>,
        val startedAt: Long,
        val postNs: Long,
        val withFlash: Boolean,
        val onDone: (List<Frame>, Long) -> Unit
    ) {
        var photoTs = 0L
        var burstFrame: Frame? = null
    }

    @Synchronized fun reset() { ring.clear(); session = null; lastTs = 0 }

    @Synchronized fun onFrame(img: ImageProxy) {
        val now = System.nanoTime()
        if (now - lastTs < 26_000_000L) { checkDone(now); return }
        lastTs = now
        width = img.width; height = img.height; rotation = img.imageInfo.rotationDegrees
        val data = toI420(img)
        var sum = 0L; var n = 0; var i = 0
        val ylen = width * height
        while (i < ylen) { sum += (data[i].toInt() and 0xFF); n++; i += 43 }
        val luma = if (n > 0) (sum / n).toInt() else 128
        avgLuma = luma
        val f = Frame(now, data, luma)
        val s = session
        if (s != null) s.frames.add(f)
        else {
            ring.addLast(f)
            while (ring.isNotEmpty() && now - ring.first().ts > preNs + 200_000_000L) ring.removeFirst()
        }
        checkDone(now)
    }

    @Synchronized fun begin(postNs: Long, withFlash: Boolean, onDone: (List<Frame>, Long) -> Unit): Boolean {
        if (session != null) return false
        // Keep ~1.0s before shutter when flash is used (so 1.0s pre + ~1.2s pre-flash + burst + 1.0s post fits nicely)
        val keepPre = if (withFlash) 900_000_000L else preNs
        val now = System.nanoTime()
        val initial = ring.filter { now - it.ts <= keepPre }
        session = Session(ArrayList(initial), now, postNs, withFlash, onDone)
        ring.clear()
        return true
    }

    /**
     * Marks the exact moment the high-res JPEG was captured and optionally injects the real flash-lit JPEG
     * into the video stream so the fast main-flash pop is clearly visible in the Live Photo video.
     */
    fun markPhotoWithJpeg(ts: Long, jpegBytes: ByteArray?) {
        val w: Int; val h: Int; val withFlash: Boolean
        synchronized(this) {
            val s = session ?: return
            w = width; h = height; withFlash = s.withFlash
        }
        var injected: Frame? = null
        if (withFlash && jpegBytes != null && w > 0 && h > 0) {
            injected = decodeJpegToI420Frame(jpegBytes, w, h, ts)
        }
        synchronized(this) {
            val s = session ?: return
            s.photoTs = ts
            s.burstFrame = injected
        }
    }

    @Synchronized fun cancel() { session = null }

    private fun checkDone(now: Long) {
        val s = session ?: return
        val timeout = now - s.startedAt > 8_000_000_000L
        if (s.photoTs == 0L && !timeout) return
        val pts = if (s.photoTs != 0L) s.photoTs else now
        if (now - pts < s.postNs && !timeout) return
        session = null

        // When flash is active, keep everything from session start (includes pre-shutter + entire 1-1.5s pre-flash + main flash + post)
        val lo = if (s.withFlash) s.startedAt - 900_000_000L else pts - preNs
        val hi = pts + s.postNs
        val raw = s.frames.filter { it.ts in lo..hi }.toMutableList()

        // Inject the fast main-flash burst frames (brief dark dip before main flash + bright main flash pop)
        val burst = s.burstFrame
        if (s.withFlash && burst != null && raw.isNotEmpty()) {
            // Find where the ISP paused preview stream for the main flash capture
            var insertIdx = raw.indexOfFirst { it.ts >= pts }
            if (insertIdx < 0) insertIdx = raw.size
            val prevTs = if (insertIdx > 0) raw[insertIdx - 1].ts else pts - 90_000_000L
            val nextTs = if (insertIdx < raw.size) raw[insertIdx].ts else pts + 90_000_000L

            // 1) Brief pre-flash turn-off dip (~35ms before main flash pop, just like iPhone)
            val dipSource = if (insertIdx > 0) raw[insertIdx - 1] else burst
            val dipData = dipSource.data.clone()
            val yLen = width * height
            for (i in 0 until yLen) {
                dipData[i] = ((dipData[i].toInt() and 0xFF) * 55 / 100).toByte()
            }
            val dipTs = (prevTs + (pts - prevTs) / 3).coerceAtLeast(prevTs + 10_000_000L)
            val popTs1 = (dipTs + 30_000_000L).coerceAtMost(nextTs - 20_000_000L).coerceAtLeast(dipTs + 10_000_000L)
            val popTs2 = (popTs1 + 30_000_000L).coerceAtMost(nextTs - 5_000_000L).coerceAtLeast(popTs1 + 10_000_000L)

            // 2) Bright main-flash pop frame (slightly boosted luminance at peak flash + actual captured flash frame)
            val flashPeakData = burst.data.clone()
            for (i in 0 until yLen) {
                val yv = (flashPeakData[i].toInt() and 0xFF)
                flashPeakData[i] = (yv + (255 - yv) * 28 / 100).coerceIn(0, 255).toByte()
            }

            val toInsert = listOf(
                Frame(dipTs, dipData, (dipSource.luma * 55 / 100)),
                Frame(popTs1, flashPeakData, 220),
                Frame(popTs2, burst.data, burst.luma)
            )
            raw.addAll(insertIdx, toInsert)
            raw.sortBy { it.ts }
        }

        val offUs = if (raw.isEmpty()) 0L else ((pts - raw.first().ts) / 1000).coerceAtLeast(0)
        s.onDone(raw, offUs)
    }

    /** Converts the captured JPEG (sensor orientation) into an I420 frame matching the ImageAnalysis buffer (w x h). */
    private fun decodeJpegToI420Frame(jpeg: ByteArray, targetW: Int, targetH: Int, ts: Long): Frame? {
        var bmp: Bitmap? = null
        var scaled: Bitmap? = null
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) {
                sample *= 2
            }
            val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            bmp = decoded
            // Match sensor orientation of ImageAnalysis buffer
            val srcB = if ((decoded.width > decoded.height) != (targetW > targetH)) {
                val m = Matrix().apply { postRotate(90f) }
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true).also { if (it != decoded) decoded.recycle() }
            } else decoded
            bmp = srcB
            scaled = Bitmap.createScaledBitmap(srcB, targetW, targetH, true)
            val px = IntArray(targetW * targetH)
            scaled.getPixels(px, 0, targetW, 0, 0, targetW, targetH)
            val out = ByteArray(targetW * targetH * 3 / 2)
            val ySize = targetW * targetH
            val uvSize = (targetW / 2) * (targetH / 2)
            var uIdx = ySize
            var vIdx = ySize + uvSize
            var sumY = 0L
            for (j in 0 until targetH) {
                val row = j * targetW
                val evenRow = (j and 1) == 0
                for (i in 0 until targetW) {
                    val c = px[row + i]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                    val yClamped = y.coerceIn(0, 255)
                    out[row + i] = yClamped.toByte()
                    sumY += yClamped
                    if (evenRow && (i and 1) == 0) {
                        val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                        val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                        out[uIdx++] = u.coerceIn(0, 255).toByte()
                        out[vIdx++] = v.coerceIn(0, 255).toByte()
                    }
                }
            }
            val luma = (sumY / ySize).toInt()
            return Frame(ts, out, luma)
        } catch (_: Throwable) {
            return null
        } finally {
            try { scaled?.recycle() } catch (_: Exception) {}
            try { bmp?.recycle() } catch (_: Exception) {}
        }
    }

    private fun toI420(img: ImageProxy): ByteArray {
        val w = img.width; val h = img.height
        val out = ByteArray(w * h * 3 / 2)
        readPlane(img.planes[0], out, 0, w, h)
        readPlane(img.planes[1], out, w * h, w / 2, h / 2)
        readPlane(img.planes[2], out, w * h + (w / 2) * (h / 2), w / 2, h / 2)
        return out
    }

    private fun readPlane(p: ImageProxy.PlaneProxy, out: ByteArray, off: Int, pw: Int, ph: Int) {
        val buf = p.buffer; val rs = p.rowStride; val ps = p.pixelStride
        if (ps == 1 && rs == pw) {
            buf.position(0)
            buf.get(out, off, pw * ph)
            return
        }
        for (r in 0 until ph) {
            if (ps == 1) { buf.position(r * rs); buf.get(out, off + r * pw, pw) }
            else for (c in 0 until pw) out[off + r * pw + c] = buf.get(r * rs + c * ps)
        }
    }
}
