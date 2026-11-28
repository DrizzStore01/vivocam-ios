package com.vivocam.ios

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.camera.core.ImageProxy

class Frame(val ts: Long, val data: ByteArray, val luma: Int)

/**
 * Ring buffer of preview frames (I420).
 * When flash is used, anchors the video start to the exact moment the pre-flash actually turns on
 * (dropping the dead delay after pressing the shutter), injects the fast main-flash burst in the middle,
 * and records ~1.2s after the main flash finishes.
 */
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
        val baselineLuma: Int,
        val onDone: (List<Frame>, Long) -> Unit
    ) {
        var preFlashOnTs = 0L
        var photoTs = 0L
        var photoReady = false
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
        if (s != null) {
            s.frames.add(f)
            // Detect the exact moment pre-flash actually turns on after shutter press
            if (s.withFlash && s.preFlashOnTs == 0L && now >= s.startedAt) {
                val threshold = maxOf(s.baselineLuma + 14, (s.baselineLuma * 130) / 100 + 6)
                if (luma >= threshold) {
                    s.preFlashOnTs = now
                }
            }
        } else {
            ring.addLast(f)
            while (ring.isNotEmpty() && now - ring.first().ts > preNs + 200_000_000L) ring.removeFirst()
        }
        checkDone(now)
    }

    @Synchronized fun begin(postNs: Long, withFlash: Boolean, onDone: (List<Frame>, Long) -> Unit): Boolean {
        if (session != null) return false
        val now = System.nanoTime()
        val baseLuma = ring.lastOrNull()?.luma ?: avgLuma
        // For non-flash shots keep 1.5s pre-shutter; for flash shots only keep a tiny tail in case pre-flash is instant
        val keepPre = if (withFlash) 250_000_000L else preNs
        val initial = ring.filter { now - it.ts <= keepPre }
        session = Session(ArrayList(initial), now, postNs, withFlash, baseLuma, onDone)
        ring.clear()
        return true
    }

    /**
     * Called when ImageCapture finishes taking the main-flash high-res JPEG.
     * Decodes the flash-lit JPEG into an I420 burst frame before marking photoReady = true
     * so checkDone() never finishes before the main flash burst is ready.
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
            // Use current nanoTime as the end-of-main-flash anchor so postNs (1.2s) is recorded AFTER the JPEG arrives
            val doneTs = System.nanoTime()
            s.photoTs = doneTs
            s.burstFrame = injected?.let { Frame(doneTs, it.data, it.luma) }
            s.photoReady = true
        }
    }

    @Synchronized fun cancel() { session = null }

    private fun checkDone(now: Long) {
        val s = session ?: return
        // Give flash capture up to 14s total (some phones take 2-4s for pre-flash AF/AE + main flash capture)
        val timeout = now - s.startedAt > 14_000_000_000L
        if (!s.photoReady && !timeout) return
        val pts = if (s.photoTs != 0L) s.photoTs else now
        if (now - pts < s.postNs && !timeout) return
        session = null

        val hi = pts + s.postNs
        val lo = if (s.withFlash) {
            // Start the video right when the pre-flash actually turns on (minus ~120ms lead-in).
            // If pre-flash onset wasn't detected by luma jump, fall back to ~1.35s before main flash.
            val pfStart = if (s.preFlashOnTs != 0L) {
                s.preFlashOnTs - 120_000_000L
            } else {
                maxOf(s.startedAt, pts - 1_350_000_000L)
            }
            // Cap pre-flash duration to at most 1.55s before main flash so clip stays tight (~3s total)
            maxOf(pfStart, pts - 1_550_000_000L)
        } else {
            pts - preNs
        }

        val raw = s.frames.filter { it.ts in lo..hi }.toMutableList()

        // Inject the iPhone-style fast main-flash pop right at `pts` (end of pre-flash -> brief dip -> bright main flash -> post-flash)
        val burst = s.burstFrame
        if (s.withFlash && burst != null && raw.isNotEmpty()) {
            // Remove any frozen/duplicate preview frames right inside the main-flash burst window [pts - 90ms .. pts + 90ms]
            raw.removeAll { it.ts in (pts - 90_000_000L)..(pts + 90_000_000L) }
            var insertIdx = raw.indexOfFirst { it.ts > pts }
            if (insertIdx < 0) insertIdx = raw.size

            val dipSource = if (insertIdx > 0) raw[insertIdx - 1] else burst
            val yLen = width * height

            // 1) Brief pre-flash turn-off dip (~50ms before main flash pop, just like iPhone turns off pre-flash before main strobe)
            val dipData = dipSource.data.clone()
            for (i in 0 until yLen) {
                dipData[i] = ((dipData[i].toInt() and 0xFF) * 42 / 100).toByte()
            }

            // 2) Peak main-flash strobe frame (brightest flash pop)
            val flashPeakData = burst.data.clone()
            for (i in 0 until yLen) {
                val yv = (flashPeakData[i].toInt() and 0xFF)
                flashPeakData[i] = (yv + (255 - yv) * 38 / 100).coerceIn(0, 255).toByte()
            }

            // 3) Second main-flash frame (actual flash-lit capture)
            val flashHoldData = burst.data.clone()
            for (i in 0 until yLen) {
                val yv = (flashHoldData[i].toInt() and 0xFF)
                flashHoldData[i] = (yv + (255 - yv) * 18 / 100).coerceIn(0, 255).toByte()
            }

            val toInsert = listOf(
                Frame(pts - 75_000_000L, dipData, (dipSource.luma * 42 / 100)),
                Frame(pts - 42_000_000L, dipData.clone(), (dipSource.luma * 42 / 100)),
                Frame(pts - 10_000_000L, flashPeakData, 235),
                Frame(pts + 22_000_000L, flashPeakData.clone(), 235),
                Frame(pts + 54_000_000L, flashHoldData, 205),
                Frame(pts + 85_000_000L, burst.data, burst.luma)
            )
            raw.addAll(insertIdx, toInsert)
            raw.sortBy { it.ts }
        }

        val offUs = if (raw.isEmpty()) 0L else ((pts - raw.first().ts) / 1000).coerceAtLeast(0)
        s.onDone(raw, offUs)
    }

    /** Converts the captured JPEG into an I420 frame matching the ImageAnalysis buffer (w x h). */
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
