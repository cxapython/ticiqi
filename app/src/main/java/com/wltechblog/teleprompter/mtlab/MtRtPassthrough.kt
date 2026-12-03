// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter.mtlab

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.util.Log
import com.meitu.core.MTFilterKernelConfigJNI
import com.meitu.core.MTFilterKernelRender
import com.meitu.core.MTRtEffectConfigJNI
import com.meitu.core.MTRtEffectFaceData
import com.meitu.core.MTRtEffectRender
import com.wltechblog.teleprompter.BeautySettings
import com.wltechblog.teleprompter.CheekRegion
import com.wltechblog.teleprompter.ToneUniforms
import com.wltechblog.teleprompter.MtSkinMask
import com.wltechblog.teleprompter.LiveAb
import com.wltechblog.teleprompter.PreviewPair
import com.wltechblog.teleprompter.VideoBeauty
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * M3a passthrough: camera OES frame -> identity blit -> MTRtEffectRender (empty
 * filter) -> output texture that the CameraX stage samples via uMtTex. All GL
 * calls must run on the VideoBeautyProcessor GL thread (name contains
 * "GLThread", required by libmtrteffectcore).
 *
 * Project-owned skin adjustments run once in the OES blit, before the existing
 * engine and LUT stages. CameraX still applies its final crop/reshape once.
 */
class MtRtPassthrough {
    private var render: MTRtEffectRender? = null
    private var oesBlit: BeautyBlit? = null
    private var textureBlit: BeautyBlit? = null
    private var blitTex = 0
    private var blitFbo = 0
    private var mtTex = 0
    private var mtFbo = 0
    private var outTex = 0
    private var outFbo = 0
    private var cameraProgram = 0
    private var camPosLoc = 0
    private var camCoordLoc = 0
    private var width = 0
    private var height = 0
    private var failed = false
    // M3b face bridge (GL thread only): latest detection converted to
    // buffer-percent coords; injected into the engine when it changes.
    private var pendingFaces: FacePacket? = null
    private var injectedFaces: FacePacket? = null
    private var faceData: MTRtEffectFaceData? = null
    // M3c LUT kernel stage (GL thread only). Renders behind the Anatta stage;
    // failures disable the kernel without degrading the Anatta chain.
    private var kernel: MTFilterKernelRender? = null
    private var kernelTex = 0
    private var kernelFbo = 0
    private var kernelFailed = false
    private var classicTone = false
    private var toneRegion: CheekRegion? = null
    private var appliedBeauty: VideoBeauty.Levels? = null
    private var nativeMaskPass: NativeMaskPass? = null
    private var pendingMask: Bitmap? = null
    private var maskHasSource = false
    private var maskUv = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

    /**
     * Detection results in the engine's FaceData layout (official MTFilterControl
     * semantics): rect and landmarks are PERCENT (0..1) coords of the detectSize
     * image, rect encoded {left, top, width, height}; detectSize is the frame size
     * the percentages are taken against.
     */
    class FacePacket(
        val count: Int,
        val detectWidth: Int,
        val detectHeight: Int,
        /** Normalized {left,top,right,bottom} per face. */
        val rects: Array<RectF>,
        /** Normalized landmark points per face. */
        val landmarks: Array<Array<PointF>>,
        val yaw: FloatArray,
        val pitch: FloatArray,
        val roll: FloatArray,
        val ids: IntArray,
    )

