package com.vivocam.ios

import androidx.camera.core.ImageProxy

class Frame(val ts: Long, val data: ByteArray, val luma: Int)

/**
 * 30fps ring buffer of preview frames (I420).
 * Pure camera stream frames only (no rotated JPEG injection), preserving exact sensor orientation.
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
        val fromStartOnly: Boolean,
        val onDone: (List<Frame>, Long) -> Unit
    ) {
        var photoTs = 0L
        var strobeBoostTs = 0L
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
        } else {
            ring.addLast(f)
            while (ring.isNotEmpty() && now - ring.first().ts > preNs + 200_000_000L) ring.removeFirst()
        }
        checkDone(now)
    }

    /**
     * When fromStartOnly = true (used for flash Live Photo), the clip starts right when begin() is called
     * (which is triggered the moment pre-flash turns on) so pre-shutter dark delay is never included.
     */
    @Synchronized fun begin(postNs: Long, fromStartOnly: Boolean, onDone: (List<Frame>, Long) -> Unit): Boolean {
        if (session != null) return false
        val now = System.nanoTime()
        val initial = if (fromStartOnly) emptyList() else ring.toList()
        session = Session(ArrayList(initial), now, postNs, fromStartOnly, onDone)
        ring.clear()
        return true
    }

    @Synchronized fun markPhoto(ts: Long, strobePeakTs: Long = 0L) {
        val s = session ?: return
        s.photoTs = ts
        if (strobePeakTs != 0L) s.strobeBoostTs = strobePeakTs
    }

    @Synchronized fun cancel() { session = null }

    private fun checkDone(now: Long) {
        val s = session ?: return
        val timeout = now - s.startedAt > 11_000_000_000L
        if (s.photoTs == 0L && !timeout) return
        val pts = if (s.photoTs != 0L) s.photoTs else now
        if (now - pts < s.postNs && !timeout) return
        session = null

        val lo = if (s.fromStartOnly) s.startedAt else (pts - preNs)
        val hi = pts + s.postNs
        val clip = s.frames.filter { it.ts in lo..hi }

        // Emphasize the fast main-flash pop on the live stream frames right around `strobeBoostTs`
        if (s.strobeBoostTs != 0L && clip.isNotEmpty()) {
            val yLen = width * height
            val peakTs = s.strobeBoostTs
            for (f in clip) {
                val dtMs = (f.ts - peakTs) / 1_000_000L
                if (dtMs in -20..160) {
                    // Main flash pop boost on the actual camera frame (never rotates or freezes)
                    for (i in 0 until yLen) {
                        val yv = f.data[i].toInt() and 0xFF
                        f.data[i] = (yv + (255 - yv) * 32 / 100).coerceIn(0, 255).toByte()
                    }
                }
            }
        }

        val anchorTs = if (s.strobeBoostTs != 0L) s.strobeBoostTs else pts
        val offUs = if (clip.isEmpty()) 0L else ((anchorTs - clip.first().ts) / 1000).coerceAtLeast(0)
        s.onDone(clip, offUs)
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
