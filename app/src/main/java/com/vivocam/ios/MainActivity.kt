package com.vivocam.ios

import android.Manifest
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.*
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.ln

class MainActivity : AppCompatActivity(), SensorEventListener {
    private lateinit var preview: CameraGlPreviewView
    private var previewUseCase: Preview? = null
    private lateinit var overlayView: CameraOverlayView
    private lateinit var topScrim: View
    private lateinit var bottomScrim: View
    private lateinit var shutter: ImageView
    private lateinit var thumb: ImageView
    private lateinit var evLabel: TextView
    private lateinit var liveBadge: TextView
    private lateinit var timerCountdownTxt: TextView
    private lateinit var flashOverlay: View
    private lateinit var btnLiveTop: ImageView
    private lateinit var btnFlash: ImageView
    private lateinit var btnMenuDots: ImageView
    private lateinit var sceneBadge: TextView
    private lateinit var fStopBadge: TextView
    private lateinit var qrActionPill: TextView
    private lateinit var btnFlip: ImageView
    private lateinit var btnFormatPill: LinearLayout
    private lateinit var txtFormatMain: TextView
    private lateinit var txtFormatSub: TextView
    private lateinit var modeTrack: LinearLayout
    private lateinit var tabPortrait: TextView
    private lateinit var tabPhoto: TextView
    private lateinit var zoomDial: ZoomDialView
    private lateinit var stylesPad: StylesPadView
    private lateinit var menuBtnAiMode: LinearLayout
    private lateinit var menuTxtAiMode: TextView
    private lateinit var menuBtnQrToggle: LinearLayout
    private lateinit var menuTxtQrToggle: TextView

    // iOS 26 Liquid Glass Pop-Out Card Menu views
    private lateinit var ios26MenuCard: LinearLayout
    private lateinit var menuGridContainer: LinearLayout
    private lateinit var effectsPanel: LinearLayout
    private lateinit var perspectivePanel: LinearLayout
    private lateinit var effectsContainer: LinearLayout
    private lateinit var effectTitleTxt: TextView
    private lateinit var effectSubTxt: TextView

    private lateinit var menuCircleFlash: FrameLayout
    private lateinit var menuIconFlash: ImageView
    private lateinit var menuTxtFlash: TextView
    private lateinit var menuCircleLive: FrameLayout
    private lateinit var menuIconLive: ImageView
    private lateinit var menuTxtLive: TextView
    private lateinit var menuCircleTimer: FrameLayout
    private lateinit var menuIconTimer: ImageView
    private lateinit var menuTxtTimer: TextView
    private lateinit var menuCircleExposure: FrameLayout
    private lateinit var menuTxtExposure: TextView
    private lateinit var menuCircleStyles: FrameLayout
    private lateinit var menuTxtStyles: TextView
    private lateinit var menuCircleAspect: FrameLayout
    private lateinit var menuIconAspectTxt: TextView
    private lateinit var menuTxtAspect: TextView
    private lateinit var menuBtnPerspective: LinearLayout
    private lateinit var menuTxtPerspective: TextView

    // 0.5x Perspective Sliders
    private lateinit var seekWide05: SeekBar
    private lateinit var valWide05: TextView
    private lateinit var seekVertPersp: SeekBar
    private lateinit var valVertPersp: TextView
    private lateinit var seekHorizPersp: SeekBar
    private lateinit var valHorizPersp: TextView

    private val effectCardViews = ArrayList<LinearLayout>()
    private val effectThumbViews = ArrayList<ImageView>()
    private lateinit var z05Btn: TextView
    private val zooms by lazy { listOf(findViewById<TextView>(R.id.z1), findViewById<TextView>(R.id.z2), findViewById<TextView>(R.id.z3)) }
    private val zoomTargets = listOf(1f, 2f, 4f)

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var liveOn = true
    private var gridOn = true
    private var timerSeconds = 0 // 0, 3, or 10
    private var aspectMode = 0   // 0 -> 4:3, 1 -> 16:9, 2 -> 1:1
    private var isHeicLabel = true
    private var menuOpen = false
    private var subPanelMode = 0 // 0 = grid, 1 = styles, 2 = perspective
    private var currentEffect: IosEffect = IosEffect.STANDARD
    @Volatile private var currentPerspective: PerspectiveConfig = PerspectiveConfig.NONE
    private var saved05xPerspective: PerspectiveConfig = PerspectiveConfig.PRESET_05X
    private var is05xModeActive = false
    private var perspTransitionAnim: ValueAnimator? = null
    private var lastSavedUri: Uri? = null

    private var portraitMode = false
    private var portraitFStop = 2.8f
    private val fStops = floatArrayOf(1.4f, 2.0f, 2.8f, 4.0f, 5.6f, 8.0f)
    private var styleToneOffset = 0f
    private var styleWarmOffset = 0f
    private var aiModeIndex = 0 // 0=AUTO, 1=NIGHT, 2=PORTRAIT, 3=FOOD, 4=OUTDOOR, 5=OFF
    private var qrScanEnabled = true
    @Volatile private var currentScene: AiScene = AiScene.AUTO
    private var aeAfLocked = false
    private var lastAiScanMs = 0L
    private var lastPortraitMaskMs = 0L
    @Volatile private var portraitMaskBusy = false
    @Volatile private var qrScanBusy = false
    private var lastQrResult: QrResult? = null
    private var wasFlatAligned = false
    private val hideZoomDial = Runnable { collapseZoomDial() }

