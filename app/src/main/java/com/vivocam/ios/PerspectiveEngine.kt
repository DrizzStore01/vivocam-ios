package com.vivocam.ios

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Real-Time iPhone 0.5x Ultra-Wide & 2D Keystone Perspective Warp Engine.
 *
 * Supports 3 simultaneous controls (matching iOS Photos Perspective + iPhone 0.5x 14mm Ultra-Wide lens feel):
 *  - `wide05` (0f..1f): 0.5x Ultra-Wide Anamorphic/Rectilinear Edge Stretch (compresses center so subjects look
 *    further away and stretches outer edges/corners like a 14mm 0.5x ultra-wide lens).
 *  - `vert` (-1f..+1f): Vertical Keystone Perspective (lengthens/stretches top or bottom like iPhone vertical perspective).
 *  - `horiz` (-1f..+1f): Horizontal Keystone Perspective (tilts left/right perspective).
 *
 * Works identically across:
 *  1) Live Camera Viewfinder (`TextureView.setTransform(Matrix)` + `LivePreviewFilter`)
 *  2) 60 FPS Stabilized Live Photo Video (`LiveStabilizer` I420 warp)
 *  3) Full-Resolution 13MP JPEG Photo (`Tone` / `applyToBitmap`)
 */
data class PerspectiveConfig(
    val wide05: Float = 0f,   // 0f .. 1f  (default 0.5x preset uses 0.65f)
    val vert: Float = 0f,     // -1f .. +1f (default 0.5x preset uses +0.26f for tall/long iPhone 0.5x look)
    val horiz: Float = 0f     // -1f .. +1f
) {
    val isActive: Boolean
        get() = wide05 > 0.01f || abs(vert) > 0.01f || abs(horiz) > 0.01f

    companion object {
        val NONE = PerspectiveConfig(0f, 0f, 0f)
        val PRESET_05X = PerspectiveConfig(wide05 = 0.65f, vert = 0.25f, horiz = 0f)
    }
}

object PerspectiveEngine {

    /**
     * Maps normalized output portrait coordinates (nx, ny in -1..+1) to normalized source coordinates (sx, sy in -1..+1).
     *
     * Because we want the output image to show:
     *  - Center slightly compressed/receded and edges stretched outward (`wide05` > 0):
     *    Inside (-1..+1), sampling radius `r_src` is larger than `r_dst` near the center (zoomed out feel)
     *    and smoothly curves to `1.0` at the border so 100% of the sensor FOV is preserved with zero black borders!
     *  - Vertical perspective stretch (`vert` != 0):
     *    Keystone projective division + longitudinal stretch so one end (bottom or top) elongates cleanly.
     */
    @JvmStatic
    fun mapPortraitNormalized(nx: Float, ny: Float, cfg: PerspectiveConfig): Pair<Float, Float> {
        var x = nx
        var y = ny

        // 1) Vertical & Horizontal Keystone Perspective (homography-like foreshortening with zero black borders)
        val kv = cfg.vert * 0.34f
        val kh = cfg.horiz * 0.34f
        if (abs(kv) > 1e-4f || abs(kh) > 1e-4f) {
            // Projective scale factor across the opposite axis + longitudinal stretch along the tilted axis
            // When kv > 0: bottom (y > 0) is stretched/elongated and widened (0.5x tall-body / low-angle perspective),
            // top (y < 0) is slightly compressed inward.
            val xScale = (1f - kv * y * 0.55f).coerceIn(0.55f, 1.45f)
            val yScale = (1f - kh * x * 0.55f).coerceIn(0.55f, 1.45f)
            x = (x * xScale).coerceIn(-1f, 1f)
            y = (y * yScale).coerceIn(-1f, 1f)

            // Longitudinal quadratic warp along Y (for vertical perspective) and X (for horizontal perspective)
            // Maps [-1..1] -> [-1..1] monotonically while stretching one half and compressing the other
            y = (y - kv * 0.52f * (1f - y * y)).coerceIn(-1f, 1f)
            x = (x - kh * 0.52f * (1f - x * x)).coerceIn(-1f, 1f)
        }

        // 2) 0.5x Ultra-Wide Anamorphic / Rectilinear Edge Stretch
        val w05 = cfg.wide05
        if (w05 > 1e-4f) {
            // For radial distance r in 0..1, pushing source coordinate outward in the center (r_src > r_dst)
            // makes the center appear smaller/further away (zoomed-out 0.5x depth) while the outer ring
            // stretches smoothly toward the corners (r=1 -> r_src=1, so zero black borders).
            val r2 = (x * x + y * y).coerceAtMost(2f)
            val k = w05 * 0.44f
            // At center (r2=0): gain = 1 + k (center recedes like 0.5x lens).
            // At edges (r2>=1): gain smoothly approaches 1.0 so corners remain pinned to sensor edges.
            val edgeTaper = (1f - (r2 * 0.68f).coerceAtMost(1f))
            val gain = 1f + k * edgeTaper
            // Slight vertical elongation factor in 0.5x mode (iPhone 14mm portrait lengthening)
            val vertBoost = 1f + w05 * 0.07f * (1f - y * y)
            x = (x * gain).coerceIn(-1f, 1f)
            y = ((y * gain) / vertBoost).coerceIn(-1f, 1f)
        }

        return Pair(x, y)
    }