    /** Fps/error counters readable from the test process (logcat is unreliable here). */
    companion object {
        private const val TAG = "MtRtPassthrough"
        private const val MT_TEX_UNIT = 2
        /**
         * M3-full Phase-2: official CAMERA PREVIEW Anatta config. jadx ca0.d0.h():
         * photo-camera default (f3542d=0) -> configuration_compact_beauty_filter.plist,
         * with "anatta/" -> "anatta/SkinCorrect/" on RMX3350 when !B(). Loading it
         * used to fail with every filter logging "blackFramebuffer/blackTexture =
         * NULL in context" until the init-before-loadBeautyConfig order was fixed
         * (MTFilterControl.v(true) calls engine.init() before b()). The full
         * beauty_filter/configuration_beauty.plist (photo/edit chain) was verified
         * on-device to pass frames through untouched (engine.renderToTexture returns
         * the input texture) — the compact preview config is what actually renders.
         */
        private const val BEAUTY_CONFIG = "selfie/anatta/SkinCorrect/configuration_compact_beauty_filter.plist"
        /** M3c: official LUT filter (ca0/l -> selfie/filter/<name>/filterConfig.plist). */
        private const val LUT_CONFIG = "selfie/filter/DEFAULT_60/filterConfig.plist"
        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTextureCoord;
            varying vec2 vTexCoord;
            void main() {
                vTexCoord = aTextureCoord.xy;
                gl_Position = aPosition;
            }
        """
        private val QUAD: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            }
        private val COORDS: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
            }

        @Volatile var framesRendered = 0
        @Volatile var glErrors = 0
        @Volatile var degraded = false
        @Volatile var engineReady = false
        @Volatile var contextSwitches = 0
        @Volatile var initStage = ""
        @Volatile var lastError = ""
        // M3b: FaceData injection accounting.
        @Volatile var faceInjects = 0
        @Volatile var lastFaceCount = -1
        // M3c: Anatta config / parameter accounting.
        @Volatile var beautyConfigLoaded = false
        @Volatile var beautyApplies = 0
        // M3c: kernel LUT stage accounting. lutEnabled gates the runtime stage.
        @Volatile var lutEnabled = true
        @Volatile var kernelConfigLoaded = false
        @Volatile var kernelRenders = 0
        @Volatile var kernelErrors = 0
        // M3c: skin mask injection accounting + native data-require answers.
        @Volatile var maskInjects = 0
        @Volatile var require3DFace = false
        @Volatile var requireSkinMask = false
        // Debug (tests): last renderToTexture return values, for passthrough diagnosis.
        @Volatile var debugEngineResult = -1
        @Volatile var debugKernelResult = -1
        @Volatile var debugLastInputTex = -1

        fun reset() {
            framesRendered = 0
            glErrors = 0
            degraded = false
            engineReady = false
            contextSwitches = 0
            initStage = ""
            lastError = ""
            faceInjects = 0
            lastFaceCount = -1
            beautyConfigLoaded = false
            beautyApplies = 0
            lutEnabled = true
            kernelConfigLoaded = false
            kernelRenders = 0
            kernelErrors = 0
            maskInjects = 0
            require3DFace = false
            requireSkinMask = false
        }
    }

    /** GL thread. Creates the native engine and its GL objects. */
    fun init(context: Context, width: Int, height: Int) {
        try {
            initStage = "gl-capture"
            // MtSkinMask precedent: right after OpenGlRenderer.init the shared
            // CameraX program is the current one on this thread. Capture it before
            // the engine swaps GL state, so uMtTex can be pinned at the end.
            val cameraProgram = IntArray(1).also {
                GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, it, 0)
            }[0]
            this.cameraProgram = cameraProgram
            if (cameraProgram != 0) {
                camPosLoc = GLES20.glGetAttribLocation(cameraProgram, "aPosition")
                camCoordLoc = GLES20.glGetAttribLocation(cameraProgram, "aTextureCoord")
            }
            this.width = width
            this.height = height
            initStage = "ndkInit"
            MTRtEffectConfigJNI.ndkInit(context.applicationContext)
            initStage = "create-render"
            val engine = MTRtEffectRender(
                MTRtEffectRender.MLabRtEffectType.MLabRtEffectType_MYXJ,
                MTRtEffectRender.MTRTDevicePlatformType.Others
            )
            initStage = "configure"
            engine.setSkinBlanceModelPath("selfie/anatta")
            engine.setDeviceGrade(MTRtEffectRender.DeviceGrade.DeviceGrade_Hight)
            engine.setDodgeBurnEffectType(1)
            engine.resetAnattaParameter()
            engine.flushAnattaParameter()
            // Official camera sequence (MTFilterControl.v(true) -> b()):
            // engine.init() FIRST (creates the GL/GlobalConfig context the
            // config's filters need during init), then b() ->
            // loadBeautyConfig -> loadReshapeConfig(null for ca0.l.C0()) ->
            // activeEffect(). Calling loadBeautyConfig before init() makes
            // every compact-chain filter fail with
            // "blackTexture/blackFramebuffer = NULL in context" and the load
            // returns false (verified on-device).
            initStage = "engine-init"
            engine.init()
            initStage = "beauty-config"
            beautyConfigLoaded = engine.loadBeautyConfig(BEAUTY_CONFIG)
            Log.i(TAG, "beauty config $BEAUTY_CONFIG loaded=$beautyConfigLoaded")
            engine.activeEffect()
            // Leave native retouching neutral; the Stage A shader owns these sliders.
            val anatta = engine.anattaParameter
            anatta.removePouchAlpha = 0f; anatta.laughLineAlpha = 0f
            anatta.tearTroughAlpha = 0f; anatta.laughLineNewAlpha = 0f
            anatta.shadowSmoothAlpha = 0f; anatta.ambianceAlpha = 0f
            anatta.saturationAlpha = 0f; anatta.skinCleanAlpha = 0f
            anatta.blueFaceLightenAlpha = 0f; anatta.dullnessRemoveAlpha = 0f
            anatta.autoContrastAlpha = 0f; anatta.acneCleanAlpha = 0f
            anatta.blurAlpha = 0f; anatta.faceColorAlpha = 0f
            anatta.rednessLightenAlpha = 0f; anatta.sharpenAlpha = 0f
            engine.flushAnattaParameter()
            // Answers whether the loaded config wants 3D fitting (MT3DFaceJNI)
            // and a skin mask; recorded for the self-check report.
            require3DFace = engine.getRtEffectDataRequire(
                MTRtEffectRender.EffectDataRequireType.EffectRequire_3DFaceData.ordinal)
            requireSkinMask = engine.getRtEffectDataRequire(
                MTRtEffectRender.EffectDataRequireType.EffectRequire_SkinSegmentData.ordinal)
            Log.i(TAG, "data require 3DFace=$require3DFace skinMask=$requireSkinMask")
            render = engine
            // M3c: MTFilterKernelRender LUT stage (DEFAULT_60), behind the engine.
            initStage = "kernel"
            try {
                MTFilterKernelConfigJNI.ndkInit(context.applicationContext)
                val k = MTFilterKernelRender()
                k.init()
                kernelConfigLoaded = k.loadFilterConfig(LUT_CONFIG)
                k.activeEffect()
                kernel = k
                Log.i(TAG, "kernel LUT $LUT_CONFIG loaded=$kernelConfigLoaded")
            } catch (error: Throwable) {
                kernelErrors++
                kernelConfigLoaded = false
                Log.e(TAG, "kernel init failed; chain continues without LUT", error)
            }
            initStage = "gl-objects"
            oesBlit = BeautyBlit(false)
            blitTex = genTexture(width, height)
            blitFbo = genFbo(blitTex)
            mtTex = genTexture(width, height)
            mtFbo = genFbo(mtTex)
            if (kernel != null) {
                kernelTex = genTexture(width, height)
                kernelFbo = genFbo(kernelTex)
            }
            // Pin the engine output texture to unit 2 on the CameraX program, the
            // same way MtSkinMask pins uMask on its own program.
            if (cameraProgram != 0) {
                GLES20.glUseProgram(cameraProgram)
                val loc = GLES20.glGetUniformLocation(cameraProgram, "uMtTex")
                if (loc >= 0) GLES20.glUniform1i(loc, MT_TEX_UNIT)
            }
            checkGl("init")
            engineReady = true
            initStage = "ready"
            Log.i(TAG, "MtRtPassthrough init ${width}x$height program=$cameraProgram")
        } catch (error: Throwable) {
            lastError = "${error.javaClass.simpleName} at $initStage: ${error.message}"
            Log.e(TAG, "MtRtPassthrough init failed: $lastError", error)
            throw error
        }
    }

    /**
     * GL thread. Latest MT detection converted to buffer-percent coords by the
     * processor. null means "no new information" and keeps the last injected data,
     * mirroring the official redetect/reuse pattern.
     */
    fun updateFaces(packet: FacePacket?) {
        pendingFaces = packet
    }

    /** GL thread. One settings snapshot drives both preview and Recorder. */
    internal fun updateBeauty(settings: BeautySettings, region: CheekRegion? = null) {
        classicTone = settings.classicWhitening
        toneRegion = region
        val levels = VideoBeauty.levels(settings)
        if (levels == appliedBeauty) return
        appliedBeauty = levels
        beautyApplies++
    }

    /** GL thread. Null immediately disables the old mask for this frame. */
    internal fun updateSkinMask(mask: Bitmap?, uv: FloatArray? = null, matchSource: Boolean = false) {
        maskHasSource = mask != null && matchSource
        pendingMask = mask
        if (uv != null) maskUv = uv
    }

    /** Stage A: apply the project shader while blitting the OES input. */
    fun renderFrame(oesTex: Int) {
        val blit = oesBlit ?: return
        if (failed) return
        blit.draw(oesTex)
        renderStages(blitFbo, blitTex)
    }

    /** Offscreen fixture input: same shader and downstream stages, sampler2D instead of OES. */
    internal fun renderFrame2D(inputTex: Int, inspect: ((String, Int) -> Unit)? = null) {
        if (failed) return
        val blit = textureBlit ?: BeautyBlit(true).also { textureBlit = it }
        blit.draw(inputTex)
        inspect?.invoke("skin", blitFbo)
        renderStages(blitFbo, blitTex, inspect)
    }

    internal fun debugOutputFbo() = outFbo

    private inner class BeautyBlit(private val texture2D: Boolean) {
        private val target = if (texture2D) GLES20.GL_TEXTURE_2D else GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        private val program = buildProgram(VERTEX_SHADER, VideoBeauty.fragmentShader(
            0, "uSrcTex", "vTexCoord", width, height, adjustableSkin = true,
            mtMask = true, texture2DInput = texture2D,
        ))
        private val tone = ToneUniforms(program)
        private val source = GLES20.glGetUniformLocation(program, "uSrcTex")
        private val levels = GLES20.glGetUniformLocation(program, "uSkinLevels")
        private val mask = run {
            GLES20.glUseProgram(program)
            GLES20.glUniform1i(source, 0)
            MtSkinMask()
        }
        private var uploadedLevels: VideoBeauty.Levels? = null

        fun draw(input: Int) {
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, blitFbo)
            GLES20.glViewport(0, 0, width, height)
            GLES20.glUseProgram(program)
            val params = if (PreviewPair.ENABLED) LiveAb.drawingLevels(appliedBeauty) else appliedBeauty
            if (params != null && params != uploadedLevels) {
                params.upload(levels)
                uploadedLevels = params
            }
            tone.apply(classicTone, toneRegion)
            val separate = PreviewPair.ENABLED && LiveAb.nativeMask()
            if (mask.apply(pendingMask, maskUv, enable = pendingMask != null && !separate, matchSource = maskHasSource)) maskInjects++
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(target, input)
            QUAD.position(0)
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, QUAD)
            GLES20.glEnableVertexAttribArray(0)
            COORDS.position(0)
            GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 0, COORDS)
            GLES20.glEnableVertexAttribArray(1)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            if (PreviewPair.ENABLED) LiveAb.drew(uploadedLevels)
            GLES20.glDisableVertexAttribArray(0)
            GLES20.glDisableVertexAttribArray(1)
            GLES20.glBindTexture(target, 0)
            if (PreviewPair.ENABLED) {
                if (separate) {
                    val pass = nativeMaskPass ?: NativeMaskPass(checkNotNull(render), width, height).also { nativeMaskPass = it }
                    pass.frame(true, texture2D, input, pendingMask, maskUv, { genTexture(width, height) },
                        ::genFbo, { buildProgram(VERTEX_SHADER, it) }) {
                        // Same attribute locations and pointers as the just-completed color draw.
                        GLES20.glEnableVertexAttribArray(0); GLES20.glEnableVertexAttribArray(1)
                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                        GLES20.glDisableVertexAttribArray(0); GLES20.glDisableVertexAttribArray(1)
                    }
                } else if (nativeMaskPass != null) {
                    nativeMaskPass?.release() // also flushes the old slot before this RT draw
                    nativeMaskPass = null
                }
            }
        }

        fun release() {
            mask.release()
            GLES20.glDeleteProgram(program)
        }
    }

    /** GL thread. Stage B engine renderToTexture, then Stage C kernel LUT. */
    private fun renderStages(inFbo: Int, inTex: Int, inspect: ((String, Int) -> Unit)? = null) {
        val engine = render ?: return
        if (failed) return
        // M3b: inject the newest detection into the engine before rendering,
        // matching MTFilterControl.O(faceData) which refills MTRtEffectFaceData
        // and calls setFaceData only when a detection update arrives.
        if (pendingFaces !== injectedFaces) {
            injectFaces(engine, pendingFaces)
            injectedFaces = pendingFaces
        }
        // Stage B: engine passthrough inTex -> mtTex with the empty filter.
        // Official order (RemoveJowlsProcessorHelper -> ha0.a.k): fboIn, texIn,
        // fboOut, texOut; returns the produced texture id (out texture, or the
        // input texture when the engine passes the frame through untouched).
        // libmtrteffectcore switches to its own EGL context for rendering and
        // does not always switch back; restore the caller's context so the
        // CameraX draw afterwards still owns a valid current context.
        val eglDisplay: EGLDisplay = EGL14.eglGetCurrentDisplay()
        val eglContext: EGLContext = EGL14.eglGetCurrentContext()
        val eglDraw: EGLSurface = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        val eglRead: EGLSurface = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
        val result = if (PreviewPair.ENABLED && LiveAb.skipRt()) inTex else {
            if (PreviewPair.ENABLED) LiveAb.rtStart()
            val tex = engine.renderToTexture(inFbo, inTex, mtFbo, mtTex, width, height)
            if (PreviewPair.ENABLED && nativeMaskPass != null) GLES20.glFinish()
            if (PreviewPair.ENABLED) LiveAb.rtDone(tex)
            tex
        }
        debugEngineResult = result
        debugLastInputTex = inTex
        if (EGL14.eglGetCurrentContext() != eglContext) {
            contextSwitches++
            EGL14.eglMakeCurrent(eglDisplay, eglDraw, eglRead, eglContext)
        }
        if (checkGl("renderStages") || result == 0) {
            failed = true
            degraded = true
            Log.e(TAG, "MtRtPassthrough render failed result=$result")
        }
        var finalTex = result.takeIf { it != 0 } ?: mtTex
        var finalFbo = if (finalTex == inTex) inFbo else mtFbo
        if (inspect != null) {
            check(!failed && (finalTex == inTex || finalTex == mtTex)) { "Unknown RT output" }
            inspect("rt", finalFbo)
        }
        // M3c Stage C: MTFilterKernelRender LUT behind the Anatta stage. A kernel
        // failure disables only the LUT stage; the Anatta chain keeps rendering.
        val k = kernel
        if (k != null && lutEnabled && kernelConfigLoaded && !kernelFailed && (!PreviewPair.ENABLED || !LiveAb.skipLut())) {
            if (PreviewPair.ENABLED) LiveAb.lutStart()
            val kr = k.renderToTexture(finalFbo, finalTex, kernelFbo, kernelTex, width, height)
            if (PreviewPair.ENABLED) LiveAb.lutDone(kr)
            debugKernelResult = kr
            if (EGL14.eglGetCurrentContext() != eglContext) {
                contextSwitches++
                EGL14.eglMakeCurrent(eglDisplay, eglDraw, eglRead, eglContext)
            }
            if (kr == 0 || GLES20.glGetError() != GLES20.GL_NO_ERROR) {
                kernelErrors++
                kernelFailed = true
                Log.e(TAG, "kernel render failed result=$kr; LUT stage disabled")
            } else {
                if (PreviewPair.ENABLED) LiveAb.lutApplied()
                kernelRenders++
                if (kr != finalTex) finalFbo = kernelFbo
                finalTex = kr
            }
        }
        if (inspect != null && k != null && lutEnabled && kernelConfigLoaded && !kernelFailed) {
            check(finalTex == debugEngineResult || finalTex == kernelTex) { "Unknown LUT output" }
            inspect("lut", finalFbo)
        }
        if (PreviewPair.ENABLED) LiveAb.textures(inTex, finalTex)
        outTex = finalTex
        outFbo = finalFbo
        framesRendered++
    }

    /**
     * GL thread. Restores the GL pipeline state CameraX's OpenGlRenderer.render()
     * assumes (it only configures the program once in init()): its program
     * current, the OES camera texture on unit 0 and its vertex attribs pointed
     * at the quad buffers, plus the engine output texture on unit 2. Caller
     * must rebind the default framebuffer before the CameraX draws (the engine
     * leaves its out FBO bound).
     */
    fun bindForOutput(oesTex: Int) {
        GLES20.glUseProgram(cameraProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        QUAD.position(0)
        GLES20.glVertexAttribPointer(camPosLoc, 2, GLES20.GL_FLOAT, false, 0, QUAD)
        GLES20.glEnableVertexAttribArray(camPosLoc)
        COORDS.position(0)
        GLES20.glVertexAttribPointer(camCoordLoc, 2, GLES20.GL_FLOAT, false, 0, COORDS)
        GLES20.glEnableVertexAttribArray(camCoordLoc)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + MT_TEX_UNIT)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, outTex)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    /** GL thread. Assembles MTRtEffectFaceData and hands it to the engine. */
    private fun injectFaces(engine: MTRtEffectRender, packet: FacePacket?) {
        if (packet == null) return // No new info; engine keeps the previous struct.
        val fd = faceData ?: MTRtEffectFaceData().also { faceData = it }
        fd.setFaceCount(packet.count)
        if (packet.count > 0) {
            fd.setDetectSize(packet.detectWidth, packet.detectHeight)
            for (i in 0 until packet.count) {
                fd.setFaceID(i, packet.ids[i])
                fd.setFaceRect(i, packet.rects[i])
                fd.setFaceLandmark2D(packet.landmarks[i], i)
                fd.setYawAngle(i, packet.yaw[i])
                fd.setPitchAngle(i, packet.pitch[i])
                fd.setRollAngle(i, packet.roll[i])
            }
        }
        engine.setFaceData(fd)
        if (PreviewPair.ENABLED) LiveAb.faces(packet.count)
        faceInjects++
        lastFaceCount = packet.count
    }

    /** GL thread. Releases the native engine and GL objects. */
    fun release() {
        if (PreviewPair.ENABLED) { nativeMaskPass?.release(); nativeMaskPass = null }
        render?.release()
        render = null
        kernel?.release()
        kernel = null
        faceData = null
        appliedBeauty = null
        classicTone = false
        toneRegion = null
        pendingMask = null
        kernelFailed = false
        oesBlit?.release()
        oesBlit = null
        textureBlit?.release()
        textureBlit = null
        if (blitTex != 0) GLES20.glDeleteTextures(1, intArrayOf(blitTex), 0)
        if (blitFbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(blitFbo), 0)
        if (mtTex != 0) GLES20.glDeleteTextures(1, intArrayOf(mtTex), 0)
        if (mtFbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(mtFbo), 0)
        if (kernelTex != 0) GLES20.glDeleteTextures(1, intArrayOf(kernelTex), 0)
        if (kernelFbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(kernelFbo), 0)
        blitTex = 0; blitFbo = 0; mtTex = 0; mtFbo = 0
        kernelTex = 0; kernelFbo = 0
        engineReady = false
    }

    private fun genTexture(width: Int, height: Int): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        return ids[0]
    }

    private fun genFbo(texture: Int): Int {
        val ids = IntArray(1)
        GLES20.glGenFramebuffers(1, ids, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, ids[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, texture, 0)
        return ids[0]
    }

    private fun checkGl(op: String): Boolean {
        val error = GLES20.glGetError()
        if (error == GLES20.GL_NO_ERROR) return false
        glErrors++
        Log.e(TAG, "MtRtPassthrough glError=0x${Integer.toHexString(error)} after $op")
        return true
    }

    private fun buildProgram(vertex: String, fragment: String): Int {
        val vs = compile(GLES20.GL_VERTEX_SHADER, vertex)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glBindAttribLocation(program, 0, "aPosition")
        GLES20.glBindAttribLocation(program, 1, "aTextureCoord")
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "blit link failed: ${GLES20.glGetProgramInfoLog(program)}")
            throw RuntimeException("MtRtPassthrough blit shader link failed")
        }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return program
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "blit compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
            throw RuntimeException("MtRtPassthrough blit shader compile failed")
        }
        return shader
    }
}