    // ---- Video mode state ----
    private var videoMode = false
    private var videoHd60 = true
    private var isRecording = false
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    @Volatile private var videoEngine: IosVideoEngine? = null
    @Volatile private var lastFedFrameTs = 0L
    private var videoOutFile: File? = null
    private var recStartMs = 0L
    private lateinit var recTimerPill: TextView
    private val recTick = object : Runnable {
        override fun run() {
            val sec = ((System.currentTimeMillis() - recStartMs) / 1000L).toInt()
            recTimerPill.text = String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60)
            ui.postDelayed(this, 400)
        }
    }

    private val live = LiveBuffer()
    private val analysisExec = Executors.newSingleThreadExecutor()
    private val previewFxExec = Executors.newSingleThreadExecutor()
    private val procExec = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var busy = false
    @Volatile private var previewFxBusy = false
    private var lastThumbUpdateMs = 0L

    private var zoomAnim: ValueAnimator? = null
    private var badgeAnim: ValueAnimator? = null
    private var focusAnim: ValueAnimator? = null

    private var evIndex = 0
    private var evBase = 0
    private var evActive = false
    private val hideEv = Runnable {
        if (aeAfLocked) {
            evActive = false
            evLabel.visibility = View.GONE
            overlayView.focusAlpha = 0.72f
            overlayView.invalidate()
            return@Runnable
        }
        evActive = false
        evLabel.visibility = View.GONE
        ValueAnimator.ofFloat(overlayView.focusAlpha, 0f).apply {
            duration = 240
            addUpdateListener {
                overlayView.focusAlpha = it.animatedValue as Float
                if (overlayView.focusAlpha <= 0.03f) overlayView.focusVisible = false
                overlayView.invalidate()
            }
            start()
        }
    }

    // Accelerometer for iOS Horizon Level bar
    private var sensorManager: SensorManager? = null
    private var accelSensor: Sensor? = null
    private var smoothRoll = 0f
    private var wasLevelLocked = false

    private val perms = arrayOf(Manifest.permission.CAMERA)

    private fun dp(v: Float) = v * resources.displayMetrics.density

    private fun roundOutline(radius: Float) = object : ViewOutlineProvider() {
        override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, radius) }
    }

    private val circleOutline = object : ViewOutlineProvider() {
        override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) }
    }

    private val prefs by lazy { getSharedPreferences("vivocam_ios_prefs", Context.MODE_PRIVATE) }

    private fun loadSavedPreferences() {
        isHeicLabel = prefs.getBoolean("is_heic_24", true)
        videoHd60 = prefs.getBoolean("video_hd60", true)
        liveOn = prefs.getBoolean("live_on", true)
        portraitMode = prefs.getBoolean("portrait_mode", false)
        portraitFStop = prefs.getFloat("portrait_fstop", 2.8f)
        styleToneOffset = prefs.getFloat("style_tone_off", 0f)
        styleWarmOffset = prefs.getFloat("style_warm_off", 0f)
        aiModeIndex = prefs.getInt("ai_mode_idx", 0)
        qrScanEnabled = prefs.getBoolean("qr_scan_en", true)
        flashMode = prefs.getInt("flash_mode", ImageCapture.FLASH_MODE_OFF)
        timerSeconds = prefs.getInt("timer_seconds", 0)
        aspectMode = prefs.getInt("aspect_mode", 0)
        val fxName = prefs.getString("effect_name", IosEffect.STANDARD.name) ?: IosEffect.STANDARD.name
        currentEffect = try { IosEffect.valueOf(fxName) } catch (_: Exception) { IosEffect.STANDARD }

        val savedW05 = prefs.getFloat("persp_wide05", PerspectiveConfig.PRESET_05X.wide05)
        val savedVert = prefs.getFloat("persp_vert", PerspectiveConfig.PRESET_05X.vert)
        val savedHoriz = prefs.getFloat("persp_horiz", PerspectiveConfig.PRESET_05X.horiz)
        val loadedPreset = PerspectiveConfig(savedW05, savedVert, savedHoriz)
        saved05xPerspective = if (loadedPreset.isActive) loadedPreset else PerspectiveConfig.PRESET_05X

        is05xModeActive = prefs.getBoolean("is_05x_active", false)
        currentPerspective = if (is05xModeActive) saved05xPerspective else PerspectiveConfig.NONE
    }

    private fun savePreferences() {
        prefs.edit()
            .putBoolean("is_heic_24", isHeicLabel)
            .putBoolean("video_hd60", videoHd60)
            .putBoolean("live_on", liveOn)
            .putBoolean("portrait_mode", portraitMode)
            .putFloat("portrait_fstop", portraitFStop)
            .putFloat("style_tone_off", styleToneOffset)
            .putFloat("style_warm_off", styleWarmOffset)
            .putInt("ai_mode_idx", aiModeIndex)
            .putBoolean("qr_scan_en", qrScanEnabled)
            .putInt("flash_mode", flashMode)
            .putInt("timer_seconds", timerSeconds)
            .putInt("aspect_mode", aspectMode)
            .putString("effect_name", currentEffect.name)
            .putFloat("persp_wide05", saved05xPerspective.wide05)
            .putFloat("persp_vert", saved05xPerspective.vert)
            .putFloat("persp_horiz", saved05xPerspective.horiz)
            .putBoolean("is_05x_active", is05xModeActive)
            .apply()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadSavedPreferences()
        setContentView(R.layout.activity_main)
        preview = findViewById(R.id.preview)
        overlayView = findViewById(R.id.overlayView)
        topScrim = findViewById(R.id.topScrim)
        bottomScrim = findViewById(R.id.bottomScrim)
        shutter = findViewById(R.id.shutter)
        thumb = findViewById(R.id.thumb)
        evLabel = findViewById(R.id.evLabel)
        liveBadge = findViewById(R.id.liveBadge)
        timerCountdownTxt = findViewById(R.id.timerCountdownTxt)
        flashOverlay = findViewById(R.id.flashOverlay)
        btnLiveTop = findViewById(R.id.btnLiveTop)
        btnFlash = findViewById(R.id.btnFlash)
        btnMenuDots = findViewById(R.id.btnMenuDots)
        sceneBadge = findViewById(R.id.sceneBadge)
        fStopBadge = findViewById(R.id.fStopBadge)
        qrActionPill = findViewById(R.id.qrActionPill)
        btnFlip = findViewById(R.id.btnFlip)
        btnFormatPill = findViewById(R.id.btnFormatPill)
        txtFormatMain = findViewById(R.id.txtFormatMain)
        txtFormatSub = findViewById(R.id.txtFormatSub)
        modeTrack = findViewById(R.id.modeTrack)
        tabPortrait = findViewById(R.id.tabVideo)
        tabPhoto = findViewById(R.id.tabPhoto)
        zoomDial = findViewById(R.id.zoomDial)
        stylesPad = findViewById(R.id.stylesPad)
        menuBtnAiMode = findViewById(R.id.menuBtnAiMode)
        menuTxtAiMode = findViewById(R.id.menuTxtAiMode)
        menuBtnQrToggle = findViewById(R.id.menuBtnQrToggle)
        menuTxtQrToggle = findViewById(R.id.menuTxtQrToggle)
        recTimerPill = findViewById(R.id.recTimerPill)
        z05Btn = findViewById(R.id.z05)

        ios26MenuCard = findViewById(R.id.ios26MenuCard)
        menuGridContainer = findViewById(R.id.menuGridContainer)
        effectsPanel = findViewById(R.id.effectsPanel)
        perspectivePanel = findViewById(R.id.perspectivePanel)
        effectsContainer = findViewById(R.id.effectsContainer)
        effectTitleTxt = findViewById(R.id.effectTitleTxt)
        effectSubTxt = findViewById(R.id.effectSubTxt)

        menuCircleFlash = findViewById(R.id.menuCircleFlash)
        menuIconFlash = findViewById(R.id.menuIconFlash)
        menuTxtFlash = findViewById(R.id.menuTxtFlash)
        menuCircleLive = findViewById(R.id.menuCircleLive)
        menuIconLive = findViewById(R.id.menuIconLive)
        menuTxtLive = findViewById(R.id.menuTxtLive)
        menuCircleTimer = findViewById(R.id.menuCircleTimer)
        menuIconTimer = findViewById(R.id.menuIconTimer)
        menuTxtTimer = findViewById(R.id.menuTxtTimer)
        menuCircleExposure = findViewById(R.id.menuCircleExposure)
        menuTxtExposure = findViewById(R.id.menuTxtExposure)
        menuCircleStyles = findViewById(R.id.menuCircleStyles)
        menuTxtStyles = findViewById(R.id.menuTxtStyles)
        menuCircleAspect = findViewById(R.id.menuCircleAspect)
        menuIconAspectTxt = findViewById(R.id.menuIconAspectTxt)
        menuTxtAspect = findViewById(R.id.menuTxtAspect)
        menuBtnPerspective = findViewById(R.id.menuBtnPerspective)
        menuTxtPerspective = findViewById(R.id.menuTxtPerspective)

        seekWide05 = findViewById(R.id.seekWide05)
        valWide05 = findViewById(R.id.valWide05)
        seekVertPersp = findViewById(R.id.seekVertPersp)
        valVertPersp = findViewById(R.id.valVertPersp)
        seekHorizPersp = findViewById(R.id.seekHorizPersp)
        valHorizPersp = findViewById(R.id.valHorizPersp)

        thumb.outlineProvider = circleOutline
        thumb.clipToOutline = true

        applyAspectViewportLayout()
        buildEffectsCarousel()
        setupPerspectiveSliders()
        syncSliderValuesOnly(currentPerspective)
        updateEffectLayerVisibility()
        updateFormatPillText()

        shutter.setOnClickListener { onShutterClicked() }
        findViewById<View>(R.id.thumbContainer).setOnClickListener { openLastPhotoInGallery() }
        btnFlip.setOnClickListener {
            if (isRecording) return@setOnClickListener
            if (menuOpen) closeIos26Menu()
            btnFlip.animate().rotationBy(180f).setDuration(380).setInterpolator(DecelerateInterpolator()).start()
            preview.animate().alpha(0.2f).setDuration(130).withEndAction {
                lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
                bind()
                preview.animate().alpha(1f).setDuration(280).start()
            }.start()
        }

        btnFormatPill.setOnClickListener {
            btnFormatPill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            isHeicLabel = !isHeicLabel
            updateFormatPillText()
            savePreferences()
            toast(if (isHeicLabel) "HEIC 24MP (Super-Res Detail & Hemat Memori)" else "JPEG MAX (100% Uncompressed Maximum Quality)")
        }

        btnLiveTop.setOnClickListener {
            liveOn = !liveOn
            updateToggles()
            savePreferences()
            btnLiveTop.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (liveOn) showLiveBadgeBriefly()
            toast(if (liveOn) "LIVE ON (30 FPS)" else "LIVE OFF")
            bind()
        }
        btnFlash.setOnClickListener { cycleFlash() }
        btnMenuDots.setOnClickListener { toggleIos26Menu(targetSubPanel = 0) }
        // Center-Locked Sliding Mode Carousel: swipe left/right on modePill or tap labels
        val modePillView = findViewById<View>(R.id.modePill)
        var modeDownX = 0f
        modePillView.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { modeDownX = ev.rawX; false }
                MotionEvent.ACTION_UP -> {
                    val dx = ev.rawX - modeDownX
                    if (abs(dx) > dp(22f)) {
                        modePillView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        setPortraitMode(dx > 0f)
                        true
                    } else false
                }
                else -> false
            }
        }
        tabPortrait.setOnClickListener {
            tabPortrait.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            setPortraitMode(true)
        }
        tabPhoto.setOnClickListener {
            if (portraitMode) {
                tabPhoto.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                setPortraitMode(false)
            } else {
                toggleIos26Menu(targetSubPanel = 0)
            }
        }

        // Photographic Styles 2D Control Pad (Tone x Warmth)
        stylesPad.toneValue = styleToneOffset
        stylesPad.warmValue = styleWarmOffset
        stylesPad.onPadChanged = { tVal, wVal, fromUser ->
            styleToneOffset = tVal
            styleWarmOffset = wVal
            preview.styleToneOffset = tVal
            preview.styleWarmOffset = wVal
            effectSubTxt.text = String.format(Locale.US, "TONE %+d · WARMTH %+d", (tVal * 50).toInt(), (wVal * 50).toInt())
            if (fromUser) savePreferences()
        }

        // Manual AI Mode & QR Scanner toggles
        menuBtnAiMode.setOnClickListener {
            aiModeIndex = (aiModeIndex + 1) % 6
            menuBtnAiMode.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            applyManualAiScene()
            updateToggles()
            savePreferences()
        }
        menuBtnQrToggle.setOnClickListener {
            qrScanEnabled = !qrScanEnabled
            menuBtnQrToggle.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (!qrScanEnabled) {
                lastQrResult = null
                qrActionPill.visibility = View.GONE
            }
            updateToggles()
            savePreferences()
        }
        fStopBadge.setOnClickListener {
            fStopBadge.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            val idx = fStops.indexOfFirst { abs(it - portraitFStop) < 0.15f }
            portraitFStop = fStops[(idx + 1) % fStops.size]
            updatePortraitUi()
            savePreferences()
            toast("Aperture ${String.format(Locale.US, "f/%.1f", portraitFStop)}")
        }
        qrActionPill.setOnClickListener {
            val qr = lastQrResult ?: return@setOnClickListener
            qrActionPill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (qr.isUrl) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(qr.rawValue)))
                } catch (_: Throwable) {
                    toast("Tidak bisa membuka link")
                }
            } else {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("QR", qr.rawValue))
                toast("Disalin: ${qr.rawValue}")
            }
        }

        // 0.5x Ultra-Wide Perspective Zoom Toggle button (.5)
        z05Btn.setOnClickListener {
            z05Btn.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (!is05xModeActive) {
                // Smoothly animate from current zoom (1x / 2x / 4x) into 0.5x Ultra-Wide Perspective!
                val targetCfg = if (saved05xPerspective.isActive) saved05xPerspective else PerspectiveConfig.PRESET_05X
                animateLensAndPerspective(targetZoom = 1f, targetPersp = targetCfg, to05x = true)
            } else {
                // Tap .5x again while already in 0.5x mode -> open the Perspective Sliders panel!
                openIos26Menu(targetSubPanel = 2)
            }
        }

        // 1x, 2x, 4x zoom buttons + expandable visible iOS Zoom Ruler Wheel
        zooms.forEachIndexed { i, v ->
            v.setOnClickListener {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                animateLensAndPerspective(targetZoom = zoomTargets[i], targetPersp = PerspectiveConfig.NONE, to05x = false)
            }
            v.setOnLongClickListener {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                expandZoomDial()
                true
            }
        }
        zoomDial.onZoomChanged = { z ->
            zoomAnim?.cancel()
            if (is05xModeActive) {
                is05xModeActive = false
                currentPerspective = PerspectiveConfig.NONE
                updateEffectLayerVisibility()
            }
            setZoom(z)
            ui.removeCallbacks(hideZoomDial)
        }
        zoomDial.onDialInteractionEnd = {
            ui.removeCallbacks(hideZoomDial)
            ui.postDelayed(hideZoomDial, 1300)
        }
        val zoomRowView = findViewById<View>(R.id.zoomRow)
        var zoomDragStartX = 0f
        zoomRowView.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { zoomDragStartX = ev.rawX; false }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(ev.rawX - zoomDragStartX) > dp(14f)) {
                        expandZoomDial()
                        true
                    } else false
                }
                else -> false
            }
        }

        // 6 buttons inside the iOS 26 Liquid Glass Pop-Out Card Menu
        findViewById<View>(R.id.menuBtnFlash).setOnClickListener { cycleFlash() }
        findViewById<View>(R.id.menuBtnLive).setOnClickListener {
            if (portraitMode) { toast("Live Photo tidak tersedia di mode Portrait"); return@setOnClickListener }
            liveOn = !liveOn
            updateToggles()
            savePreferences()
            menuCircleLive.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (liveOn) showLiveBadgeBriefly()
            toast(if (liveOn) "LIVE ON (30 FPS)" else "LIVE OFF")
            bind()
        }
        findViewById<View>(R.id.menuBtnTimer).setOnClickListener {
            timerSeconds = when (timerSeconds) { 0 -> 3; 3 -> 10; else -> 0 }
            menuCircleTimer.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            updateToggles()
            savePreferences()
            toast(if (timerSeconds == 0) "Timer Off" else "Timer ${timerSeconds}s")
        }
        findViewById<View>(R.id.menuBtnExposure).setOnClickListener {
            menuCircleExposure.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            closeIos26Menu()
            focusAt(overlayView.width / 2f, overlayView.height / 2f)
            updateEvUi(showPill = true)
            toast("Geser atas/bawah untuk atur Exposure (± EV)")
        }
        findViewById<View>(R.id.menuBtnStyles).setOnClickListener {
            menuCircleStyles.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            switchMenuSubPanel(1)
        }
        findViewById<View>(R.id.menuBtnAspect).setOnClickListener {
            aspectMode = (aspectMode + 1) % 3
            menuCircleAspect.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            applyAspectViewportLayout()
            updateToggles()
            savePreferences()
        }
        menuBtnPerspective.setOnClickListener {
            menuBtnPerspective.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (!currentPerspective.isActive) {
                val targetCfg = if (saved05xPerspective.isActive) saved05xPerspective else PerspectiveConfig.PRESET_05X
                animateLensAndPerspective(targetZoom = 1f, targetPersp = targetCfg, to05x = true)
            }
            switchMenuSubPanel(2)
        }
        findViewById<View>(R.id.btnBackToGrid).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            switchMenuSubPanel(0)
        }
        findViewById<View>(R.id.btnPerspBack).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            switchMenuSubPanel(0)
        }
        findViewById<View>(R.id.btnPerspReset).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            saved05xPerspective = PerspectiveConfig.PRESET_05X
            animateLensAndPerspective(
                targetZoom = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f,
                targetPersp = PerspectiveConfig.NONE,
                to05x = false
            )
        }

        updateToggles()
        applyManualAiScene()
        updatePortraitUi()

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        val sg = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                zoomAnim?.cancel()
                val z = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
                setZoom(z * d.scaleFactor)
                return true
            }
        })
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                focusAt(e.x, e.y, lockAeAf = false)
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                preview.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                focusAt(e.x, e.y, lockAeAf = true)
            }
        })
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downY = 0f; var moved = false; var multi = false
        preview.setOnTouchListener { _, e ->
            if (menuOpen && e.actionMasked == MotionEvent.ACTION_DOWN) {
                closeIos26Menu()
                return@setOnTouchListener true
            }
            sg.onTouchEvent(e)
            gd.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downY = e.y; moved = false; multi = false; evBase = evIndex }
                MotionEvent.ACTION_POINTER_DOWN -> multi = true
                MotionEvent.ACTION_MOVE -> if (!multi && !sg.isInProgress && evActive) {
                    val dy = e.y - downY
                    if (moved || abs(dy) > slop * 1.5f) { moved = true; adjustEv(dy) }
                }
            }
            true
        }

        if (perms.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) start()
        else requestPermissions(perms, 1)
    }

    private fun setupPerspectiveSliders() {
        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val w05 = (seekWide05.progress / 100f).coerceIn(0f, 1f)
                val vert = ((seekVertPersp.progress - 100) / 100f).coerceIn(-1f, 1f)
                val horiz = ((seekHorizPersp.progress - 100) / 100f).coerceIn(-1f, 1f)
                valWide05.text = "${seekWide05.progress}%"
                valVertPersp.text = String.format(Locale.US, "%+d", seekVertPersp.progress - 100)
                valHorizPersp.text = String.format(Locale.US, "%+d", seekHorizPersp.progress - 100)
                currentPerspective = PerspectiveConfig(w05, vert, horiz)
                if (fromUser) {
                    is05xModeActive = currentPerspective.isActive
                    if (currentPerspective.isActive) {
                        saved05xPerspective = currentPerspective
                    }
                    savePreferences()
                    updateEffectLayerVisibility()
                    updateZoomUi(camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f)
                    updateToggles()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }
        seekWide05.setOnSeekBarChangeListener(listener)
        seekVertPersp.setOnSeekBarChangeListener(listener)
        seekHorizPersp.setOnSeekBarChangeListener(listener)
    }

    private fun applyPerspectiveConfigToSliders(cfg: PerspectiveConfig) {
        currentPerspective = cfg
        seekWide05.progress = (cfg.wide05 * 100f).toInt().coerceIn(0, 100)
        seekVertPersp.progress = (cfg.vert * 100f + 100f).toInt().coerceIn(0, 200)
        seekHorizPersp.progress = (cfg.horiz * 100f + 100f).toInt().coerceIn(0, 200)
        valWide05.text = "${seekWide05.progress}%"
        valVertPersp.text = String.format(Locale.US, "%+d", seekVertPersp.progress - 100)
        valHorizPersp.text = String.format(Locale.US, "%+d", seekHorizPersp.progress - 100)
        updateEffectLayerVisibility()
        updateZoomUi(camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f)
        updateToggles()
    }

    private fun applyAspectViewportLayout() {
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val frameH = when (aspectMode) {
            1 -> (screenW * 16 / 9).coerceAtMost(screenH)
            2 -> screenW
            else -> screenW * 4 / 3
        }
        val topBarH = when (aspectMode) {
            1 -> ((screenH - frameH) / 2).coerceAtLeast(0)
            2 -> ((screenH - frameH) * 0.36f).toInt()
            else -> dp(68f).toInt()
        }
        val bottomScrimH = (screenH - topBarH - frameH).coerceAtLeast(0)

        topScrim.layoutParams = FrameLayout.LayoutParams(screenW, topBarH).apply { gravity = Gravity.TOP }
        bottomScrim.layoutParams = FrameLayout.LayoutParams(screenW, bottomScrimH).apply { gravity = Gravity.BOTTOM }

        preview.layoutParams = FrameLayout.LayoutParams(screenW, frameH).apply { topMargin = topBarH }
        overlayView.layoutParams = FrameLayout.LayoutParams(screenW, frameH).apply { topMargin = topBarH }
        flashOverlay.layoutParams = FrameLayout.LayoutParams(screenW, frameH).apply { topMargin = topBarH }

        val zoomBottomY = (topBarH + (screenW * 4 / 3) - dp(48f).toInt()).coerceIn(dp(200f).toInt(), screenH - dp(190f).toInt())
        (findViewById<View>(R.id.zoomRow).layoutParams as FrameLayout.LayoutParams).topMargin = zoomBottomY
        (zoomDial.layoutParams as FrameLayout.LayoutParams).topMargin = zoomBottomY - dp(5f).toInt()
        (qrActionPill.layoutParams as FrameLayout.LayoutParams).topMargin = zoomBottomY - dp(44f).toInt()
        (liveBadge.layoutParams as FrameLayout.LayoutParams).topMargin = maxOf(topBarH + dp(12f).toInt(), dp(64f).toInt())
        (evLabel.layoutParams as FrameLayout.LayoutParams).topMargin = maxOf(topBarH + dp(12f).toInt(), dp(64f).toInt())
        (sceneBadge.layoutParams as FrameLayout.LayoutParams).topMargin = maxOf(topBarH + dp(12f).toInt(), dp(64f).toInt())
        (fStopBadge.layoutParams as FrameLayout.LayoutParams).topMargin = maxOf(topBarH + dp(12f).toInt(), dp(64f).toInt())
    }

    private fun updateFormatPillText() {
        if (videoMode) {
            txtFormatMain.text = if (videoHd60) "HD" else "FHD"
            txtFormatSub.text = if (videoHd60) "60" else "30"
        } else if (isHeicLabel) {
            txtFormatMain.text = "HEIC"
            txtFormatSub.text = "24"
        } else {
            txtFormatMain.text = "JPEG"
            txtFormatSub.text = "MAX"
        }
    }

    override fun onResume() {
        super.onResume()
        preview.onResume()
        accelSensor?.let { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    override fun onPause() {
        super.onPause()
        preview.onPause()
        savePreferences()
        if (isRecording) stopRecording()
        sensorManager?.unregisterListener(this)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            onShutterClicked()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val v = event?.values ?: return
        if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            val gx = v[0]; val gy = v[1]
            if (abs(gx) + abs(gy) > 2.5f) {
                overlayView.flatActive = false
                val rawRoll = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
                smoothRoll = smoothRoll * 0.82f + rawRoll * 0.18f
                overlayView.rollDeg = smoothRoll
                val isLevel = abs(smoothRoll) <= 1.15f && abs(smoothRoll) < 15f
                if (isLevel && !wasLevelLocked && gridOn) {
                    overlayView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                wasLevelLocked = isLevel
            } else {
                // Flat-lay top-down leveling (for food / document shots)
                overlayView.flatActive = true
                overlayView.flatDx = gx
                overlayView.flatDy = gy
                val aligned = abs(gx) < 0.28f && abs(gy) < 0.28f
                if (aligned && !wasFlatAligned && gridOn) {
                    overlayView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                wasFlatAligned = aligned
                overlayView.invalidate()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun toggleIos26Menu(targetSubPanel: Int) {
        if (menuOpen) {
            closeIos26Menu()
        } else {
            openIos26Menu(targetSubPanel)
        }
    }

    private fun openIos26Menu(targetSubPanel: Int) {
        menuOpen = true
        btnMenuDots.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        switchMenuSubPanel(targetSubPanel, animate = false)

        ios26MenuCard.visibility = View.VISIBLE
        ios26MenuCard.alpha = 0f
        ios26MenuCard.scaleX = 0.92f
        ios26MenuCard.scaleY = 0.92f
        ios26MenuCard.translationY = dp(40f)
        ios26MenuCard.animate()
            .alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(230).setInterpolator(OvershootInterpolator(1.1f))
            .start()
        updateToggles()
    }

    private fun closeIos26Menu() {
        if (!menuOpen) return
        menuOpen = false
        subPanelMode = 0
        ios26MenuCard.animate()
            .alpha(0f).scaleX(0.92f).scaleY(0.92f).translationY(dp(40f))
            .setDuration(180).setInterpolator(DecelerateInterpolator())
            .withEndAction { ios26MenuCard.visibility = View.GONE }
            .start()
        updateToggles()
    }

    private fun switchMenuSubPanel(mode: Int, animate: Boolean = true) {
        subPanelMode = mode
        menuGridContainer.visibility = if (mode == 0) View.VISIBLE else View.GONE
        effectsPanel.visibility = if (mode == 1) View.VISIBLE else View.GONE
        perspectivePanel.visibility = if (mode == 2) View.VISIBLE else View.GONE
        if (animate) {
            val activeView = when (mode) {
                1 -> effectsPanel
                2 -> perspectivePanel
                else -> menuGridContainer
            }
            activeView.alpha = 0f
            activeView.animate().alpha(1f).setDuration(170).start()
        }
    }

    private fun buildEffectsCarousel() {
        effectsContainer.removeAllViews()
        effectCardViews.clear()
        effectThumbViews.clear()
        val all = IosEffect.values()
        all.forEach { fx ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                val lp = LinearLayout.LayoutParams(dp(66f).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.marginEnd = dp(8f).toInt()
                layoutParams = lp
                setOnClickListener { selectEffect(fx, true) }
            }

            val label = TextView(this).apply {
                text = fx.title
                textSize = 10f
                gravity = Gravity.CENTER
                maxLines = 1
                setTextColor(0xCCFFFFFF.toInt())
                paint.isFakeBoldText = true
                val lLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lLp.bottomMargin = dp(5f).toInt()
                layoutParams = lLp
            }

            val squareBox = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(56f).toInt(), dp(56f).toInt())
                setPadding(dp(2f).toInt(), dp(2f).toInt(), dp(2f).toInt(), dp(2f).toInt())
            }
            val thumbImg = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(8f)
                    setColor(fx.badgeColor and 0x55FFFFFF)
                }
                outlineProvider = roundOutline(dp(8f))
                clipToOutline = true
            }
            squareBox.addView(thumbImg)

            card.addView(label)
            card.addView(squareBox)
            effectsContainer.addView(card)
            effectCardViews.add(card)
            effectThumbViews.add(thumbImg)
        }
        refreshEffectsCarouselSelection()
    }

    private fun selectEffect(fx: IosEffect, haptic: Boolean) {
        currentEffect = fx
        if (haptic) effectsPanel.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        updateEffectLayerVisibility()
        refreshEffectsCarouselSelection()
        updateToggles()
        savePreferences()
    }

    private fun updateEffectLayerVisibility() {
        preview.effect = currentEffect
        preview.perspective = currentPerspective
        preview.styleToneOffset = styleToneOffset
        preview.styleWarmOffset = styleWarmOffset
        preview.aiScene = currentScene
        preview.portraitActive = portraitMode
        preview.portraitFStop = portraitFStop
    }

    private fun refreshEffectsCarouselSelection() {
        val all = IosEffect.values()
        effectTitleTxt.text = currentEffect.title.uppercase(Locale.US)
        effectSubTxt.text = currentEffect.subtitle

        all.forEachIndexed { i, fx ->
            val card = effectCardViews.getOrNull(i) ?: return@forEachIndexed
            val selected = fx == currentEffect
            val label = card.getChildAt(0) as? TextView
            val squareBox = card.getChildAt(1) as? FrameLayout
            label?.setTextColor(if (selected) 0xFFFFD60A.toInt() else 0xAAFFFFFF.toInt())
            squareBox?.setBackgroundResource(if (selected) R.drawable.filter_thumb_selected else R.drawable.filter_thumb_normal)
        }
    }

    private fun onRealtimeEffectFrame(frame: Frame, w: Int, h: Int, rot: Int) {
        val trayOpen = menuOpen && subPanelMode == 1
        if (!trayOpen) return
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastThumbUpdateMs <= 350L || previewFxBusy) return
        previewFxBusy = true
        lastThumbUpdateMs = nowMs
        val isFront = lensFacing == CameraSelector.LENS_FACING_FRONT
        previewFxExec.execute {
            try {
                val all = IosEffect.values()
                val thumbs = Array<Bitmap?>(all.size) { idx ->
                    LivePreviewFilter.renderPreviewBitmap(frame.data, w, h, rot, isFront, all[idx], PerspectiveConfig.NONE)
                }
                runOnUiThread {
                    thumbs.forEachIndexed { idx, b ->
                        if (b != null) effectThumbViews.getOrNull(idx)?.setImageBitmap(b)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                previewFxBusy = false
            }
        }
    }

    private fun showLiveBadgeBriefly() {
        badgeAnim?.cancel()
        liveBadge.alpha = 1f
        liveBadge.visibility = View.VISIBLE
        liveBadge.animate().alpha(0f).setStartDelay(900).setDuration(250).withEndAction {
            if (!busy) liveBadge.visibility = View.GONE
        }.start()
    }

    private fun openLastPhotoInGallery() {
        val uri = lastSavedUri
        if (uri == null) {
            toast("Belum ada foto yang diambil")
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "image/jpeg")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: Exception) {
            toast("Buka Google Photos untuk melihat hasil")
        }
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(rc, p, r)
        if (rc == 2) {
            if (r.isEmpty() || r[0] != PackageManager.PERMISSION_GRANTED) toast("Izin mikrofon ditolak, video direkam tanpa suara")
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) start()
        else { toast("Izin kamera diperlukan"); finish() }
    }

    private fun updateToggles() {
        val yellow = 0xFFFFD60A.toInt()
        val white = 0xFFFFFFFF.toInt()

        val flashRes = when (flashMode) {
            ImageCapture.FLASH_MODE_AUTO -> R.drawable.ic_flash_auto
            ImageCapture.FLASH_MODE_ON -> R.drawable.ic_flash_on
            else -> R.drawable.ic_flash_off
        }
        btnFlash.setImageResource(flashRes)
        menuIconFlash.setImageResource(flashRes)
        val flashActive = flashMode != ImageCapture.FLASH_MODE_OFF
        if (flashMode == ImageCapture.FLASH_MODE_AUTO) {
            btnFlash.clearColorFilter()
            menuIconFlash.clearColorFilter()
        } else {
            val fColor = if (flashActive) yellow else white
            btnFlash.setColorFilter(fColor)
            menuIconFlash.setColorFilter(fColor)
        }
        menuCircleFlash.setBackgroundResource(if (flashActive) R.drawable.liquid_glass_circle_active else R.drawable.liquid_glass_circle)
        menuTxtFlash.text = when (flashMode) {
            ImageCapture.FLASH_MODE_ON -> "FLASH ON"
            ImageCapture.FLASH_MODE_AUTO -> "FLASH A"
            else -> "FLASH"
        }
        menuTxtFlash.setTextColor(if (flashActive) yellow else white)

        btnLiveTop.setImageResource(if (liveOn) R.drawable.ic_live_ios26 else R.drawable.ic_live_off)
        btnLiveTop.setColorFilter(if (liveOn) yellow else white)
        menuIconLive.setImageResource(if (liveOn && !portraitMode) R.drawable.ic_live_ios26 else R.drawable.ic_live_off)
        menuIconLive.setColorFilter(if (liveOn && !portraitMode) yellow else white)
        menuCircleLive.setBackgroundResource(if (liveOn && !portraitMode) R.drawable.liquid_glass_circle_active else R.drawable.liquid_glass_circle)
        menuTxtLive.text = if (portraitMode) "NO LIVE" else if (liveOn) "LIVE" else "LIVE OFF"
        menuTxtLive.setTextColor(if (liveOn && !portraitMode) yellow else white)

        val aiLabels = arrayOf("AI: AUTO", "AI: NIGHT", "AI: PORTRAIT", "AI: FOOD", "AI: OUTDOOR", "AI: OFF")
        menuTxtAiMode.text = aiLabels[aiModeIndex.coerceIn(0, 5)]
        menuTxtAiMode.setTextColor(if (aiModeIndex == 5) white else yellow)
        menuTxtQrToggle.text = if (qrScanEnabled) "QR: ON" else "QR: OFF"
        menuTxtQrToggle.setTextColor(if (qrScanEnabled) yellow else white)

        val timerActive = timerSeconds > 0
        menuIconTimer.setColorFilter(if (timerActive) yellow else white)
        menuCircleTimer.setBackgroundResource(if (timerActive) R.drawable.liquid_glass_circle_active else R.drawable.liquid_glass_circle)
        menuTxtTimer.text = if (timerActive) "TIMER ${timerSeconds}S" else "TIMER"
        menuTxtTimer.setTextColor(if (timerActive) yellow else white)

        val evChanged = evIndex != 0
        menuCircleExposure.setBackgroundResource(if (evChanged) R.drawable.liquid_glass_circle_active else R.drawable.liquid_glass_circle)
        menuTxtExposure.setTextColor(if (evChanged) yellow else white)

        val fxActive = currentEffect != IosEffect.ORIGINAL
        menuCircleStyles.setBackgroundResource(if (fxActive) R.drawable.liquid_glass_circle_active else R.drawable.liquid_glass_circle)
        menuTxtStyles.text = if (fxActive) currentEffect.title.uppercase(Locale.US) else "STYLES"
        menuTxtStyles.setTextColor(if (fxActive) yellow else white)

        val aspectStr = when (aspectMode) { 1 -> "16:9"; 2 -> "1:1"; else -> "4:3" }
        menuIconAspectTxt.text = aspectStr
        menuCircleAspect.setBackgroundResource(if (aspectMode != 0) R.drawable.liquid_glass_circle_active else R.drawable.liquid_glass_circle)
        menuTxtAspect.text = "ASPECT"

        val perspActive = currentPerspective.isActive
        menuTxtPerspective.text = if (perspActive) {
            "0.5x PERSPECTIVE · WIDE ${(currentPerspective.wide05 * 100).toInt()}%  V ${String.format(Locale.US, "%+d", (currentPerspective.vert * 100).toInt())}"
        } else {
            "0.5x PERSPECTIVE · TAP TO ADJUST"
        }
        menuTxtPerspective.setTextColor(if (perspActive) yellow else white)

        btnMenuDots.setColorFilter(if (menuOpen) yellow else white)
    }

    private fun start() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({ provider = f.get(); bind() }, ContextCompat.getMainExecutor(this))
    }

    private fun findLocked30FpsRange(facing: Int): Range<Int> {
        try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val targetFacing = if (facing == CameraSelector.LENS_FACING_FRONT)
                CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                if (chars.get(CameraCharacteristics.LENS_FACING) == targetFacing) {
                    val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                    if (ranges != null && ranges.isNotEmpty()) {
                        // Prefer exact (30, 30) first so sensor never drops below 30fps in low light
                        val exact30 = ranges.firstOrNull { it.lower == 30 && it.upper == 30 }
                        if (exact30 != null) return exact30
                        // Fallback: range with upper == 30 and highest lower bound
                        val cap30 = ranges.filter { it.upper == 30 }.maxByOrNull { it.lower }
                        if (cap30 != null) return cap30
                    }
                }
            }
        } catch (_: Throwable) {}
        return Range(30, 30)
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bind() {
        val p = provider ?: return
        if (isRecording) return
        p.unbindAll()
        live.reset()
        evIndex = 0
        overlayView.evNorm = 0f
        zoomAnim?.cancel()
        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        if (videoMode && !videoHd60) { bindFhd(p, selector); return }
        val ratio = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        val fpsRange = findLocked30FpsRange(lensFacing)

        val pvBuilder = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
        Camera2Interop.Extender(pvBuilder).setCaptureRequestOption(
            CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange
        )
        val pv = pvBuilder.build().also { it.setSurfaceProvider(preview.surfaceProvider) }
        previewUseCase = pv

        val ic = ImageCapture.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY).build())
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setJpegQuality(98)
            .setFlashMode(flashMode)
            .build()
        imageCapture = ic
        try {
            val anBuilder = ImageAnalysis.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                    .setResolutionStrategy(ResolutionStrategy(Size(720, 540), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            Camera2Interop.Extender(anBuilder).setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange
            )
            val an = anBuilder.build()
            an.setAnalyzer(analysisExec) { img ->
                try {
                    val trayOpen = menuOpen && subPanelMode == 1
                    val nowMs = System.currentTimeMillis()
                    val needAi = nowMs - lastAiScanMs > 750L
                    val needLiveMask = portraitMode && (nowMs - lastPortraitMaskMs > 55L)
                    if ((liveOn && !portraitMode) || trayOpen || needAi || needLiveMask) {
                        live.onFrame(img)
                        val lf = live.latestFrame
                        if (lf != null) {
                            val w = live.width; val h = live.height; val rot = live.rotation
                            val isFront = lensFacing == CameraSelector.LENS_FACING_FRONT
                            if (trayOpen) onRealtimeEffectFrame(lf, w, h, rot)
                            if (needLiveMask && !portraitMaskBusy) {
                                portraitMaskBusy = true
                                lastPortraitMaskMs = nowMs
                                val frameCopy = lf.data
                                previewFxExec.execute {
                                    try {
                                        val mask = PortraitEngine.segmentStreamMask(frameCopy, w, h, rot, isFront)
                                        if (mask != null && portraitMode) {
                                            preview.updatePortraitMask(mask.bytes, mask.width, mask.height)
                                        }
                                    } finally {
                                        portraitMaskBusy = false
                                    }
                                }
                            }
                            if (needAi) {
                                lastAiScanMs = nowMs
                                if (aiModeIndex == 0) {
                                    currentScene = SceneAnalyzer.classifyI420(lf.data, w, h, lf.luma)
                                    preview.aiScene = currentScene
                                    runOnUiThread { updateSceneBadgeUi() }
                                }
                                if (qrScanEnabled && !qrScanBusy) {
                                    qrScanBusy = true
                                    val bytes = lf.data
                                    previewFxExec.execute {
                                        try {
                                            val qr = QrScanner.scanI420(bytes, w, h, rot)
                                            runOnUiThread {
                                                lastQrResult = qr
                                                if (qr != null && qrScanEnabled) {
                                                    qrActionPill.text = qr.label
                                                    qrActionPill.visibility = View.VISIBLE
                                                } else {
                                                    qrActionPill.visibility = View.GONE
                                                }
                                            }
                                        } finally {
                                            qrScanBusy = false
                                        }
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    img.close()
                }
            }
            try {
                camera = p.bindToLifecycle(this, selector, pv, ic, an)
            } catch (e: Exception) {
                p.unbindAll()
                liveOn = false; updateToggles()
                camera = p.bindToLifecycle(this, selector, pv, ic)
            }
            updateZoomUi(1f)
            updateEffectLayerVisibility()
        } catch (e: Exception) { toast("Gagal buka kamera: ${e.message}") }
    }

    private fun cycleFlash() {
        flashMode = when (flashMode) {
            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
            else -> ImageCapture.FLASH_MODE_OFF
        }
        imageCapture?.flashMode = flashMode
        updateToggles()
        savePreferences()
        btnFlash.animate().scaleX(1.18f).scaleY(1.18f).setDuration(90).withEndAction { btnFlash.animate().scaleX(1f).scaleY(1f).setDuration(140).start() }.start()
        btnFlash.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /**
     * Smoothly animates both hardware zoom AND 0.5x Ultra-Wide Perspective Warp simultaneously
     * over 430ms with a decelerating optical curve, just like switching to a physical 0.5x Ultra-Wide lens on iPhone!
     */
    private fun animateLensAndPerspective(targetZoom: Float, targetPersp: PerspectiveConfig, to05x: Boolean) {
        val c = camera ?: return
        val st = c.cameraInfo.zoomState.value ?: return
        val fromZoom = st.zoomRatio
        val clampedTargetZoom = targetZoom.coerceIn(st.minZoomRatio, st.maxZoomRatio)
        val fromPersp = currentPerspective

        zoomAnim?.cancel()
        perspTransitionAnim?.cancel()

        is05xModeActive = to05x

        perspTransitionAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 430
            interpolator = DecelerateInterpolator(1.75f)
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                // 1) Interpolate hardware zoom in log space
                val z = if (abs(clampedTargetZoom - fromZoom) > 0.005f) {
                    exp(ln(fromZoom) + (ln(clampedTargetZoom) - ln(fromZoom)) * t)
                } else clampedTargetZoom
                c.cameraControl.setZoomRatio(z)

                // 2) Interpolate 0.5x Perspective Warp continuously frame-by-frame on GPU
                val interpCfg = PerspectiveConfig.lerp(fromPersp, targetPersp, t)
                currentPerspective = interpCfg
                preview.perspective = interpCfg

                // 3) Sync slider positions & zoom dial UI
                syncSliderValuesOnly(interpCfg)
                updateZoomUi(z)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    currentPerspective = targetPersp
                    syncSliderValuesOnly(targetPersp)
                    updateEffectLayerVisibility()
                    updateZoomUi(clampedTargetZoom)
                    updateToggles()
                    savePreferences()
                }
            })
            start()
        }
    }

    private fun syncSliderValuesOnly(cfg: PerspectiveConfig) {
        seekWide05.progress = (cfg.wide05 * 100f).toInt().coerceIn(0, 100)
        seekVertPersp.progress = (cfg.vert * 100f + 100f).toInt().coerceIn(0, 200)
        seekHorizPersp.progress = (cfg.horiz * 100f + 100f).toInt().coerceIn(0, 200)
        valWide05.text = "${seekWide05.progress}%"
        valVertPersp.text = String.format(Locale.US, "%+d", seekVertPersp.progress - 100)
        valHorizPersp.text = String.format(Locale.US, "%+d", seekHorizPersp.progress - 100)
    }

    // ---------- zoom ----------
    private fun setZoom(ratio: Float) {
        val c = camera ?: return
        val st = c.cameraInfo.zoomState.value ?: return
        val r = ratio.coerceIn(st.minZoomRatio, st.maxZoomRatio)
        c.cameraControl.setZoomRatio(r)
        updateZoomUi(r)
    }

    private fun smoothZoom(target: Float, keep05xActive: Boolean = false) {
        val targetPersp = if (keep05xActive) currentPerspective else PerspectiveConfig.NONE
        animateLensAndPerspective(target, targetPersp, keep05xActive)
    }

    private fun updateZoomUi(r: Float) {
        val yellow = 0xFFFFD60A.toInt()
        val white = 0xFFFFFFFF.toInt()
        val w05Ratio = (currentPerspective.wide05 / 0.65f).coerceIn(0f, 1f)
        val show05Selected = is05xModeActive || currentPerspective.isActive

        // Smoothly display virtual focal ratio (1.0x -> 0.5x) on the .5x button during transition
        val virtual05Val = (1.0f - 0.5f * w05Ratio).coerceIn(0.5f, 1.0f)
        z05Btn.text = if (show05Selected) {
            if (virtual05Val <= 0.55f) ".5x" else String.format(Locale.US, ".%dx", (virtual05Val * 10f).toInt().coerceIn(5, 9))
        } else ".5"
        z05Btn.setTextColor(if (show05Selected) yellow else white)
        z05Btn.setBackgroundResource(if (show05Selected) R.drawable.zoom_active_ios26 else R.drawable.zoom_inactive_ios26)
        val z05Size = if (show05Selected) dp(37f).toInt() else dp(29f).toInt()
        z05Btn.layoutParams = (z05Btn.layoutParams as LinearLayout.LayoutParams).apply { width = z05Size; height = z05Size }

        // Update 1x, 2x, 4x buttons
        val active = if (show05Selected) -1 else (zoomTargets.indices.minByOrNull { abs(zoomTargets[it] - r) } ?: 0)
        zooms.forEachIndexed { i, v ->
            val on = i == active
            v.text = if (on) String.format(Locale.US, "%.1fx", r).replace(".0x", "x") else zoomTargets[i].toInt().toString()
            v.setTextColor(if (on) yellow else white)
            v.setBackgroundResource(if (on) R.drawable.zoom_active_ios26 else R.drawable.zoom_inactive_ios26)
            val sz = if (on) dp(37f).toInt() else dp(29f).toInt()
            v.layoutParams = (v.layoutParams as LinearLayout.LayoutParams).apply { width = sz; height = sz }
        }
    }

    // ---------- iOS focus square + true hardware AE/AF Lock + vertical sun EV slider ----------
    @OptIn(ExperimentalCamera2Interop::class)
    private fun focusAt(x: Float, y: Float, lockAeAf: Boolean = false) {
        val c = camera ?: return
        val clampedX = x.coerceIn(dp(36f), overlayView.width - dp(36f))
        val clampedY = y.coerceIn(dp(36f), overlayView.height - dp(36f))
        val pv = previewUseCase
        val factory = if (pv != null) SurfaceOrientedMeteringPointFactory(preview.width.toFloat(), preview.height.toFloat(), pv)
                      else SurfaceOrientedMeteringPointFactory(1f, 1f)
        val pt = factory.createPoint(clampedX, clampedY)
        val builder = FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB)
        if (lockAeAf) builder.disableAutoCancel() else builder.setAutoCancelDuration(4, TimeUnit.SECONDS)
        c.cameraControl.startFocusAndMetering(builder.build())

        // Lock/Unlock hardware Camera2 AE & AWB so exposure & white balance NEVER drift on movement or light shifts!
        try {
            val cam2Ctrl = Camera2CameraControl.from(c.cameraControl)
            if (lockAeAf) {
                cam2Ctrl.setCaptureRequestOptions(
                    CaptureRequestOptions.Builder()
                        .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
                        .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                        .build()
                )
            } else {
                cam2Ctrl.clearCaptureRequestOptions()
            }
        } catch (_: Throwable) {}

        aeAfLocked = lockAeAf
        updateSceneBadgeUi()

        overlayView.focusX = clampedX
        overlayView.focusY = clampedY
        overlayView.focusVisible = true
        overlayView.focusAlpha = 1f
        focusAnim?.cancel()
        focusAnim = ValueAnimator.ofFloat(1.38f, 1f).apply {
            duration = 210
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                overlayView.focusScale = it.animatedValue as Float
                overlayView.invalidate()
            }
            start()
        }
        updateEvUi(showPill = false)
        evActive = true
        ui.removeCallbacks(hideEv)
        ui.postDelayed(hideEv, 3500)
    }

    private fun updateEvUi(showPill: Boolean) {
        val st = camera?.cameraInfo?.exposureState ?: return
        if (!st.isExposureCompensationSupported) return
        val range = st.exposureCompensationRange
        val maxAbs = maxOf(1, maxOf(abs(range.lower), abs(range.upper))).toFloat()
        overlayView.evNorm = (evIndex / maxAbs).coerceIn(-1f, 1f)
        overlayView.invalidate()
        updateToggles()
        if (showPill && evIndex != 0) {
            val evVal = evIndex * st.exposureCompensationStep.toFloat()
            evLabel.text = String.format(Locale.US, "☀ %+.1f", evVal)
            evLabel.visibility = View.VISIBLE
        } else if (evIndex == 0) {
            evLabel.visibility = View.GONE
        }
    }

    private fun adjustEv(dy: Float) {
        val c = camera ?: return
        val st = c.cameraInfo.exposureState
        if (!st.isExposureCompensationSupported) return
        val range = st.exposureCompensationRange
        val idx = (evBase + (-dy / dp(18f)).toInt()).coerceIn(range.lower, range.upper)
        if (idx != evIndex) {
            evIndex = idx
            c.cameraControl.setExposureCompensationIndex(idx)
            overlayView.focusAlpha = 1f
            updateEvUi(showPill = true)
            ui.removeCallbacks(hideEv)
            ui.postDelayed(hideEv, 3500)
        }
    }

    // ---------- live badge / shutter feedback ----------
    private fun setBadge(on: Boolean) {
        badgeAnim?.cancel()
        if (on) {
            liveBadge.animate().cancel()
            liveBadge.alpha = 1f
            liveBadge.visibility = View.VISIBLE
            badgeAnim = ValueAnimator.ofFloat(1f, 0.45f).apply {
                duration = 420; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
                addUpdateListener { liveBadge.alpha = it.animatedValue as Float }
                start()
            }
        } else liveBadge.visibility = View.GONE
    }

    private fun pressAnim() {
        shutter.animate().scaleX(0.88f).scaleY(0.88f).setDuration(65).withEndAction {
            shutter.animate().scaleX(1f).scaleY(1f).setDuration(200).setInterpolator(OvershootInterpolator(2.5f)).start()
        }.start()
    }

    private fun flashScreen() {
        flashOverlay.animate().cancel()
        flashOverlay.alpha = 0.72f
        flashOverlay.animate().alpha(0f).setDuration(220).start()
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

    private fun onShutterClicked() {
        if (videoMode) { onVideoShutterClicked(); return }
        if (busy) return
        if (menuOpen) closeIos26Menu()
        if (timerSeconds > 0) {
            busy = true
            runCountdownAndTakePhoto(timerSeconds)
        } else {
            takePhotoImmediate()
        }
    }

    private fun runCountdownAndTakePhoto(rem: Int) {
        if (rem <= 0) {
            timerCountdownTxt.visibility = View.GONE
            busy = false
            takePhotoImmediate()
            return
        }
        timerCountdownTxt.text = rem.toString()
        timerCountdownTxt.visibility = View.VISIBLE
        timerCountdownTxt.scaleX = 1.4f
        timerCountdownTxt.scaleY = 1.4f
        timerCountdownTxt.alpha = 1f
        timerCountdownTxt.animate().scaleX(1f).scaleY(1f).alpha(0.35f).setDuration(850).start()
        shutter.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        ui.postDelayed({ runCountdownAndTakePhoto(rem - 1) }, 1000)
    }

    private fun takePhotoImmediate() {
        val ic = imageCapture ?: return
        val cam = camera ?: return
        if (busy) return
        busy = true
        pressAnim()
        shutter.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val useLive = liveOn && !portraitMode
        val useIphoneFlashSequence = useLive &&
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

    private fun runIphoneFlashLiveCapture(ic: ImageCapture, cam: Camera) {
        shutter.alpha = 0.5f
        setBadge(true)
        ic.flashMode = ImageCapture.FLASH_MODE_OFF
        cam.cameraControl.enableTorch(true)

        val shot = Shot(true)
        ui.postDelayed({
            val ok = live.begin(postNs = 1_650_000_000L, fromStartOnly = true) { frames, off ->
                synchronized(shot) { shot.frames = frames; shot.offUs = off; shot.w = live.width; shot.h = live.height; shot.rot = live.rotation }
                runOnUiThread { endBusy(true) }
                finishShot(shot)
            }
            if (!ok) { endBusy(true); return@postDelayed }

            val pv = previewUseCase
            val factory = if (pv != null) SurfaceOrientedMeteringPointFactory(preview.width.toFloat(), preview.height.toFloat(), pv)
                          else SurfaceOrientedMeteringPointFactory(1f, 1f)
            val centerPt = factory.createPoint(preview.width / 2f, preview.height / 2f)
            cam.cameraControl.startFocusAndMetering(
                FocusMeteringAction.Builder(centerPt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                    .setAutoCancelDuration(4, TimeUnit.SECONDS).build()
            )

            ui.postDelayed({
                cam.cameraControl.enableTorch(false)
                ui.postDelayed({
                    cam.cameraControl.enableTorch(true)
                    val popMoment = System.nanoTime() + 60_000_000L
                    var torchTurnedOff = false
                    fun turnOffMainFlashAndAnchorPostWindow() {
                        if (!torchTurnedOff) {
                            torchTurnedOff = true
                            cam.cameraControl.enableTorch(false)
                            live.markPhoto(System.nanoTime(), strobePeakTs = popMoment)
                        }
                    }
                    ui.postDelayed({
                        ic.takePicture(procExec, object : ImageCapture.OnImageCapturedCallback() {
                            override fun onCaptureSuccess(image: ImageProxy) {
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
        val shot = Shot(liveOn && !portraitMode)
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
        val chosenEffect = currentEffect
        val chosenPersp = currentPerspective
        val chosenHeic24 = isHeicLabel
        val chosenAspect = aspectMode
        val chosenScene = currentScene
        val chosenPortrait = portraitMode
        val chosenFStop = portraitFStop
        val chosenToneOff = styleToneOffset
        val chosenWarmOff = styleWarmOffset
        val isFront = lensFacing == CameraSelector.LENS_FACING_FRONT
        procExec.execute {
            val temps = ArrayList<File>()
            try {
                temps.add(photo)
                var mp4Bytes: ByteArray? = null
                var mappedOffUs = 0L
                val frames = shot.frames?.toMutableList()
                shot.frames = null
                if (shot.withLive && frames != null && frames.size >= 6) {
                    val mp4 = File(cacheDir, "live_${System.nanoTime()}.mp4"); temps.add(mp4)
                    mappedOffUs = LiveEncoder.encode(
                        frames, shot.w, shot.h, shot.rot, mp4,
                        chosenEffect, shot.offUs, isFront, chosenPersp,
                        chosenToneOff, chosenWarmOff
                    )
                    frames.clear()
                    if (mappedOffUs >= 0L && mp4.exists()) {
                        mp4Bytes = mp4.readBytes()
                    }
                }

                var jpegFile = photo
                val toned = File(cacheDir, "tone_${System.nanoTime()}.jpg"); temps.add(toned)
                if (Tone.apply(photo, toned, chosenEffect, chosenPersp, chosenHeic24, chosenAspect, chosenScene, chosenPortrait, chosenFStop, chosenToneOff, chosenWarmOff)) jpegFile = toned
                var jpeg = jpegFile.readBytes()
                var isLive = false
                if (mp4Bytes != null) {
                    jpeg = MotionPhoto.build(jpeg, mp4Bytes, mappedOffUs)
                    isLive = true
                }
                val uri = save(jpeg, isLive)
                runOnUiThread {
                    if (uri != null) {
                        lastSavedUri = uri
                        showThumb(uri)
                    } else toast("Gagal menyimpan")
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


    private fun expandZoomDial() {
        val z = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
        val maxZ = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 8f
        zoomDial.maxZoom = maxZ.coerceAtLeast(2f)
        zoomDial.zoomRatio = z
        if (zoomDial.visibility != View.VISIBLE) {
            findViewById<View>(R.id.zoomRow).animate().alpha(0f).scaleX(0.85f).setDuration(140).withEndAction {
                findViewById<View>(R.id.zoomRow).visibility = View.INVISIBLE
            }.start()
            zoomDial.visibility = View.VISIBLE
            zoomDial.alpha = 0f
            zoomDial.scaleX = 0.88f
            zoomDial.animate().alpha(1f).scaleX(1f).setDuration(200).setInterpolator(OvershootInterpolator(1.2f)).start()
        }
        ui.removeCallbacks(hideZoomDial)
        ui.postDelayed(hideZoomDial, 2200)
    }

    private fun collapseZoomDial() {
        if (zoomDial.visibility != View.VISIBLE) return
        zoomDial.animate().alpha(0f).scaleX(0.88f).setDuration(160).withEndAction {
            zoomDial.visibility = View.GONE
            val zr = findViewById<View>(R.id.zoomRow)
            zr.visibility = View.VISIBLE
            zr.alpha = 0f
            zr.scaleX = 0.88f
            zr.animate().alpha(1f).scaleX(1f).setDuration(180).setInterpolator(DecelerateInterpolator()).start()
        }.start()
    }

    private fun applyManualAiScene() {
        currentScene = when (aiModeIndex) {
            1 -> AiScene.NIGHT
            2 -> AiScene.PORTRAIT
            3 -> AiScene.FOOD
            4 -> AiScene.SKY_OUTDOOR
            else -> AiScene.AUTO
        }
        preview.aiScene = currentScene
        updateSceneBadgeUi()
    }

    private fun setPortraitMode(portrait: Boolean) {
        if (busy || portrait == portraitMode) return
        portraitMode = portrait
        if (!portrait) preview.clearPortraitMask()
        updatePortraitUi(animate = true)
        updateToggles()
        updateEffectLayerVisibility()
        savePreferences()
    }

    private fun updatePortraitUi(animate: Boolean = false) {
        val yellow = 0xFFFFD60A.toInt(); val white = 0xE6FFFFFF.toInt()
        tabPhoto.setTextColor(if (portraitMode) white else yellow)
        tabPortrait.setTextColor(if (portraitMode) yellow else white)

        // Slide modeTrack so the active tab sits dead-center inside the fixed liquid_mode_active_pill!
        val targetTx = if (portraitMode) dp(47f) else -dp(47f)
        if (animate) {
            modeTrack.animate().translationX(targetTx).setDuration(240).setInterpolator(OvershootInterpolator(1.05f)).start()
        } else {
            modeTrack.translationX = targetTx
        }

        // Remove Live Photo button in Portrait Mode just like iPhone
        btnLiveTop.visibility = if (portraitMode) View.GONE else View.VISIBLE
        fStopBadge.visibility = if (portraitMode) View.VISIBLE else View.GONE
        fStopBadge.text = String.format(Locale.US, "f/%.1f", portraitFStop)
        preview.portraitActive = portraitMode
        preview.portraitFStop = portraitFStop
    }

    private fun updateSceneBadgeUi() {
        if (aeAfLocked) {
            sceneBadge.text = "🔒 AE/AF LOCK"
            sceneBadge.visibility = View.VISIBLE
            return
        }
        if (aiModeIndex == 5) {
            sceneBadge.visibility = View.GONE
            return
        }
        val b = currentScene.badge
        if (b != null) {
            sceneBadge.text = b
            sceneBadge.visibility = View.VISIBLE
        } else {
            sceneBadge.visibility = View.GONE
        }
    }

    // ================= VIDEO MODE =================
    private fun hasAudioPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun setVideoMode(video: Boolean) {
        if (isRecording || busy || video == videoMode) return
        videoMode = video
        if (video && !hasAudioPermission()) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
        val yellow = 0xFFFFD60A.toInt(); val white = 0xE6FFFFFF.toInt()
        tabPhoto.setTextColor(if (video) white else yellow)
        tabPhoto.setBackgroundResource(if (video) 0 else R.drawable.liquid_mode_active_pill)
        shutter.setImageResource(if (video) R.drawable.shutter_video_ios26 else R.drawable.shutter_ios26)
        updateFormatPillText()
        updateEffectLayerVisibility()
        bind()
    }

    private fun bindFhd(p: ProcessCameraProvider, selector: CameraSelector) {
        val ratio = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        val pv = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
            .build().also { it.setSurfaceProvider(preview.surfaceProvider) }
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.fromOrderedList(
                listOf(Quality.FHD, Quality.HD, Quality.SD),
                FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
            .setTargetVideoEncodingBitRate(24_000_000)
            .build()
        val vc = VideoCapture.withOutput(recorder)
        videoCapture = vc
        imageCapture = null
        try {
            camera = p.bindToLifecycle(this, selector, pv, vc)
            updateZoomUi(1f)
        } catch (e: Exception) {
            toast("FHD tidak didukung, pindah ke HD · 60")
            videoHd60 = true
            updateFormatPillText()
            bind()
        }
    }

    private fun onVideoShutterClicked() {
        if (isRecording) stopRecording() else startRecording()
    }

    private fun startRecording() {
        val cam = camera ?: return
        if (videoHd60) {
            val fw = live.width; val fh = live.height
            if (fw <= 0 || fh <= 0) { toast("Kamera belum siap, coba lagi"); return }
            val out = File(cacheDir, "vid_${System.nanoTime()}.mp4")
            val eng = IosVideoEngine(
                fw, fh, live.rotation, lensFacing == CameraSelector.LENS_FACING_FRONT,
                currentEffect, { currentPerspective }, hasAudioPermission(), out
            )
            if (!eng.start()) { toast("Gagal mulai rekam"); return }
            videoOutFile = out
            lastFedFrameTs = 0L
            videoEngine = eng
        } else {
            val vc = videoCapture ?: return
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "VID_$ts")
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.RELATIVE_PATH, "DCIM/VivoCam")
            }
            val opts = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                .setContentValues(cv).build()
            var pending = vc.output.prepareRecording(this, opts)
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                pending = pending.withAudioEnabled()
            }
            activeRecording = pending.start(ContextCompat.getMainExecutor(this)) { ev ->
                if (ev is VideoRecordEvent.Finalize) {
                    activeRecording = null
                    if (!ev.hasError()) {
                        lastSavedUri = ev.outputResults.outputUri
                        showThumb(ev.outputResults.outputUri)
                    } else toast("Rekam gagal (kode ${ev.error})")
                }
            }
        }
        isRecording = true
        if (flashMode == ImageCapture.FLASH_MODE_ON && cam.cameraInfo.hasFlashUnit()) cam.cameraControl.enableTorch(true)
        recStartMs = System.currentTimeMillis()
        recTimerPill.text = "00:00"
        recTimerPill.visibility = View.VISIBLE
        ui.post(recTick)
        shutter.setImageResource(R.drawable.shutter_video_recording_ios26)
        shutter.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun stopRecording() {
        if (!isRecording) return
        isRecording = false
        ui.removeCallbacks(recTick)
        recTimerPill.visibility = View.GONE
        shutter.setImageResource(R.drawable.shutter_video_ios26)
        shutter.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        camera?.cameraControl?.enableTorch(false)
        val eng = videoEngine
        if (eng != null) {
            videoEngine = null
            val out = videoOutFile
            toast("Menyimpan video...")
            procExec.execute {
                val ok = try { eng.stop() } catch (_: Throwable) { false }
                var uri: Uri? = null
                if (ok && out != null) uri = saveVideoFile(out)
                out?.delete()
                runOnUiThread {
                    if (uri != null) { lastSavedUri = uri; showThumb(uri) } else toast("Gagal menyimpan video")
                }
            }
        } else {
            activeRecording?.stop()
        }
    }

    private fun saveVideoFile(src: File): Uri? {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "VID_${ts}_60.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) { put(MediaStore.Video.Media.RELATIVE_PATH, "DCIM/VivoCam"); put(MediaStore.Video.Media.IS_PENDING, 1) }
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        contentResolver.openOutputStream(uri)?.use { os -> src.inputStream().use { it.copyTo(os) } } ?: return null
        if (Build.VERSION.SDK_INT >= 29) {
            val u = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            contentResolver.update(uri, u, null, null)
        }
        return uri
    }

    private fun showThumb(uri: Uri) {
        try {
            if (Build.VERSION.SDK_INT >= 29) thumb.setImageBitmap(contentResolver.loadThumbnail(uri, Size(200, 200), null))
            else thumb.setImageURI(uri)
            val c = findViewById<View>(R.id.thumbContainer)
            c.scaleX = 0.7f; c.scaleY = 0.7f
            c.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(2f)).start()
        } catch (_: Exception) {}
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
