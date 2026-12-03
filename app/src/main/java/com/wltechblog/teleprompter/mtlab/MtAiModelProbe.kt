package com.wltechblog.teleprompter.mtlab

import android.content.Context
import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import com.meitu.mtlab.MTAiInterface.MTAiEngineMode
import com.meitu.mtlab.MTAiInterface.MT3rdpartyModule.MTSubColorToning.MTSubColorACUtilGL
import com.meitu.mtlab.MTAiInterface.MT3rdpartyModule.MTSubColorToning.MTSubColorToningEW
import com.meitu.mtlab.MTAiInterface.MT3rdpartyModule.MTSubColorToning.MTSubColorToningType
import com.meitu.mtlab.MTAiInterface.MTDoubleChinFixModule.MTDoubleChinFixOption
import com.meitu.mtlab.MTAiInterface.MTFaceModule.MTFaceOption
import com.meitu.mtlab.MTAiInterface.MTSkinBCCModule.MTSkinBCCOption
import com.meitu.mtlab.MTAiInterface.MeituAiEngine
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineEnableOption
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineFrame
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineImage
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineImageUtils
import com.meitu.mtlab.MTAiInterface.common.MTAiEngineType
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * M2c probes for the newly installed AI models. Never invoked from the recorder
 * or application startup; instrumentation-only.
 *
 *  - SkinBCC (module 27, MTAiModel/SkinBCCModel/bcc.manis): skin defect detection.
 *  - DoubleChinFix (module 54, MTAiModel/InceptionBeautyModel/dionysos.bin): AI image warp.
 *  - MTSubColorToningEW (MTAiModel/ColortoningModel/mtctenhance dir): exposure/WB/dehaze enhance.
 *    The mtctenhance asset dir ships no files, so loadModel is expected to fail; the probe
 *    records the exact native complaint.
 *  - MTSubColorACUtilGL (COLOR_AC_GL bins pulled via AiDispatch, loaded with loadDataModel):
 *    AI color auto-correction.
 */
internal object MtAiModelProbe {
    const val TAG = "MtBeautyM2"

    private fun loadLibs() {
        for (lib in listOf("c++_shared", "fftw3", "yuv", "Manis", "MTAiInterface")) {
            System.loadLibrary(lib)
        }
    }

    private fun faceOptions(): MTAiEngineEnableOption {
        val options = MTAiEngineEnableOption()
        options.faceOption.apply {
            option = MTFaceOption.MT_FACE_ENABLE_FACE
            maxFaceNum = 1
            asyncFd = false
        }
        return options
    }

    class BccResult(val rects: Int, val scores: FloatArray, val runTime: Float)

    /** Experiment 2: SkinBCC skin-blemish analysis via the engine module path. */
    fun probeBcc(context: Context, input: Bitmap): BccResult {
        val app = context.applicationContext
        loadLibs()
        val engine = MeituAiEngine(app, MTAiEngineMode.IMAGE)
        try {
            val options = faceOptions()
            options.skinBccOption.option = MTSkinBCCOption.MT_SKINBCC_ENABLE_BCC
            var rc = engine.registerModule(MTAiEngineType.FACE_MODULE, options.faceOption, app.assets)
            check(rc == 0) { "face.register failed: $rc" }
            try {
                rc = engine.registerModule(MTAiEngineType.SKINBCC_MODULE, options.skinBccOption, app.assets)
                Log.i(TAG, "bcc.register rc=$rc")
                check(rc == 0) { "skinbcc.register failed: $rc" }
                try {
                    val image = requireNotNull(MTAiEngineImage.createImageFromBitmap(input))
                    try {
                        val frame = MTAiEngineFrame().apply { colorImage = image; firstFrame = true }
                        val runResult = engine.run(frame, options)
                        checkNotNull(runResult) { "engine.run returned null" }
                        val bcc = runResult.skinBCCResult?.skinBCC
                        val rects = bcc?.rects?.size ?: 0
                        val scores = bcc?.rectScores ?: FloatArray(0)
                        Log.i(
                            TAG, "bcc.run.ok rects=$rects scores=${scores.joinToString()} " +
                                "runTime=${runResult.skinBCCResult?.runTime} " +
                                "size=${runResult.skinBCCResult?.size?.width}x${runResult.skinBCCResult?.size?.height}"
                        )
                        return BccResult(rects, scores, runResult.skinBCCResult?.runTime ?: 0f)
                    } finally {
                        image.release()
                    }
                } finally {
                    engine.unregisterModule(MTAiEngineType.SKINBCC_MODULE)
                }
            } finally {
                engine.unregisterModule(MTAiEngineType.FACE_MODULE)
            }
        } finally {
            engine.release()
        }
    }

