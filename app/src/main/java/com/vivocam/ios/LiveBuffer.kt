package com.vivocam.ios

import androidx.camera.core.ImageProxy

class Frame(val ts: Long, val data: ByteArray)

/** Ring buffer of the last ~1.5s of preview frames (I420) + collects ~1.5s after the shot. */
class LiveBuffer(private val preNs: Long = 1_500_000_000L, private val postNs: Long = 1_500_000_000L) {
    var width = 0; private set
    var height = 0; private set
    var rotation = 0; private set

    private val ring = ArrayDeque<Frame>()
    private var lastTs = 0L
    private var session: Session? = null

    private class Session(val frames: ArrayList<Frame>, val startedAt: Long, val onDone: (List<Frame>, Long) -> Unit) {
        var photoTs = 0L
    }

    @Synchronized fun reset() { ring.clear(); session = null; lastTs = 0 }

    @Synchronized fun onFrame(img: ImageProxy) {
        val now = System.nanoTime()
        if (now - lastTs < 60_000_000L) { checkDone(now); return }
        lastTs = now
        width = img.width; height = img.height; rotation = img.imageInfo.rotationDegrees
        val f = Frame(now, toI420(img))
        val s = session
        if (s != null) s.frames.add(f)
        else {
            ring.addLast(f)
            while (ring.isNotEmpty() && now - ring.first().ts > preNs + 200_000_000L) ring.removeFirst()
        }
        checkDone(now)
    }

    /** Call when shutter pressed. onDone gets trimmed frames and photo offset (us) inside the clip. */
    @Synchronized fun begin(onDone: (List<Frame>, Long) -> Unit): Boolean {
        if (session != null) return false
        session = Session(ArrayList(ring), System.nanoTime(), onDone)
        ring.clear()
        return true
    }

    /** Mark the real moment the photo was captured. */
    @Synchronized fun markPhoto(ts: Long) { session?.photoTs = ts }

    @Synchronized fun cancel() { session = null }

    private fun checkDone(now: Long) {
        val s = session ?: return
        val timeout = now - s.startedAt > 6_000_000_000L
        if (s.photoTs == 0L && !timeout) return
        val pts = if (s.photoTs != 0L) s.photoTs else s.startedAt
        if (now - pts < postNs && !timeout) return
        session = null
        val clip = s.frames.filter { it.ts >= pts - preNs && it.ts <= pts + postNs }
        val offUs = if (clip.isEmpty()) 0L else ((pts - clip.first().ts) / 1000).coerceAtLeast(0)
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
        for (r in 0 until ph) {
            if (ps == 1) { buf.position(r * rs); buf.get(out, off + r * pw, pw) }
            else for (c in 0 until pw) out[off + r * pw + c] = buf.get(r * rs + c * ps)
        }
    }
}
