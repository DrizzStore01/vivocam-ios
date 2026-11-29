package com.vivocam.ios

import android.Manifest
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Outline
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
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
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

class MainActivity : AppCompatActivity() {
    private lateinit var preview: PreviewView
    private lateinit var shutter: ImageView
    private lateinit var thumb: ImageView
    private lateinit var focusRing: ImageView
    private lateinit var evLabel: TextView
    private lateinit var liveBadge: TextView
    private lateinit var flashOverlay: View
    private lateinit var btnFlash: ImageView
    private lateinit var btnFlip: ImageView
    private lateinit var btnLive: TextView
    private lateinit var btnTone: TextView
    private val zooms by lazy { listOf(findViewById<TextView>(R.id.z1), findViewById<TextView>(R.id.z2), findViewById<TextView>(R.id.z3)) }
    private val zoomTargets = listOf(1f, 2f, 4f)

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
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var busy = false

    private var zoomAnim: ValueAnimator? = null
    private var badgeAnim: ValueAnimator? = null

    private var evIndex = 0
    private var evBase = 0
    private var evActive = false
    private val hideEv = Runnable { evActive = false; evLabel.visibility = View.GONE; focusRing.animate().alpha(0f).setDuration(250).start() }

    private val perms = arrayOf(Manifest.permission.CAMERA)

    private fun dp(v: Float) = v * resources.displayMetrics.density

    private fun roundOutline(radius: Float) = object : ViewOutlineProvider() {
        override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, radius) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        preview = findViewById(R.id.preview)
        shutter = findViewById(R.id.shutter)
        thumb = findViewById(R.id.thumb)
        focusRing = findViewById(R.id.focusRing)
        evLabel = findViewById(R.id.evLabel)
        liveBadge = findViewById(R.id.liveBadge)
        flashOverlay = findViewById(R.id.flashOverlay)
        btnFlash = findViewById(R.id.btnFlash)
        btnFlip = findViewById(R.id.btnFlip)
        btnLive = findViewById(R.id.btnLive)
        btnTone = findViewById(R.id.btnTone)

        // ---- layout: rounded 3:4 viewfinder card ----
        val margin = dp(8f).toInt()
        val pw = resources.displayMetrics.widthPixels - margin * 2
        val ph = pw * 4 / 3
        val top = dp(74f).toInt()
        preview.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        preview.scaleType = PreviewView.ScaleType.FILL_CENTER
        for (v in listOf(preview, flashOverlay)) {
            v.layoutParams = FrameLayout.LayoutParams(pw, ph).apply { topMargin = top; leftMargin = margin }
            v.outlineProvider = roundOutline(dp(26f)); v.clipToOutline = true
        }
        (findViewById<View>(R.id.zoomRow).layoutParams as FrameLayout.LayoutParams).topMargin = top + ph - dp(58f).toInt()
        (liveBadge.layoutParams as FrameLayout.LayoutParams).apply { topMargin = top + dp(14f).toInt(); leftMargin = margin + dp(14f).toInt() }
        (findViewById<View>(R.id.modePhoto).layoutParams as FrameLayout.LayoutParams).topMargin = top + ph + dp(12f).toInt()
        thumb.outlineProvider = roundOutline(dp(12f)); thumb.clipToOutline = true
        zooms.forEach { it.background = ContextCompat.getDrawable(this, R.drawable.chip_bg) }

        shutter.setOnClickListener { takePhoto() }
        btnFlip.setOnClickListener {
            btnFlip.animate().rotationBy(180f).setDuration(380).setInterpolator(DecelerateInterpolator()).start()
            preview.animate().alpha(0.2f).setDuration(130).withEndAction {
                lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
                bind()
                preview.animate().alpha(1f).setDuration(280).start()
            }.start()
        }
        btnFlash.setOnClickListener { cycleFlash() }
        btnLive.setOnClickListener {
            liveOn = !liveOn; updateToggles(); toast(if (liveOn) "Live Photo aktif" else "Live Photo mati"); bind()
        }
        btnTone.setOnClickListener {
            toneOn = !toneOn; updateToggles(); toast(if (toneOn) "Tone iPhone aktif" else "Tone asli kamera")
        }
        zooms.forEachIndexed { i, v -> v.setOnClickListener { smoothZoom(zoomTargets[i]) } }
        updateToggles()

