// Copyright © 2026 za7ef
// 2.8 video calls (iOS CameraSource): Camera2 front/back → an OpenGL pass that turns the sensor image upright
// (portrait 720×1280, unmirrored, like iOS) into the H.264 encoder's input surface, plus the local preview
// (mirrored for the front camera, center-cropped to the view). Framework APIs only (Camera2, EGL14, GLES20).
package io.github.za7ef.projectm.core

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.opengl.*
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor

class CameraSource(private val ctx: Context, private val encoderSurface: Surface,
                   private val outW: Int, private val outH: Int, private val FPS: Int, private val onFailed: (String) -> Unit) {
    companion object {
        private const val VS = """
            attribute vec4 aPos;
            uniform mat4 uTex;
            varying vec2 vTex;
            void main() { gl_Position = aPos; vTex = (uTex * vec4((aPos.xy + 1.0) * 0.5, 0.0, 1.0)).xy; }
        """
        private const val FS = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES sTex;
            void main() { gl_FragColor = texture2D(sTex, vTex); }
        """
    }

    private val thread = HandlerThread("pm.camera").apply { start() }
    private val h = Handler(thread.looper)
    private val exec = Executor { r -> h.post(r) }

    private var dpy = EGL14.EGL_NO_DISPLAY
    private var eglCtx = EGL14.EGL_NO_CONTEXT
    private var eglCfg: EGLConfig? = null
    private var encSurf = EGL14.EGL_NO_SURFACE
    private var pbuf = EGL14.EGL_NO_SURFACE
    private var prevSurf = EGL14.EGL_NO_SURFACE
    private var prevW = 0; private var prevH = 0
    private var prog = 0; private var tex = 0; private var aPos = 0; private var uTex = 0
    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    private var st: SurfaceTexture? = null
    private var camSurface: Surface? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var sensor = 90
    private var front = true
    private var open = false
    /** frames reach the encoder only once the call is connected (the caller previews while it rings) */
    @Volatile var live = false
    private var lastSent = 0L
    private val stM = FloatArray(16)
    private var srcW = 1280; private var srcH = 720
    private var frameNo = 0L
    /** degrees the screen is turned away from its natural orientation, signed by lens facing (front +, back −) */
    @Volatile private var extraRotation = 0

    private fun displayDelta(): Int {
        val rot = runCatching { ctx.display?.rotation }.getOrNull()
            ?: runCatching { ctx.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY).rotation }.getOrNull() ?: 0
        val deg = when (rot) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }
        return if (front) (360 - deg) % 360 else deg
    }

    fun start(front: Boolean) = h.post {
        this.front = front
        try { setupGl() } catch (e: Exception) { onFailed("GL ${e.message ?: ""}"); return@post }
        try { openCamera() } catch (e: Exception) { onFailed("open ${e.javaClass.simpleName} ${e.message ?: ""}") }
    }

    fun switch(front: Boolean) = h.post {
        if (this.front == front) return@post
        this.front = front
        closeCamera(); runCatching { openCamera() }.onFailure { onFailed("switch ${it.message ?: ""}") }
    }

    /** Local preview surface (null removes it). */
    fun setPreview(s: Surface?, w: Int, hh: Int) = h.post { attachPreview(s, w, hh) }

    private var wantPreview: Triple<Surface, Int, Int>? = null

    private fun attachPreview(s: Surface?, w: Int, hh: Int) {
        wantPreview = s?.let { Triple(it, w, hh) }
        if (prevSurf != EGL14.EGL_NO_SURFACE) { EGL14.eglDestroySurface(dpy, prevSurf); prevSurf = EGL14.EGL_NO_SURFACE }
        if (s != null && s.isValid && dpy != EGL14.EGL_NO_DISPLAY) {
            prevSurf = runCatching { EGL14.eglCreateWindowSurface(dpy, eglCfg, s, intArrayOf(EGL14.EGL_NONE), 0) }.getOrNull() ?: EGL14.EGL_NO_SURFACE
            prevW = w; prevH = hh
        }
    }

    fun stop() {
        h.post {
            closeCamera()
            runCatching { st?.release() }; st = null
            runCatching { camSurface?.release() }; camSurface = null
            if (dpy != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                listOf(prevSurf, encSurf, pbuf).forEach { if (it != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, it) }
                EGL14.eglDestroyContext(dpy, eglCtx)
                EGL14.eglTerminate(dpy)
            }
            dpy = EGL14.EGL_NO_DISPLAY
            thread.quitSafely()
        }
    }

    // MARK: GL

    private fun setupGl() {
        if (dpy != EGL14.EGL_NO_DISPLAY) return
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2); EGL14.eglInitialize(dpy, v, 0, v, 1)
        val attrs = intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
        val cfgs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, attrs, 0, cfgs, 0, 1, n, 0)
        eglCfg = cfgs[0] ?: throw IllegalStateException("egl config")
        eglCtx = EGL14.eglCreateContext(dpy, eglCfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        encSurf = EGL14.eglCreateWindowSurface(dpy, eglCfg, encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
        pbuf = EGL14.eglCreatePbufferSurface(dpy, eglCfg, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(dpy, pbuf, pbuf, eglCtx)
        prog = program(VS, FS)
        aPos = GLES20.glGetAttribLocation(prog, "aPos"); uTex = GLES20.glGetUniformLocation(prog, "uTex")
        val t = IntArray(1); GLES20.glGenTextures(1, t, 0); tex = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        st = SurfaceTexture(tex).apply {
            setDefaultBufferSize(1280, 720)
            setOnFrameAvailableListener({ draw() }, h)
        }
        camSurface = Surface(st)
        wantPreview?.let { (ps, pw, ph) -> attachPreview(ps, pw, ph) }
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type); GLES20.glShaderSource(s, src); GLES20.glCompileShader(s); return s
    }

    private fun program(vs: String, fs: String): Int {
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs)); GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p); return p
    }

    /**
     * Texture matrix. Camera2 already bakes the sensor orientation (and, for the front camera, a mirror) into the
     * SurfaceTexture transform for the device's natural (portrait) orientation, so ST comes FIRST and no sensor
     * rotation is added on top (1.6 added it again → image 90° sideways). Then, about the texture center:
     * only the display-rotation difference when the screen is turned, the un-mirror for the sent front image
     * (`unmirror`), and a center crop to the output aspect without stretching.
     */
    private fun texMatrix(w: Int, hh: Int, unmirror: Boolean): FloatArray {
        val upright = if (extraRotation % 180 == 0) srcW to srcH else srcH to srcW
        val srcAspect = upright.second.toFloat() / upright.first.toFloat()   // the buffer is landscape; ST turns it portrait
        val outAspect = if (hh > 0) w.toFloat() / hh else srcAspect
        val sx = if (outAspect > srcAspect) 1f else outAspect / srcAspect
        val sy = if (outAspect > srcAspect) srcAspect / outAspect else 1f
        val a = FloatArray(16); Matrix.setIdentityM(a, 0)
        Matrix.translateM(a, 0, 0.5f, 0.5f, 0f)
        if (extraRotation != 0) Matrix.rotateM(a, 0, extraRotation.toFloat(), 0f, 0f, 1f)
        if (unmirror) Matrix.scaleM(a, 0, -1f, 1f, 1f)
        Matrix.scaleM(a, 0, sx, sy, 1f)
        Matrix.translateM(a, 0, -0.5f, -0.5f, 0f)
        val out = FloatArray(16); Matrix.multiplyMM(out, 0, stM, 0, a, 0)
        return out
    }

    private fun render(w: Int, hh: Int, m: FloatArray) {
        GLES20.glViewport(0, 0, w, hh)
        GLES20.glUseProgram(prog)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glUniformMatrix4fv(uTex, 1, false, m, 0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun draw() {
        val s = st ?: return
        if (dpy == EGL14.EGL_NO_DISPLAY) return
        EGL14.eglMakeCurrent(dpy, pbuf, pbuf, eglCtx)
        runCatching { s.updateTexImage() }.onFailure { return }
        s.getTransformMatrix(stM)
        if (++frameNo % 30 == 1L) extraRotation = displayDelta()
        val ts = s.timestamp
        if (prevSurf != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(dpy, prevSurf, prevSurf, eglCtx)) {
            render(prevW, prevH, texMatrix(prevW, prevH, false))
            EGL14.eglSwapBuffers(dpy, prevSurf)
        }
        val now = System.nanoTime()
        if (live && now - lastSent >= 1_000_000_000L / FPS - 4_000_000L && EGL14.eglMakeCurrent(dpy, encSurf, encSurf, eglCtx)) {
            lastSent = now
            render(outW, outH, texMatrix(outW, outH, front))
            EGLExt.eglPresentationTimeANDROID(dpy, encSurf, ts)
            EGL14.eglSwapBuffers(dpy, encSurf)
        }
    }

    // MARK: Camera2

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        val cm = ctx.getSystemService(CameraManager::class.java)
        val want = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val ids = cm.cameraIdList.toList()
        if (ids.isEmpty()) throw IllegalStateException("no camera")
        val ordered = ids.sortedBy { if (cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == want) 0 else 1 }
        val id = ordered[triedIds.coerceAtMost(ordered.size - 1)]
        val ch = cm.getCameraCharacteristics(id)
        sensor = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        // largest 16:9 output ≤ 1280×720 for the SurfaceTexture
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        // 1.8: never ask for more than the encoder output needs (LEGACY/LIMITED budget sensors refuse big preview streams)
        val cap = maxOf(outW, outH)
        val sizes = map?.getOutputSizes(SurfaceTexture::class.java).orEmpty().filter { maxOf(it.width, it.height) <= cap && it.width >= 320 }
            .ifEmpty { map?.getOutputSizes(SurfaceTexture::class.java).orEmpty().sortedBy { it.width * it.height }.take(1) }
        val size = sizes.filter { it.width * 9 == it.height * 16 }.maxByOrNull { it.width }
            ?: sizes.minWithOrNull(compareBy<android.util.Size>({ Math.abs(it.width.toFloat() / it.height - 16f / 9f) }, { -it.width }))
        srcW = maxOf(size?.width ?: 1280, size?.height ?: 720); srcH = minOf(size?.width ?: 1280, size?.height ?: 720)
        st?.setDefaultBufferSize(size?.width ?: 1280, size?.height ?: 720)
        val ranges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        val fps: Range<Int>? = ranges.filter { it.upper in FPS..30 }.minWithOrNull(compareBy<Range<Int>>({ it.upper }, { -it.lower }))
            ?: ranges.filter { it.upper <= 30 }.maxByOrNull { it.upper }
        val legacy = ch.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) == CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY
        open = true
        cm.openCamera(id, exec, object : CameraDevice.StateCallback() {
            override fun onOpened(d: CameraDevice) {
                if (!open) { d.close(); return }
                device = d
                val surf = camSurface ?: return
                val cfg = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(surf)), exec,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            if (device !== d) { s.close(); return }
                            session = s
                            runCatching {
                                // LEGACY: PREVIEW template, no fps/stabilization keys (some HALs reject the request otherwise)
                                val r = d.createCaptureRequest(if (legacy) CameraDevice.TEMPLATE_PREVIEW else CameraDevice.TEMPLATE_RECORD).apply {
                                    addTarget(surf)
                                    if (!legacy) {
                                        fps?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                                        set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                                    }
                                }
                                runCatching { s.setRepeatingRequest(r.build(), null, h) }.recoverCatching {
                                    s.setRepeatingRequest(d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(surf) }.build(), null, h)
                                }.getOrThrow()
                            }.onFailure { onFailed("request ${it.javaClass.simpleName} ${it.message ?: ""}") }
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) { retryOther(ids.size, "session ${size?.width}x${size?.height}") }
                    })
                runCatching { d.createCaptureSession(cfg) }.onFailure { onFailed("session ${it.message ?: ""}") }
            }
            override fun onDisconnected(d: CameraDevice) { d.close(); if (device === d) device = null }
            override fun onError(d: CameraDevice, error: Int) {
                d.close()
                if (device === d || device == null) { device = null; retryOther(ids.size, "open error $error (" + when (error) {
                    ERROR_CAMERA_IN_USE -> "in use"; ERROR_MAX_CAMERAS_IN_USE -> "max in use"; ERROR_CAMERA_DISABLED -> "disabled by policy"
                    ERROR_CAMERA_DEVICE -> "device"; ERROR_CAMERA_SERVICE -> "service"; else -> "?" } + ")") }
            }
        })
    }

    /** 1.8: the preferred lens failed: try the next camera once before giving up with the real reason. */
    private var triedIds = 0
    private fun retryOther(count: Int, why: String) {
        closeCamera()
        if (triedIds + 1 < count) { triedIds++; runCatching { openCamera() }.onFailure { onFailed("$why; then ${it.message ?: ""}") } }
        else onFailed(why)
    }

    private fun closeCamera() {
        open = false
        runCatching { session?.close() }; session = null
        runCatching { device?.close() }; device = null
    }
}
