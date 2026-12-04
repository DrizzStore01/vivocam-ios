package com.vivocam.ios

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.AttributeSet
import android.view.Surface
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Hardware-accelerated OpenGL ES 2.0 Camera Viewfinder.
 *
 * Renders the full-resolution CameraX Preview SurfaceTexture directly on the GPU
 * (PowerVR GE8320 on Vivo Y15s) with:
 *  - Real-time iPhone Photographic Styles + 2D Pad (Tone & Warmth) + AI Scene tuning
 *  - Real-time 0.5x Ultra-Wide Rational Projection & 2D Keystone Perspective Warp
 *  - Real-time Live Portrait Bokeh (9-tap circular optical blur driven by ML Kit mask texture)
 */
class CameraGlPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs), GLSurfaceView.Renderer {

    @Volatile var effect: IosEffect = IosEffect.STANDARD
        set(value) { field = value; requestRender() }

    @Volatile var perspective: PerspectiveConfig = PerspectiveConfig.NONE
        set(value) { field = value; requestRender() }

    @Volatile var styleToneOffset: Float = 0f
        set(value) { field = value; requestRender() }

    @Volatile var styleWarmOffset: Float = 0f
        set(value) { field = value; requestRender() }

    @Volatile var aiScene: AiScene = AiScene.AUTO
        set(value) { field = value; requestRender() }

    @Volatile var portraitActive: Boolean = false
        set(value) { field = value; requestRender() }

    @Volatile var portraitFStop: Float = 2.8f
        set(value) { field = value; requestRender() }

    private val maskLock = Object()
    private var pendingMaskBytes: ByteBuffer? = null
    private var pendingMaskW = 0
    private var pendingMaskH = 0
    private var hasValidMask = false

    fun updatePortraitMask(bytes: ByteArray, w: Int, h: Int) {
        val buf = ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { position(0) }
        synchronized(maskLock) {
            pendingMaskBytes = buf
            pendingMaskW = w
            pendingMaskH = h
        }
        requestRender()
    }

    fun clearPortraitMask() {
        synchronized(maskLock) {
            pendingMaskBytes = null
            hasValidMask = false
        }
        requestRender()
    }

    private val glExecutor = Executor { runnable -> queueEvent(runnable) }

    val surfaceProvider: Preview.SurfaceProvider = Preview.SurfaceProvider { request ->
        queueEvent {
            attachSurfaceRequest(request)
        }
    }

    private var glReady = false
    private var program = 0
    private var oesTexId = 0
    private var maskTexId = 0
    private var activeSurfaceTexture: SurfaceTexture? = null
    private var activeSurface: Surface? = null
    private var frameAvailable = false

    private var camBufW = 960
    private var camBufH = 720
    private var sensorRotation = 90
    private var viewW = 1
    private var viewH = 1

    private val texMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

    // Shader attribute & uniform locations
    private var aPosLoc = 0
    private var uTextureLoc = 0
    private var uMaskTexLoc = 0
    private var uTexMatrixLoc = 0
    private var uCropScaleLoc = 0
    private var uPerspActiveLoc = 0
    private var uWide05Loc = 0
    private var uKvLoc = 0
    private var uKhLoc = 0
    private var uPortraitBlurLoc = 0
    private var uOriginalLoc = 0
    private var uMonoLoc = 0
    private var uMidGammaLoc = 0
    private var uContrastLoc = 0
    private var uShadowLiftLoc = 0
    private var uSatLoc = 0
    private var uSatSkinLoc = 0
    private var uShiftCbLoc = 0
    private var uShiftCrLoc = 0

    private val quadBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .put(floatArrayOf(
            -1f, -1f,
             1f, -1f,
            -1f,  1f,
             1f,  1f
        )).apply { position(0) }

