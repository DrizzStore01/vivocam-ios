package com.vivocam.ios

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {
    private lateinit var preview: PreviewView
    private lateinit var shutter: ImageView
    private lateinit var thumb: ImageView
    private lateinit var focusRing: ImageView
    private lateinit var btnFlash: TextView
    private lateinit var btnLive: TextView
    private lateinit var btnTone: TextView
    private val zooms by lazy { listOf(findViewById<TextView>(R.id.z1), findViewById<TextView>(R.id.z2), findViewById<TextView>(R.id.z3)) }

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var liveOn = true
    private var toneOn = true

    private val live = LiveBuffer()
    private val analysisExec = Executors.newSingleThreadExecutor()
    private val procExec = Executors.newSingleThreadExecutor()
    @Volatile private var busy = false

    private val perms = arrayOf(Manifest.permission.CAMERA)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        preview = findViewById(R.id.preview)
        preview.scaleType = PreviewView.ScaleType.FIT_CENTER
        shutter = findViewById(R.id.shutter)
        thumb = findViewById(R.id.thumb)
        focusRing = findViewById(R.id.focusRing)
        btnFlash = findViewById(R.id.btnFlash)
        btnLive = findViewById(R.id.btnLive)
        btnTone = findViewById(R.id.btnTone)

        shutter.setOnClickListener { takePhoto() }
        findViewById<View>(R.id.btnFlip).setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            bind()
        }
        btnFlash.setOnClickListener { cycleFlash() }
        btnLive.setOnClickListener {
            liveOn = !liveOn; updateToggles(); toast(if (liveOn) "Live Photo aktif" else "Live Photo mati"); bind()
        }
        btnTone.setOnClickListener {
            toneOn = !toneOn; updateToggles(); toast(if (toneOn) "Tone iPhone aktif" else "Tone asli kamera")
        }
        zooms.forEachIndexed { i, v -> v.setOnClickListener { setZoom(listOf(1f, 2f, 4f)[i]) } }
        updateToggles()

        val sg = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val z = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
                setZoom(z * d.scaleFactor)
                return true
            }
        })
        preview.setOnTouchListener { v, e ->
            sg.onTouchEvent(e)
            if (e.action == MotionEvent.ACTION_UP && e.pointerCount == 1 && !sg.isInProgress) { focusAt(e.x, e.y); v.performClick() }
            true
        }

        if (perms.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) start()
        else requestPermissions(perms, 1)
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(rc, p, r)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) start()
        else { toast("Izin kamera diperlukan"); finish() }
    }

    private fun updateToggles() {
        btnLive.setTextColor(if (liveOn) 0xFFFFD60A.toInt() else 0xFFFFFFFF.toInt())
        btnTone.setTextColor(if (toneOn) 0xFFFFD60A.toInt() else 0xFFFFFFFF.toInt())
    }

    private fun start() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({ provider = f.get(); bind() }, ContextCompat.getMainExecutor(this))
    }

    private fun bind() {
        val p = provider ?: return
        p.unbindAll()
        live.reset()
        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        val ratio = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        val pv = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
            .build().also { it.setSurfaceProvider(preview.surfaceProvider) }
        val ic = ImageCapture.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY).build())
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setJpegQuality(98)
            .setFlashMode(flashMode)
            .build()
        imageCapture = ic
        try {
            if (liveOn) {
                val an = ImageAnalysis.Builder()
                    .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                        .setResolutionStrategy(ResolutionStrategy(Size(960, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()
                an.setAnalyzer(analysisExec) { img -> try { live.onFrame(img) } finally { img.close() } }
                try {
                    camera = p.bindToLifecycle(this, selector, pv, ic, an)
                } catch (e: Exception) {
                    p.unbindAll()
                    liveOn = false; updateToggles(); toast("HP tidak support Live Photo")
                    camera = p.bindToLifecycle(this, selector, pv, ic)
                }
            } else camera = p.bindToLifecycle(this, selector, pv, ic)
            updateZoomUi(1f)
        } catch (e: Exception) { toast("Gagal buka kamera: ${e.message}") }
    }

    private fun cycleFlash() {
        flashMode = when (flashMode) {
            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
            else -> ImageCapture.FLASH_MODE_OFF
        }
        imageCapture?.flashMode = flashMode
        btnFlash.text = when (flashMode) { ImageCapture.FLASH_MODE_AUTO -> "⚡A"; ImageCapture.FLASH_MODE_ON -> "⚡"; else -> "⚡̸" }
        btnFlash.setTextColor(if (flashMode == ImageCapture.FLASH_MODE_OFF) 0xFFFFFFFF.toInt() else 0xFFFFD60A.toInt())
    }

    private fun setZoom(ratio: Float) {
        val c = camera ?: return
        val st = c.cameraInfo.zoomState.value ?: return
        val r = ratio.coerceIn(st.minZoomRatio, st.maxZoomRatio)
        c.cameraControl.setZoomRatio(r)
        updateZoomUi(r)
    }

    private fun updateZoomUi(r: Float) {
        val labels = listOf(1f, 2f, 4f)
        val active = labels.indices.minByOrNull { Math.abs(labels[it] - r) } ?: 0
        zooms.forEachIndexed { i, v ->
            val on = i == active
            v.text = if (on) String.format(Locale.US, "%.1fx", r).replace(".0x", "x") else labels[i].toInt().toString()
            v.setTextColor(if (on) 0xFFFFD60A.toInt() else 0xFFFFFFFF.toInt())
        }
    }

    private fun focusAt(x: Float, y: Float) {
        val c = camera ?: return
        val pt = preview.meteringPointFactory.createPoint(x, y)
        c.cameraControl.startFocusAndMetering(
            FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB)
                .setAutoCancelDuration(4, TimeUnit.SECONDS).build())
        focusRing.x = preview.x + x - focusRing.width / 2
        focusRing.y = preview.y + y - focusRing.height / 2
        focusRing.visibility = View.VISIBLE
        focusRing.alpha = 1f; focusRing.scaleX = 1.4f; focusRing.scaleY = 1.4f
        focusRing.animate().scaleX(1f).scaleY(1f).setDuration(200).withEndAction {
            focusRing.animate().alpha(0f).setStartDelay(800).setDuration(300).start()
        }.start()
    }

    // ---------- capture pipeline ----------
    private class Shot(val withLive: Boolean) {
        var photo: File? = null
        var frames: List<Frame>? = null
        var offUs = 0L
        var w = 0; var h = 0; var rot = 0
        var failed = false
        val ready get() = (photo != null || failed) && (!withLive || frames != null)
    }

    private fun takePhoto() {
        val ic = imageCapture ?: return
        if (busy) return
        val shot = Shot(liveOn)
        shutter.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (shot.withLive) {
            busy = true; shutter.alpha = 0.5f
            val ok = live.begin { frames, off ->
                synchronized(shot) { shot.frames = frames; shot.offUs = off; shot.w = live.width; shot.h = live.height; shot.rot = live.rotation }
                runOnUiThread { busy = false; shutter.alpha = 1f }
                finishShot(shot)
            }
            if (!ok) { busy = false; shutter.alpha = 1f; return }
        }
        ic.takePicture(procExec, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val moment = System.nanoTime() - 150_000_000L
                if (shot.withLive) live.markPhoto(moment)
                runOnUiThread { preview.animate().alpha(0.3f).setDuration(50).withEndAction { preview.animate().alpha(1f).setDuration(120).start() }.start() }
                try {
                    val buf = image.planes[0].buffer
                    val bytes = ByteArray(buf.remaining()); buf.get(bytes)
                    val rot = image.imageInfo.rotationDegrees
                    val f = File(cacheDir, "cap_${System.nanoTime()}.jpg")
                    f.writeBytes(bytes)
                    try {
                        val ex = ExifInterface(f.path)
                        if (ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) <= 1 && rot != 0) {
                            ex.setAttribute(ExifInterface.TAG_ORIENTATION, when (rot) { 90 -> "6"; 180 -> "3"; 270 -> "8"; else -> "1" })
                            ex.saveAttributes()
                        }
                    } catch (_: Exception) {}
                    synchronized(shot) { shot.photo = f }
                } catch (e: Exception) {
                    synchronized(shot) { shot.failed = true }
                    if (shot.withLive) live.cancel()
                    runOnUiThread { toast("Gagal: ${e.message}"); busy = false; shutter.alpha = 1f }
                } finally { image.close() }
                finishShot(shot)
            }
            override fun onError(e: ImageCaptureException) {
                if (shot.withLive) live.cancel()
                runOnUiThread { toast("Gagal: ${e.message}"); busy = false; shutter.alpha = 1f }
            }
        })
    }

    private fun finishShot(shot: Shot) {
        synchronized(shot) { if (!shot.ready) return }
        val photo = shot.photo ?: return
        procExec.execute {
            val temps = ArrayList<File>()
            try {
                temps.add(photo)
                var jpegFile = photo
                if (toneOn) {
                    val toned = File(cacheDir, "tone_${System.nanoTime()}.jpg"); temps.add(toned)
                    if (Tone.apply(photo, toned)) jpegFile = toned
                }
                var jpeg = jpegFile.readBytes()
                var isLive = false
                val frames = shot.frames
                if (shot.withLive && frames != null && frames.size >= 6) {
                    val mp4 = File(cacheDir, "live_${System.nanoTime()}.mp4"); temps.add(mp4)
                    if (LiveEncoder.encode(frames, shot.w, shot.h, shot.rot, mp4)) {
                        jpeg = MotionPhoto.build(jpeg, mp4.readBytes(), shot.offUs)
                        isLive = true
                    }
                }
                shot.frames = null
                val uri = save(jpeg, isLive)
                runOnUiThread { if (uri != null) showThumb(uri) else toast("Gagal menyimpan") ; if (shot.withLive && !isLive) toast("Live gagal, tersimpan sebagai foto biasa") }
            } catch (e: Throwable) {
                runOnUiThread { toast("Gagal proses: ${e.message}") }
            } finally { temps.forEach { it.delete() } }
        }
    }

    private fun save(bytes: ByteArray, isLive: Boolean): Uri? {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, if (isLive) "IMG_${ts}_LIVE.jpg" else "IMG_$ts.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) { put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/VivoCam"); put(MediaStore.Images.Media.IS_PENDING, 1) }
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return null
        if (Build.VERSION.SDK_INT >= 29) {
            val u = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            contentResolver.update(uri, u, null, null)
        }
        return uri
    }

    private fun showThumb(uri: Uri) {
        try {
            if (Build.VERSION.SDK_INT >= 29) thumb.setImageBitmap(contentResolver.loadThumbnail(uri, Size(160, 160), null))
            else thumb.setImageURI(uri)
        } catch (_: Exception) {}
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
