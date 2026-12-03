// SPDX-License-Identifier: GPL-3.0-or-later
package com.meitu.core;

import android.content.Context;
import android.content.res.AssetManager;

import androidx.annotation.Keep;

/**
 * Adapted from the official @Keep JNI wrapper in beautycam (classes5.dex).
 * The AspectJ join-point glue (ajc$/AjcClosure/com.meitu.myxj.aspect) and the
 * relinker (z10.a.c) are stripped: System.loadLibrary replaces relinker loads,
 * and the BaseApplication reflection fallback is dropped because this app
 * always calls ndkInit with its own context first. Class and method names are
 * kept verbatim because libmtrteffectcore.so binds them statically
 * (Java_com_meitu_core_MTRtEffectConfigJNI_*).
 */
@Keep
public class MTRtEffectConfigJNI {
    private static Context applicationContext;

    public enum MTRtEffectLogLevel {
        MTRTEFFECT_LOG_LEVEL_ALL,
        MTRTEFFECT_LOG_LEVEL_VERBOSE,
        MTRTEFFECT_LOG_LEVEL_DEBUG,
        MTRTEFFECT_LOG_LEVEL_INFO,
        MTRTEFFECT_LOG_LEVEL_WARN,
        MTRTEFFECT_LOG_LEVEL_ERROR,
        MTRTEFFECT_LOG_LEVEL_FATAL,
        MTRTEFFECT_LOG_LEVEL_OFF
    }

    static {
        loadLibrary();
    }

    public static AssetManager getAssetManager() throws NoSuchMethodException, SecurityException {
        if (applicationContext == null) {
            throw new IllegalStateException("ndkInit has not been called");
        }
        return applicationContext.getAssets();
    }

    public static void loadLibrary() {
        System.loadLibrary("c++_shared");
        try {
            System.loadLibrary("fftw3");
        } catch (Throwable ignored) {
        }
        System.loadLibrary("yuv");
        System.loadLibrary("Manis");
        System.loadLibrary("MTAiInterface");
        System.loadLibrary("mtrteffectcore");
    }

    private static native boolean nInit(Context context, AssetManager assetManager);

    private static native boolean nSetApplicationContext(Context context);

    private static native void nSetLogLevel(int i2);

    public static boolean ndkInit(Context context) {
        if (context == null) {
            return false;
        }
        applicationContext = context.getApplicationContext();
        nSetApplicationContext(context);
        return nInit(context, context.getAssets());
    }

    public static boolean setApplicationContext(Context context) {
        return context != null && nSetApplicationContext(context);
    }

    public static void setLogLevel(MTRtEffectLogLevel mTRtEffectLogLevel) {
        nSetLogLevel(mTRtEffectLogLevel.ordinal());
    }
}