    /**
     * Maps normalized sensor coordinates (unx, uny in -1..+1) taking into account sensor `rotation` (0, 90, 180, 270)
     * and front-camera mirroring so I420 video frames (which are in sensor orientation) get the exact same
     * portrait perspective warp as the viewfinder and JPEG!
     */
    @JvmStatic
    fun mapSensorNormalized(
        unx: Float,
        uny: Float,
        rotation: Int,
        isFrontCamera: Boolean,
        cfg: PerspectiveConfig
    ): Pair<Float, Float> {
        // Convert sensor normalized (unx, uny) -> portrait normalized (px, py)
        var px: Float
        var py: Float
        when ((rotation % 360 + 360) % 360) {
            90 -> { px = -uny; py = unx }
            270 -> { px = uny; py = -unx }
            180 -> { px = -unx; py = -uny }
            else -> { px = unx; py = uny }
        }
        if (isFrontCamera) px = -px

        val (mpx, mpy) = mapPortraitNormalized(px, py, cfg)
        val fx = if (isFrontCamera) -mpx else mpx

        // Convert back from portrait normalized (fx, mpy) -> sensor normalized (sx, sy)
        return when ((rotation % 360 + 360) % 360) {
            90 -> Pair(mpy, -fx)
            270 -> Pair(-mpy, fx)
            180 -> Pair(-fx, -mpy)
            else -> Pair(fx, mpy)
        }
    }

    /**
     * Warps a portrait-oriented Bitmap using a high-density 28x28 GPU-accelerated triangle mesh
     * (`Canvas.drawBitmapMesh`). Used for both full-res 13MP JPEG photos and real-time preview bitmaps.
     */
    @JvmStatic
    fun warpPortraitBitmap(src: Bitmap, cfg: PerspectiveConfig): Bitmap {
        if (!cfg.isActive) return src
        val w = src.width
        val h = src.height
        if (w <= 4 || h <= 4) return src

        // Forward mesh: for each grid vertex (gx, gy) in source [0..w, 0..h], we need its destination position,
        // OR even cleaner: use inverse mesh via dense grid sampling or invert the mapping numerically (2-step Newton/fixed-point)
        // so `drawBitmapMesh` places every source vertex at its exact warped destination `(dx, dy)`!
        val meshW = 28
        val meshH = 28
        val verts = FloatArray((meshW + 1) * (meshH + 1) * 2)
        val wf = w.toFloat()
        val hf = h.toFloat()
        var idx = 0

        for (iy in 0..meshH) {
            val ny = (iy.toFloat() / meshH) * 2f - 1f // -1..+1 in source
            for (ix in 0..meshW) {
                val nx = (ix.toFloat() / meshW) * 2f - 1f // -1..+1 in source
                // Invert `mapPortraitNormalized(dx, dy) == (nx, ny)` via 3-step fixed-point iteration
                var dx = nx
                var dy = ny
                for (iter in 0 until 3) {
                    val (estX, estY) = mapPortraitNormalized(dx, dy, cfg)
                    dx = (dx + (nx - estX) * 0.85f).coerceIn(-1.08f, 1.08f)
                    dy = (dy + (ny - estY) * 0.85f).coerceIn(-1.08f, 1.08f)
                }
                verts[idx++] = (dx + 1f) * 0.5f * wf
                verts[idx++] = (dy + 1f) * 0.5f * hf
            }
        }

        val dst = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(dst)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmapMesh(src, meshW, meshH, verts, 0, null, 0, paint)
        return dst
    }
}