    /**
     * Experiment 3: InceptionBeauty dionysos.bin through the DoubleChinFix module.
     *
     * Mirrors MBCAIDoubleChinProcessor: a first pass detects the face (with pose) and
     * segments the skin, then the second pass runs with
     * MT_DOUBLECHINFIX_ENABLE_DOUBLECHINFIX | MT_DOUBLECHINFIX_ENABLE_DEPEND_OUTSIDE_FACE
     * and feeds percent landmarks / yaw / visibility through the enable option.
     */
    fun probeDoubleChin(context: Context, input: Bitmap): Bitmap? {
        val app = context.applicationContext
        loadLibs()
        val engine = MeituAiEngine(app, MTAiEngineMode.IMAGE)
        try {
            val options = faceOptions()
            options.faceOption.option = options.faceOption.option or MTFaceOption.MT_FACE_ENABLE_POSEESTIMATION
            options.doubleChinFixOption.apply {
                option = MTDoubleChinFixOption.MT_DOUBLECHINFIX_ENABLE_DOUBLECHINFIX
                devType = MTDoubleChinFixOption.MTDoubleChinFixDevType_AUTO
            }
            // Native requires MTFace and MTSegment dependencies inside the same engine run:
            // "MTDoubleChinFix dependencies[MTFace] [MTSegment] is not ready!"
            // App config (MBCAiDetectorPhotoSegment): SKIN + rtNeedCpuData + mask at image size.
            options.segmentOption.apply {
                option = com.meitu.mtlab.MTAiInterface.MTSegmentModule.MTSegmentOption.MT_SEGMENT_ENABLE_SKIN
                rtNeedCpuData = true
                maskWidth = input.width
                maskHeight = input.height
            }
            var rc = engine.registerModule(MTAiEngineType.FACE_MODULE, options.faceOption, app.assets)
            check(rc == 0) { "face.register failed: $rc" }
            try {
                rc = engine.registerModule(MTAiEngineType.SEGMENT_MODULE, options.segmentOption, app.assets)
                check(rc == 0) { "segment.register failed: $rc" }
                try {
                    rc = engine.registerModule(MTAiEngineType.DOUBLECHINFIX_MODULE, options.doubleChinFixOption, app.assets)
                    Log.i(TAG, "doublechin.register rc=$rc")
                    check(rc == 0) { "doublechin.register failed: $rc" }
                    try {
                        val image = requireNotNull(MTAiEngineImage.createImageFromBitmap(input))
                        try {
                            // Pass 1: face + pose + segment only, harvest landmarks/yaw/visibility.
                            val detectOnly = faceOptions()
                            detectOnly.faceOption.option = detectOnly.faceOption.option or
                                MTFaceOption.MT_FACE_ENABLE_POSEESTIMATION
                            detectOnly.segmentOption.apply {
                                option = options.segmentOption.option
                                rtNeedCpuData = true
                            }
                            val frame1 = MTAiEngineFrame().apply { colorImage = image; firstFrame = true }
                            val pass1 = engine.run(frame1, detectOnly)
                            val face = pass1?.faceResult?.faces?.firstOrNull()
                                ?: error("pass1: no face detected")
                            val points = face.facePoints ?: error("pass1: no landmarks")
                            Log.i(
                                TAG, "doublechin.pass1 landmarks=${points.size} yaw=${face.yawAngle} " +
                                    "vis=${face.visibility?.size}"
                            )
                            // Pass 2: internal face data (DEPEND_OUTSIDE_FACE makes the
                            // module read faceNum from a channel image mode never fills ->
                            // "faceNum is 0!"), so run with plain ENABLE + pose landmarks.
                            val frame2 = MTAiEngineFrame().apply { colorImage = image; firstFrame = true }
                            val runResult = engine.run(frame2, options)
                            checkNotNull(runResult) { "engine.run returned null" }
                            val dcf = runResult.doubleChinFixResult
                            Log.i(
                                TAG, "doublechin.run result=${dcf != null} runTime=${dcf?.runTime} " +
                                    "size=${dcf?.size?.width}x${dcf?.size?.height} image=${dcf?.doubleChinFixImage != null}"
                            )
                            val out = dcf?.doubleChinFixImage ?: return null
                            try {
                                return MTAiEngineImageUtils.CreateBitmapFromImage(out)
                            } finally {
                                out.release()
                            }
                        } finally {
                            image.release()
                        }
                    } finally {
                        engine.unregisterModule(MTAiEngineType.DOUBLECHINFIX_MODULE)
                    }
                } finally {
                    engine.unregisterModule(MTAiEngineType.SEGMENT_MODULE)
                }
            } finally {
                engine.unregisterModule(MTAiEngineType.FACE_MODULE)
            }
        } finally {
            engine.release()
        }
    }

    private const val EW_OPTION_ALL = 1 + 2 + 4 + 16 // over/under exposure + classifier + dehaze
    private const val AC_OPTION_ALL = 1 + 2 + 4 + 8 + 16 // exposure/saturation/brilliance/hue/dehaze

