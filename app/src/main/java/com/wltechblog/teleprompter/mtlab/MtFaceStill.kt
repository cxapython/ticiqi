package com.wltechblog.teleprompter.mtlab

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.meitu.mtlab.MTAiInterface.MeituAiEngine
import com.meitu.mtlab.MTAiInterface.MTAiEngineMode
import com.meitu.mtlab.MTAiInterface.MTFaceModule.MTFaceOption
import com.meitu.mtlab.MTAiInterface.common.*

/** Still-image probe. Never invoked from the recorder or application startup. */
internal object MtFaceStill {
    const val TAG = "MtFaceM1"
    fun detect(context: Context, portrait: Bitmap): List<Int> {
        val app = context.applicationContext
        Log.i(TAG, "start package=${app.packageName}, input=${portrait.width}x${portrait.height}")
        // MTFace inference doesn't use the CameraX or BeautyCam rendering libraries.
        for (lib in listOf("c++_shared", "fftw3", "yuv", "Manis", "MTAiInterface")) {
            Log.i(TAG, "load.begin $lib")
            System.loadLibrary(lib)
            Log.i(TAG, "load.ok $lib")
        }
        Log.i(TAG, "engine.create.begin image mode")
        val engine = MeituAiEngine(app, MTAiEngineMode.IMAGE)
        try {
            // A nonzero wrapper handle can still have no underlying engine implementation.
            Log.i(TAG, "engine.wrapper.created; registering face module")
            val options = MTAiEngineEnableOption()
            options.faceOption.apply {
                option = MTFaceOption.MT_FACE_ENABLE_FACE
                maxFaceNum = 1
                asyncFd = false
            }
            val rc = engine.registerModule(MTAiEngineType.FACE_MODULE, options.faceOption, app.assets)
            check(rc == 0) { "face.register failed: $rc" }
            try {
                Log.i(TAG, "engine.init.ok face module registered")
                val image = requireNotNull(MTAiEngineImage.createImageFromBitmap(portrait))
                try {
                    val frame = MTAiEngineFrame().apply { colorImage = image; firstFrame = true }
                    val counts = engine.run(frame, options)?.faceResult?.faces.orEmpty().map { it.facePoints?.size ?: 0 }
                    Log.i(TAG, "detect.complete faces=${counts.size}, landmarks=$counts")
                    return counts
                } finally { image.release() }
            } finally { engine.unregisterModule(MTAiEngineType.FACE_MODULE) }
        } finally { engine.release() }
    }
}