    init {
        setEGLContextClientVersion(2)
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        aPosLoc = GLES20.glGetAttribLocation(program, "aPos")
        uTextureLoc = GLES20.glGetUniformLocation(program, "uTexture")
        uMaskTexLoc = GLES20.glGetUniformLocation(program, "uMaskTex")
        uTexMatrixLoc = GLES20.glGetUniformLocation(program, "uTexMatrix")
        uCropScaleLoc = GLES20.glGetUniformLocation(program, "uCropScale")
        uPerspActiveLoc = GLES20.glGetUniformLocation(program, "uPerspActive")
        uWide05Loc = GLES20.glGetUniformLocation(program, "uWide05")
        uKvLoc = GLES20.glGetUniformLocation(program, "uKv")
        uKhLoc = GLES20.glGetUniformLocation(program, "uKh")
        uPortraitBlurLoc = GLES20.glGetUniformLocation(program, "uPortraitBlur")
        uOriginalLoc = GLES20.glGetUniformLocation(program, "uOriginal")
        uMonoLoc = GLES20.glGetUniformLocation(program, "uMono")
        uMidGammaLoc = GLES20.glGetUniformLocation(program, "uMidGamma")
        uContrastLoc = GLES20.glGetUniformLocation(program, "uContrast")
        uShadowLiftLoc = GLES20.glGetUniformLocation(program, "uShadowLift")
        uSatLoc = GLES20.glGetUniformLocation(program, "uSat")
        uSatSkinLoc = GLES20.glGetUniformLocation(program, "uSatSkin")
        uShiftCbLoc = GLES20.glGetUniformLocation(program, "uShiftCb")
        uShiftCrLoc = GLES20.glGetUniformLocation(program, "uShiftCr")

        val tex = IntArray(2)
        GLES20.glGenTextures(2, tex, 0)
        oesTexId = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        maskTexId = tex[1]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        glReady = true
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, viewW, viewH)
        requestRender()
    }

    private fun attachSurfaceRequest(request: SurfaceRequest) {
        if (!glReady) {
            post { queueEvent { attachSurfaceRequest(request) } }
            return
        }
        val res = request.resolution
        camBufW = res.width
        camBufH = res.height
        request.setTransformationInfoListener(glExecutor) { info ->
            sensorRotation = info.rotationDegrees
            requestRender()
        }

        val st = SurfaceTexture(oesTexId)
        st.setDefaultBufferSize(res.width, res.height)
        st.setOnFrameAvailableListener {
            queueEvent {
                if (activeSurfaceTexture === st) {
                    frameAvailable = true
                    requestRender()
                }
            }
        }
        val surf = Surface(st)
        activeSurfaceTexture = st
        activeSurface = surf
        frameAvailable = false

        request.provideSurface(surf, glExecutor) {
            if (activeSurface === surf) activeSurface = null
            if (activeSurfaceTexture === st) activeSurfaceTexture = null
            try { surf.release() } catch (_: Throwable) {}
            try { st.release() } catch (_: Throwable) {}
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val st = activeSurfaceTexture ?: return
        if (frameAvailable) {
            try {
                st.updateTexImage()
                st.getTransformMatrix(texMatrix)
            } catch (_: Throwable) {}
            frameAvailable = false
        }

        // Upload latest ML Kit portrait segmentation mask if available
        var maskBuf: ByteBuffer? = null
        var mw = 0; var mh = 0
        synchronized(maskLock) {
            if (pendingMaskBytes != null) {
                maskBuf = pendingMaskBytes
                mw = pendingMaskW
                mh = pendingMaskH
                pendingMaskBytes = null
                hasValidMask = true
            }
        }
        if (maskBuf != null && mw > 0 && mh > 0) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId)
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, mw, mh, 0, GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, maskBuf)
        }

        GLES20.glUseProgram(program)

        val rotated = (sensorRotation % 180) != 0
        val portraitCamW = if (rotated) camBufH else camBufW
        val portraitCamH = if (rotated) camBufW else camBufH
        val camAspect = portraitCamW.toFloat() / portraitCamH.coerceAtLeast(1).toFloat()
        val viewAspect = viewW.toFloat() / viewH.coerceAtLeast(1).toFloat()
        val cropX = if (viewAspect < camAspect) viewAspect / camAspect else 1f
        val cropY = if (viewAspect > camAspect) camAspect / viewAspect else 1f

        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)
        GLES20.glUniform2f(uCropScaleLoc, cropX, cropY)

        val p = perspective
        GLES20.glUniform1f(uPerspActiveLoc, if (p.isActive) 1f else 0f)
        GLES20.glUniform1f(uWide05Loc, p.wide05.coerceIn(0f, 1f))
        GLES20.glUniform1f(uKvLoc, p.vert.coerceIn(-1f, 1f) * 0.30f)
        GLES20.glUniform1f(uKhLoc, p.horiz.coerceIn(-1f, 1f) * 0.30f)

        // Live Portrait Bokeh strength based on f-stop
        val blurRadiusUv = if (portraitActive && hasValidMask) {
            val factor = ((11f - portraitFStop.coerceIn(1.4f, 16f)) / 9.6f).coerceIn(0.10f, 1.0f)
            0.004f + factor * 0.016f
        } else 0f
        GLES20.glUniform1f(uPortraitBlurLoc, blurRadiusUv)

        val fx = effect
        val sc = aiScene
        val toneOff = styleToneOffset.coerceIn(-1f, 1f)
        val warmOff = styleWarmOffset.coerceIn(-1f, 1f)
        val effGamma = (fx.midGamma - toneOff * 0.16f).coerceIn(0.68f, 1.35f)
        val effContrast = (fx.contrast - toneOff * 0.18f).coerceIn(0f, 0.90f)
        val effShadowLift = (fx.shadowLift + sc.extraShadowLift + (if (toneOff > 0f) toneOff * 0.025f else 0f)).coerceIn(0f, 0.12f)
        val isOrig = fx == IosEffect.ORIGINAL && kotlin.math.abs(toneOff) < 0.02f && kotlin.math.abs(warmOff) < 0.02f && !sc.isNight

        GLES20.glUniform1f(uOriginalLoc, if (isOrig) 1f else 0f)
        GLES20.glUniform1f(uMonoLoc, if (fx.mono) 1f else 0f)
        GLES20.glUniform1f(uMidGammaLoc, effGamma)
        GLES20.glUniform1f(uContrastLoc, effContrast)
        GLES20.glUniform1f(uShadowLiftLoc, effShadowLift)
        GLES20.glUniform1f(uSatLoc, (fx.sat * sc.extraSat).coerceIn(0f, 2f))
        GLES20.glUniform1f(uSatSkinLoc, fx.satSkin)
        GLES20.glUniform1f(uShiftCbLoc, (fx.shiftCb - warmOff * 12f) / 255f)
        GLES20.glUniform1f(uShiftCrLoc, (fx.shiftCr + sc.extraWarmCr + warmOff * 11f) / 255f)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glUniform1i(uTextureLoc, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId)
        GLES20.glUniform1i(uMaskTexLoc, 1)

        quadBuffer.position(0)
        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, quadBuffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPosLoc)
    }

    private fun buildProgram(vs: String, fs: String): Int {
        val vShader = compileShader(GLES20.GL_VERTEX_SHADER, vs)
        val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fs)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vShader)
        GLES20.glAttachShader(prog, fShader)
        GLES20.glLinkProgram(prog)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        return shader
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec2 aPos;
            varying vec2 vPortraitPos;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vPortraitPos = vec2(aPos.x, -aPos.y);
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;

            uniform samplerExternalOES uTexture;
            uniform sampler2D uMaskTex;
            uniform mat4 uTexMatrix;
            uniform vec2 uCropScale;

            uniform float uPerspActive;
            uniform float uWide05;
            uniform float uKv;
            uniform float uKh;
            uniform float uPortraitBlur;

            uniform float uOriginal;
            uniform float uMono;
            uniform float uMidGamma;
            uniform float uContrast;
            uniform float uShadowLift;
            uniform float uSat;
            uniform float uSatSkin;
            uniform float uShiftCb;
            uniform float uShiftCr;

            varying vec2 vPortraitPos;

            void main() {
                float x = clamp(vPortraitPos.x, -1.0, 1.0);
                float y = clamp(vPortraitPos.y, -1.0, 1.0);

                if (uPerspActive > 0.5) {
                    if (uWide05 > 0.005) {
                        float ax = uWide05 * 0.40;
                        float ay = uWide05 * 0.44;
                        float cross = 1.0 + uWide05 * 0.10 * (1.0 - x * x) * (1.0 - y * y);
                        x = clamp(((x * (1.0 + ax)) / (1.0 + ax * x * x)) * cross, -1.0, 1.0);
                        y = clamp(((y * (1.0 + ay)) / (1.0 + ay * y * y)) * cross, -1.0, 1.0);
                    }
                    if (abs(uKv) > 0.0001 || abs(uKh) > 0.0001) {
                        float yW = clamp(y - uKv * (1.0 - y * y), -1.0, 1.0);
                        float xW = clamp(x - uKh * (1.0 - x * x), -1.0, 1.0);
                        float kX = xW * (1.0 - uKv * y * 0.42 * (1.0 - 0.35 * xW * xW));
                        float kY = yW * (1.0 - uKh * x * 0.42 * (1.0 - 0.35 * yW * yW));
                        x = clamp(kX, -1.0, 1.0);
                        y = clamp(kY, -1.0, 1.0);
                    }
                }

                // Portrait UV (0..1, v=1 top, v=0 bottom)
                vec2 uvBase = vec2(x * 0.5 + 0.5, 0.5 - y * 0.5);
                vec2 uv = (uvBase - 0.5) * uCropScale + 0.5;
                vec2 texCoord = (uTexMatrix * vec4(uv, 0.0, 1.0)).xy;

                vec4 sampleColor = texture2D(uTexture, texCoord);

                // Live GPU Portrait Bokeh (9-tap circular disk blur on background pixels)
                if (uPortraitBlur > 0.0005) {
                    vec2 maskUv = vec2(uv.x, 1.0 - uv.y);
                    float fgAlpha = texture2D(uMaskTex, maskUv).r;
                    if (fgAlpha < 0.94) {
                        float r = uPortraitBlur * (1.0 - fgAlpha);
                        vec3 blurSum = sampleColor.rgb;
                        blurSum += texture2D(uTexture, (uTexMatrix * vec4(clamp(uv + vec2( r,  0.0), 0.0, 1.0), 0.0, 1.0)).xy).rgb;
                        blurSum += texture2D(uTexture, (uTexMatrix * vec4(clamp(uv + vec2(-r,  0.0), 0.0, 1.0), 0.0, 1.0)).xy).rgb;
                        blurSum += texture2D(uTexture, (uTexMatrix * vec4(clamp(uv + vec2(0.0,  r), 0.0, 1.0), 0.0, 1.0)).xy).rgb;
                        blurSum += texture2D(uTexture, (uTexMatrix * vec4(clamp(uv + vec2(0.0, -r), 0.0, 1.0), 0.0, 1.0)).xy).rgb;
                        float d = r * 0.707;
                        blurSum += texture2D(uTexture, (uTexMatrix * vec4(clamp(uv + vec2( d,  d), 0.0, 1.0), 0.0, 1.0)).xy).rgb;
                        blurSum += texture2D(uTexture, (uTexMatrix * vec4(clamp(uv + vec2(-d,  d), 0.0, 1.0), 0.0, 1.0)).xy).rgb;
                        blurSum += texture2D(uTexture, (uTexMatrix * vec4(clamp(uv + vec2( d, -d), 0.0, 1.0), 0.0, 1.0)).xy).rgb;
                        blurSum += texture2D(uTexture, (uTexMatrix * vec4(clamp(uv + vec2(-d, -d), 0.0, 1.0), 0.0, 1.0)).xy).rgb;
                        sampleColor.rgb = mix(blurSum / 9.0, sampleColor.rgb, fgAlpha);
                    }
                }

                if (uOriginal > 0.5) {
                    gl_FragColor = sampleColor;
                    return;
                }

                vec3 c = sampleColor.rgb;
                float lum = dot(c, vec3(0.299, 0.587, 0.114));
                float cb = -0.168736 * c.r - 0.331264 * c.g + 0.5 * c.b;
                float cr = 0.5 * c.r - 0.418688 * c.g - 0.081312 * c.b;

                float a = pow(max(lum, 0.0001), uMidGamma);
                float s = a * a * (3.0 - 2.0 * a);
                float b = a + uContrast * (s - a);
                float yOut = clamp(uShadowLift + b * (1.0 - uShadowLift), 0.0, 1.0);

                if (uMono > 0.5) {
                    gl_FragColor = vec4(yOut, yOut, yOut, 1.0);
                    return;
                }

                float isSkin = step(-0.207, cb) * step(cb, 0.0) * step(0.017, cr) * step(cr, 0.19);
                float sQ = mix(uSat, uSatSkin, isSkin);
                float du = cb * sQ + uShiftCb;
                float dv = cr * sQ + uShiftCr;

                float r = clamp(yOut + 1.402 * dv, 0.0, 1.0);
                float g = clamp(yOut - 0.344136 * du - 0.714136 * dv, 0.0, 1.0);
                float bl = clamp(yOut + 1.772 * du, 0.0, 1.0);
                gl_FragColor = vec4(r, g, bl, 1.0);
            }
        """
    }
}
