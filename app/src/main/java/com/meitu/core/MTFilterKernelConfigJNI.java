// SPDX-License-Identifier: GPL-3.0-or-later
package com.meitu.core;

import android.content.Context;
import android.content.res.AssetManager;

import androidx.annotation.Keep;

/**
 * Adapted from the official @Keep JNI wrapper in beautycam (classes5.dex).
 * Same adaptation as MTRtEffectConfigJNI: AspectJ and relinker stripped,
 * System.loadLibrary replaces z10.a.c, and the BaseApplication reflection
 * fallback is dropped. Names are kept verbatim for the static JNI binding in
 * libMTFilterKernel.so.
 */
@Keep
public class MTFilterKernelConfigJNI {
    private static Context applicationContext;

    public enum MTFilterKernelLogLevel {
        MT_FILTER_KERNEL_LOG_LEVEL,
        MT_FILTER_KERNEL_LOG_LEVEL_VERBOSE,
        MT_FILTER_KERNEL_LOG_LEVEL_DEBUG,
        MT_FILTER_KERNEL_LOG_LEVEL_INFO,
        MT_FILTER_KERNEL_LOG_LEVEL_WARN,
        MT_FILTER_KERNEL_LOG_LEVEL_ERROR,
        MT_FILTER_KERNEL_LOG_LEVEL_FATAL,
        MT_FILTER_KERNEL_LOG_LEVEL_OFF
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
        System.loadLibrary("yuv");
        System.loadLibrary("MTFilterKernel");
    }

    private static native boolean nInit(Context context, AssetManager assetManager);

    private static native void nSetLogLevel(int i2);

    public static boolean ndkInit(Context context) {
        if (context == null) {
            return false;
        }
        applicationContext = context.getApplicationContext();
        return nInit(context, context.getAssets());
    }

    public static void setLogLevel(MTFilterKernelLogLevel mTFilterKernelLogLevel) {
        nSetLogLevel(mTFilterKernelLogLevel.ordinal());
    }
}
