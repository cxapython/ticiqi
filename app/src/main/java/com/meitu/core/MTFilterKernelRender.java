// SPDX-License-Identifier: GPL-3.0-or-later
package com.meitu.core;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PointF;
import android.graphics.Rect;

import androidx.annotation.Keep;
import androidx.annotation.WorkerThread;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;

/**
 * Verbatim copy of the official @Keep wrapper in beautycam (classes5.dex) with
 * one adaptation: the mtmvcore ApplicationThread.DEFAULT_WIDTH/HEIGHT
 * constants are inlined locally. Names are untouched for the static JNI
 * binding in libMTFilterKernel.so.
 */
@Keep
public class MTFilterKernelRender {
    static final String TAG = "lier_MTFilterKernelRender";
    private MTFilterKernelListener mFilterKernelListener;
    private long nativeInstance;
    private FilterKernelSpliceData mSpliceFilterData = new FilterKernelSpliceData();
    private FilterKernelConfig mKernelConfig = new FilterKernelConfig();

    public static class FilterKernelConfig {
        // Inlined from com.meitu.mtmvcore...ApplicationThread.DEFAULT_WIDTH/HEIGHT.
        private static final int DEFAULT_VIEW_WIDTH = 1080;
        private static final int DEFAULT_VIEW_HEIGHT = 1920;
        public Rect displayViewRect = new Rect(0, 0, DEFAULT_VIEW_WIDTH, DEFAULT_VIEW_HEIGHT);
        public MTFilterKernelScaleType previewRatioType = MTFilterKernelScaleType.FilterKernel_Scale_16_9;
        public float filterAlpha = 0.8f;
        public boolean bDarkCornerEnable = false;
        public boolean bBlurAlongEnable = false;
        public PointF focusPoint = new PointF(0.5f, 0.5f);
        public float defocusDegree = 0.0f;
        public float ambianceAlpha = 0.0f;
        public float saturationAlpha = 0.0f;
    }

    public static class FilterKernelSpliceData {
        public boolean drawFrameEnable;
        public boolean drawTwoGridEnable;
        public boolean freezeLastFboEnable;
    }

    public enum MTFilterKernelFrameType {
        MTFilterKernelFrameType_VideoFrame,
        MTFilterKernelFrameType_LastFrame,
        MTFilterKernelFrameType_CaptureFrame,
        MTFilterKernelFrameType_IsolateFrame
    }

    public interface MTFilterKernelListener {
        void messageCallBack(String str, String str2);
    }

    public enum MTFilterKernelScaleType {
        FilterKernel_Scale_NO,
        FilterKernel_Scale_4_3,
        FilterKernel_Scale_16_9,
        FilterKernel_Scale_1_1,
        FilterKernel_Scale_FullScreen
    }

    public MTFilterKernelRender() {
        this.nativeInstance = 0L;
        try {
            this.nativeInstance = nCreate();
        } catch (UnsatisfiedLinkError unused) {
            MTFilterKernelConfigJNI.loadLibrary();
            this.nativeInstance = nCreate();
        }
    }

    public static Bitmap createFromByteBuffer(byte[] bArr) {
        ByteArrayInputStream byteArrayInputStream = new ByteArrayInputStream(bArr);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPremultiplied = false;
        options.inScaled = false;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try {
            return BitmapFactory.decodeStream(byteArrayInputStream, new Rect(), options);
        } catch (OutOfMemoryError e2) {
            e2.printStackTrace();
            return null;
        }
    }

    private native void nActiveEffect(long j2);

    private native long nCreate();

    private native void nFinalizer(long j2);

    private native boolean nGetIsNeedBodySegment(long j2);

    private native void nInit(long j2);

    private native boolean nLoadFilterConfig(long j2, String str);

    private native void nRelease(long j2);

    private native int nRenderToOutTexture(long j2, int i2, int i3, int i5, int i10, int i12, int i13);

    private native void nSetBodySegmentDataWithBytebuffer(long j2, ByteBuffer byteBuffer, int i2, int i3, int i5, int i10);

    private native void nSetBodyTexture(long j2, int i2, int i3, int i5);

    private native void nSetDeviceOrientation(long j2, int i2);

    private native void nSetFaceData(long j2, long j3);

    private native void nSetFilterKernelConfig(long j2, FilterKernelConfig filterKernelConfig);

    private native void nSetFilterKernelSpliceData(long j2, FilterKernelSpliceData filterKernelSpliceData);

    private native void nSetFrameType(long j2, int i2);

    private native void nSetMTFilterKernelListener(long j2, MTFilterKernelListener mTFilterKernelListener);

    private native void nSetSpliceFilterStatus(long j2, boolean z12);

    public void activeEffect() {
        nActiveEffect(this.nativeInstance);
    }

    protected void finalize() throws Throwable {
        try {
            nFinalizer(this.nativeInstance);
        } finally {
            super.finalize();
        }
    }

    public void flushFilterKernelConfig() {
        nSetFilterKernelConfig(this.nativeInstance, this.mKernelConfig);
    }

    public void flushSpliceFilterData() {
        nSetFilterKernelSpliceData(this.nativeInstance, this.mSpliceFilterData);
    }

    public FilterKernelConfig getFilterKernelConfig() {
        return this.mKernelConfig;
    }

    public FilterKernelSpliceData getSpliceFilterData() {
        return this.mSpliceFilterData;
    }

    public void init() {
        nInit(this.nativeInstance);
    }

    public boolean isNeedBodySegmentDetector() {
        return nGetIsNeedBodySegment(this.nativeInstance);
    }

    public boolean loadFilterConfig(String str) {
        return nLoadFilterConfig(this.nativeInstance, str);
    }

    public void release() {
        nRelease(this.nativeInstance);
    }

    @WorkerThread
    public int renderToTexture(int i2, int i3, int i5, int i10, int i12, int i13) {
        return nRenderToOutTexture(this.nativeInstance, i2, i3, i5, i10, i12, i13);
    }

    public void setBodySegmentDataWithBytebuffer(ByteBuffer byteBuffer, int i2, int i3, int i5, int i10) {
        nSetBodySegmentDataWithBytebuffer(this.nativeInstance, byteBuffer, i2, i3, i5, i10);
    }

    @WorkerThread
    public void setBodyTexture(int i2, int i3, int i5) {
        nSetBodyTexture(this.nativeInstance, i2, i3, i5);
    }

    public void setDeviceOrientation(int i2) {
        nSetDeviceOrientation(this.nativeInstance, i2);
    }

    public void setFaceData(MTFilterKernelFaceData mTFilterKernelFaceData) {
        nSetFaceData(this.nativeInstance, mTFilterKernelFaceData != null ? mTFilterKernelFaceData.nativeInstance() : 0L);
    }

    public void setFrameType(MTFilterKernelFrameType mTFilterKernelFrameType) {
        nSetFrameType(this.nativeInstance, mTFilterKernelFrameType.ordinal());
    }

    public void setMTFilterKernelListener(MTFilterKernelListener mTFilterKernelListener) {
        this.mFilterKernelListener = mTFilterKernelListener;
        nSetMTFilterKernelListener(this.nativeInstance, mTFilterKernelListener);
    }

    public void setSpliceFilterStatus(boolean z12) {
        nSetSpliceFilterStatus(this.nativeInstance, z12);
    }
}