    /**
     * Experiment 1a: MTSubColorToningEW with the engine-default mtctenhance models.
     * Expected to fail: the mtctenhance asset dir is empty. Returns null on load failure.
     */
    fun probeColorToningEW(context: Context, input: Bitmap): Bitmap? {
        loadLibs()
        val gl = PbufferGl()
        gl.init()
        try {
            val ew = MTSubColorToningEW(context)
            try {
                val loaded = ew.loadModel(
                    " ",
                    MTSubColorToningType.deviceType.CORLORTONING_DEVICE_CPU_C4.value(),
                    MTSubColorToningType.dataType.CORLORTONING_DATA_TYPE_FLOAT.value(),
                    EW_OPTION_ALL,
                )
                Log.i(TAG, "colortoningEW.loadModel ok=$loaded")
                if (!loaded) return null
                val inTex = gl.textureFromBitmap(input)
                val outTex = gl.createTexture(input.width, input.height)
                try {
                    ew.initGL()
                    val param = MTSubColorToningEW.ColorToningEWParam().apply {
                        ai_exposure = 20
                        ai_dehaze = 0
                        ai_wb = 0
                    }
                    ew.setEnhanceParam(param)
                    ew.runGL(inTex, outTex, input.width, input.height, EW_OPTION_ALL)
                    Log.i(TAG, "colortoningEW.runGL done")
                    return gl.bitmapFromTexture(outTex, input.width, input.height)
                } finally {
                    ew.exitGL()
                    gl.deleteTexture(inTex)
                    gl.deleteTexture(outTex)
                }
            } finally {
                ew.release()
            }
        } finally {
            gl.release()
        }
    }

    /**
     * Experiment 1b: MTSubColorACUtilGL fed with a pulled COLOR_AC_GL model blob
     * (Aidispatch-data models have no assets default path, so loadDataModel is used).
     */
    fun probeColorAC(context: Context, input: Bitmap, modelBytes: ByteArray, modelLabel: String): Bitmap? {
        loadLibs()
        val gl = PbufferGl()
        gl.init()
        try {
            val ac = MTSubColorACUtilGL(context)
            try {
                val loaded = ac.loadDataModel(
                    modelBytes,
                    MTSubColorToningType.deviceType.CORLORTONING_DEVICE_CPU_C4.value(),
                    MTSubColorToningType.dataType.CORLORTONING_DATA_TYPE_FLOAT.value(),
                    AC_OPTION_ALL,
                )
                Log.i(TAG, "colorAC.loadDataModel model=$modelLabel ok=$loaded bytes=${modelBytes.size}")
                if (!loaded) return null
                val inTex = gl.textureFromBitmap(input)
                val outTex = gl.createTexture(input.width, input.height)
                try {
                    ac.initGL()
                    val param = MTSubColorACUtilGL.ColorACParam().apply {
                        exposure = 20
                        natrue_saturation = 0
                        brilliance = 0
                        hue = 0
                        dehaze = 0
                    }
                    val ok = ac.runGL(inTex, outTex, input.width, input.height, param, AC_OPTION_ALL)
                    Log.i(TAG, "colorAC.runGL ok=$ok")
                    if (!ok) return null
                    return gl.bitmapFromTexture(outTex, input.width, input.height)
                } finally {
                    ac.exitGL()
                    gl.deleteTexture(inTex)
                    gl.deleteTexture(outTex)
                }
            } finally {
                ac.release()
            }
        } finally {
            gl.release()
        }
    }

    /** Minimal EGL14 pbuffer context plus texture upload/readback helpers. */
    internal class PbufferGl {
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var surface: EGLSurface = EGL14.EGL_NO_SURFACE

        fun init() {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize failed" }
            val attribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, numConfigs, 0)) { "eglChooseConfig failed" }
            eglContext = EGL14.eglCreateContext(
                display, configs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
            )
            check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
            surface = EGL14.eglCreatePbufferSurface(
                display, configs[0],
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
            )
            check(surface != EGL14.EGL_NO_SURFACE) { "eglCreatePbufferSurface failed" }
            check(EGL14.eglMakeCurrent(display, surface, surface, eglContext)) { "eglMakeCurrent failed" }
            Log.i(TAG, "gl.init.ok vendor=${GLES20.glGetString(GLES20.GL_VENDOR)}")
        }

        fun textureFromBitmap(bitmap: Bitmap): Int {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            return ids[0]
        }

        fun createTexture(w: Int, h: Int): Int {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            return ids[0]
        }

        fun bitmapFromTexture(tex: Int, w: Int, h: Int): Bitmap {
            val fbos = IntArray(1)
            GLES20.glGenFramebuffers(1, fbos, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbos[0])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0,
            )
            check(GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) {
                "fbo incomplete"
            }
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glDeleteFramebuffers(1, fbos, 0)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            buf.rewind()
            bmp.copyPixelsFromBuffer(buf)
            return bmp
        }

        fun deleteTexture(tex: Int) {
            GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
        }

        fun release() {
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
                EGL14.eglTerminate(display)
            }
            display = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            surface = EGL14.EGL_NO_SURFACE
        }
    }
}