        val sg = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                zoomAnim?.cancel()
                val z = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
                setZoom(z * d.scaleFactor)
                return true
            }
        })
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var moved = false; var multi = false
        preview.setOnTouchListener { v, e ->
            sg.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; moved = false; multi = false; evBase = evIndex }
                MotionEvent.ACTION_POINTER_DOWN -> multi = true
                MotionEvent.ACTION_MOVE -> if (!multi && !sg.isInProgress && evActive) {
                    val dy = e.y - downY
                    if (moved || abs(dy) > slop * 2) { moved = true; adjustEv(dy) }
                }
                MotionEvent.ACTION_UP -> if (!multi && !moved && !sg.isInProgress && abs(e.x - downX) < slop * 3 && abs(e.y - downY) < slop * 3) {
                    focusAt(e.x, e.y); v.performClick()
                }
            }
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
        val on = 0xFFFFD60A.toInt(); val off = 0xFFFFFFFF.toInt()
        btnLive.setTextColor(if (liveOn) on else off)
        btnLive.compoundDrawablesRelative[0]?.mutate()?.setTint(if (liveOn) on else off)
        btnTone.setTextColor(if (toneOn) on else off)
    }

    private fun start() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({ provider = f.get(); bind() }, ContextCompat.getMainExecutor(this))
    }

    private fun bind() {
        val p = provider ?: return
        p.unbindAll()
        live.reset()
        evIndex = 0
        zoomAnim?.cancel()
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
                        .setResolutionStrategy(ResolutionStrategy(Size(720, 540), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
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
        btnFlash.setImageResource(when (flashMode) {
            ImageCapture.FLASH_MODE_AUTO -> R.drawable.ic_flash_auto
            ImageCapture.FLASH_MODE_ON -> R.drawable.ic_flash_on
            else -> R.drawable.ic_flash_off
        })
        btnFlash.setColorFilter(if (flashMode == ImageCapture.FLASH_MODE_OFF) 0xFFFFFFFF.toInt() else 0xFFFFD60A.toInt())
        btnFlash.animate().scaleX(1.2f).scaleY(1.2f).setDuration(90).withEndAction { btnFlash.animate().scaleX(1f).scaleY(1f).setDuration(140).start() }.start()
        btnFlash.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    // ---------- zoom ----------
    private fun setZoom(ratio: Float) {
        val c = camera ?: return
        val st = c.cameraInfo.zoomState.value ?: return
        val r = ratio.coerceIn(st.minZoomRatio, st.maxZoomRatio)
        c.cameraControl.setZoomRatio(r)
        updateZoomUi(r)
    }

    /** Smooth (log-space, decelerating) zoom like the iPhone camera. */
    private fun smoothZoom(target: Float) {
        val c = camera ?: return
        val st = c.cameraInfo.zoomState.value ?: return
        val to = target.coerceIn(st.minZoomRatio, st.maxZoomRatio)
        val from = st.zoomRatio
        zoomAnim?.cancel()
        if (abs(to - from) < 0.01f) return
        zoomAnim = ValueAnimator.ofFloat(ln(from), ln(to)).apply {
            duration = 420
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                val z = exp(it.animatedValue as Float)
                c.cameraControl.setZoomRatio(z)
                updateZoomUi(z)
            }
            start()
        }
    }

    private fun updateZoomUi(r: Float) {
        val active = zoomTargets.indices.minByOrNull { abs(zoomTargets[it] - r) } ?: 0
        zooms.forEachIndexed { i, v ->
            val on = i == active
            v.text = if (on) String.format(Locale.US, "%.1fx", r).replace(".0x", "x") else zoomTargets[i].toInt().toString()
            v.setTextColor(if (on) 0xFFFFD60A.toInt() else 0xFFFFFFFF.toInt())
            val s = if (on) 1.12f else 0.9f
            if (abs(v.scaleX - s) > 0.01f) v.animate().scaleX(s).scaleY(s).setDuration(160).start()
        }
    }

    // ---------- focus + exposure ----------
    private fun focusAt(x: Float, y: Float) {
        val c = camera ?: return
        val pt = preview.meteringPointFactory.createPoint(x, y)
        c.cameraControl.startFocusAndMetering(
            FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB)
                .setAutoCancelDuration(4, TimeUnit.SECONDS).build())
        focusRing.animate().cancel()
        focusRing.x = preview.x + x - focusRing.width / 2
        focusRing.y = preview.y + y - focusRing.height / 2
        focusRing.visibility = View.VISIBLE
        focusRing.alpha = 1f; focusRing.scaleX = 1.35f; focusRing.scaleY = 1.35f
        focusRing.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(DecelerateInterpolator()).start()
        evLabel.x = focusRing.x + focusRing.width + dp(8f)
        evLabel.y = focusRing.y + focusRing.height / 2 - dp(10f)
        showEv()
        evActive = true
        ui.removeCallbacks(hideEv); ui.postDelayed(hideEv, 3500)
    }

    private fun showEv() {
        val st = camera?.cameraInfo?.exposureState ?: return
        if (!st.isExposureCompensationSupported) return
        evLabel.text = String.format(Locale.US, "☀ %+.1f", evIndex * st.exposureCompensationStep.toFloat())
        evLabel.visibility = View.VISIBLE
    }

    private fun adjustEv(dy: Float) {
        val c = camera ?: return
        val st = c.cameraInfo.exposureState
        if (!st.isExposureCompensationSupported) return
        val range = st.exposureCompensationRange
        val idx = (evBase + (-dy / dp(20f)).toInt()).coerceIn(range.lower, range.upper)
        if (idx != evIndex) {
            evIndex = idx
            c.cameraControl.setExposureCompensationIndex(idx)
            showEv()
            ui.removeCallbacks(hideEv); ui.postDelayed(hideEv, 3500)
        }
    }

    // ---------- live badge / shutter feedback ----------
    private fun setBadge(on: Boolean) {
        badgeAnim?.cancel()
        if (on) {
            liveBadge.visibility = View.VISIBLE
            badgeAnim = ValueAnimator.ofFloat(1f, 0.35f).apply {
                duration = 450; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
                addUpdateListener { liveBadge.alpha = it.animatedValue as Float }
                start()
            }
        } else liveBadge.visibility = View.GONE
    }

    private fun pressAnim() {
        shutter.animate().scaleX(0.86f).scaleY(0.86f).setDuration(70).withEndAction {
            shutter.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(OvershootInterpolator(3f)).start()
        }.start()
    }

    private fun flashScreen() {
        flashOverlay.animate().cancel()
        flashOverlay.alpha = 0.75f
        flashOverlay.animate().alpha(0f).setDuration(240).start()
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

    private fun endBusy(resetTorch: Boolean = false) {
        busy = false
        shutter.alpha = 1f
        setBadge(false)
        if (resetTorch) {
            camera?.cameraControl?.enableTorch(false)
            imageCapture?.flashMode = flashMode
        }
    }

    private fun takePhoto() {
        val ic = imageCapture ?: return
        val cam = camera ?: return
        if (busy) return
        busy = true
        pressAnim()
        shutter.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val useIphoneFlashSequence = liveOn &&
            lensFacing == CameraSelector.LENS_FACING_BACK &&
            cam.cameraInfo.hasFlashUnit() &&
            (flashMode == ImageCapture.FLASH_MODE_ON || (flashMode == ImageCapture.FLASH_MODE_AUTO && live.avgLuma < 85))

        if (useIphoneFlashSequence) {
            runIphoneFlashLiveCapture(ic, cam)
        } else {
            ic.flashMode = flashMode
            captureNormal(ic)
        }
    }

    /**
     * Exact iPhone Live Photo flash choreography on uninterrupted 30fps video stream:
     * 1) Turn on Pre-Flash -> start recording Live Photo video the moment Pre-Flash is lit (~1.25s of lit pre-flash video).
     * 2) In the middle of the video, blink the flash OFF briefly (~110ms) and fire the fast Main Flash ON while capturing the photo.
     * 3) Turn flash OFF cleanly right after the strobe burst and record a full ~1.65s of post-flash video AFTER the flash turns off.
     */
    private fun runIphoneFlashLiveCapture(ic: ImageCapture, cam: Camera) {
        shutter.alpha = 0.5f
        setBadge(true)
        // Disable HAL flash strobe so the camera ISP never freezes/interrupts the 30fps video stream
        ic.flashMode = ImageCapture.FLASH_MODE_OFF
        // Step 1: Turn on Pre-Flash
        cam.cameraControl.enableTorch(true)

        val shot = Shot(true)
        // Wait 120ms for LED to physically light up, then begin recording the Live Photo clip right on the lit pre-flash
        ui.postDelayed({
            // Record a full 1.65s AFTER the main flash burst finishes and turns off
            val ok = live.begin(postNs = 1_650_000_000L, fromStartOnly = true) { frames, off ->
                synchronized(shot) { shot.frames = frames; shot.offUs = off; shot.w = live.width; shot.h = live.height; shot.rot = live.rotation }
                runOnUiThread { endBusy(true) }
                finishShot(shot)
            }
            if (!ok) { endBusy(true); return@postDelayed }

            // Lock AF/AE during the 1.25s pre-flash phase
            val centerPt = preview.meteringPointFactory.createPoint(preview.width / 2f, preview.height / 2f)
            cam.cameraControl.startFocusAndMetering(
                FocusMeteringAction.Builder(centerPt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                    .setAutoCancelDuration(4, TimeUnit.SECONDS).build()
            )

            // Step 2: After 1.25s of pre-flash video, blink OFF briefly (~110ms) just like iPhone before the main flash pop
            ui.postDelayed({
                cam.cameraControl.enableTorch(false)
                // Step 3: 110ms later, fire the fast Main Flash ON and take the photo right at the flash pop
                ui.postDelayed({
                    cam.cameraControl.enableTorch(true)
                    val popMoment = System.nanoTime() + 60_000_000L
                    var torchTurnedOff = false
                    fun turnOffMainFlashAndAnchorPostWindow() {
                        if (!torchTurnedOff) {
                            torchTurnedOff = true
                            cam.cameraControl.enableTorch(false)
                            // Anchor postNs (1.65s) from the moment the main flash turns off so the clip never ends while flash is still on
                            live.markPhoto(System.nanoTime(), strobePeakTs = popMoment)
                        }
                    }
                    // Safety timer: turn off the main flash after ~240ms if sensor already exposed, or right inside onCaptureSuccess
                    ui.postDelayed({
                        ic.takePicture(procExec, object : ImageCapture.OnImageCapturedCallback() {
                            override fun onCaptureSuccess(image: ImageProxy) {
                                // Step 4: Immediately turn off main flash and record 1.65s of post-flash video
                                runOnUiThread {
                                    turnOffMainFlashAndAnchorPostWindow()
                                    flashScreen()
                                }
                                saveCapturedProxyToShot(image, shot, true)
                            }
                            override fun onError(e: ImageCaptureException) {
                                live.cancel()
                                runOnUiThread { toast("Gagal: ${e.message}"); endBusy(true) }
                            }
                        })
                    }, 55)
                }, 110)
            }, 1250)
        }, 120)
    }

    private fun captureNormal(ic: ImageCapture) {
        val shot = Shot(liveOn)
        if (shot.withLive) {
            shutter.alpha = 0.5f
            setBadge(true)
            val ok = live.begin(postNs = 1_500_000_000L, fromStartOnly = false) { frames, off ->
                synchronized(shot) { shot.frames = frames; shot.offUs = off; shot.w = live.width; shot.h = live.height; shot.rot = live.rotation }
                runOnUiThread { endBusy(false) }
                finishShot(shot)
            }
            if (!ok) { endBusy(false); return }
        }
        ic.takePicture(procExec, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val moment = System.nanoTime() - 100_000_000L
                if (shot.withLive) live.markPhoto(moment, strobePeakTs = 0L)
                runOnUiThread { flashScreen(); if (!shot.withLive) endBusy(false) }
                saveCapturedProxyToShot(image, shot, false)
            }
            override fun onError(e: ImageCaptureException) {
                if (shot.withLive) live.cancel()
                runOnUiThread { toast("Gagal: ${e.message}"); endBusy(false) }
            }
        })
    }

    private fun saveCapturedProxyToShot(image: ImageProxy, shot: Shot, resetTorchOnError: Boolean) {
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
            runOnUiThread { toast("Gagal: ${e.message}"); endBusy(resetTorchOnError) }
        } finally { image.close() }
        finishShot(shot)
    }

    private fun finishShot(shot: Shot) {
        synchronized(shot) { if (!shot.ready) return }
        val photo = shot.photo ?: return
        val useTone = toneOn
        procExec.execute {
            val temps = ArrayList<File>()
            try {
                temps.add(photo)
                // 1) Encode the 60fps stabilized Live Photo video FIRST and immediately free all video frame buffers
                //    before allocating the 13MP Bitmap in Tone.apply(), preventing any OutOfMemoryError crash on 3GB RAM.
                var mp4Bytes: ByteArray? = null
                var mappedOffUs = 0L
                val frames = shot.frames?.toMutableList()
                shot.frames = null
                if (shot.withLive && frames != null && frames.size >= 6) {
                    val mp4 = File(cacheDir, "live_${System.nanoTime()}.mp4"); temps.add(mp4)
                    mappedOffUs = LiveEncoder.encode(frames, shot.w, shot.h, shot.rot, mp4, useTone, shot.offUs)
                    frames.clear()
                    if (mappedOffUs >= 0L && mp4.exists()) {
                        mp4Bytes = mp4.readBytes()
                    }
                }

                // 2) Now that video frames are freed from RAM, apply full-res iPhone Tone to the JPEG photo
                var jpegFile = photo
                if (useTone) {
                    val toned = File(cacheDir, "tone_${System.nanoTime()}.jpg"); temps.add(toned)
                    if (Tone.apply(photo, toned)) jpegFile = toned
                }
                var jpeg = jpegFile.readBytes()
                var isLive = false
                if (mp4Bytes != null) {
                    jpeg = MotionPhoto.build(jpeg, mp4Bytes, mappedOffUs)
                    isLive = true
                }
                val uri = save(jpeg, isLive)
                runOnUiThread {
                    if (uri != null) showThumb(uri) else toast("Gagal menyimpan")
                    if (shot.withLive && !isLive) toast("Live gagal, tersimpan sebagai foto biasa")
                }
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
            if (Build.VERSION.SDK_INT >= 29) thumb.setImageBitmap(contentResolver.loadThumbnail(uri, Size(200, 200), null))
            else thumb.setImageURI(uri)
            thumb.scaleX = 0.7f; thumb.scaleY = 0.7f
            thumb.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(2f)).start()
        } catch (_: Exception) {}
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
