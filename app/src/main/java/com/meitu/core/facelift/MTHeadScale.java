// SPDX-License-Identifier: GPL-3.0-or-later
package com.meitu.core.facelift;

import androidx.annotation.Keep;

/**
 * Verbatim copy of the official class in beautycam (classes5.dex);
 * libmtrteffectcore.so resolves it eagerly at JNI_OnLoad.
 */
@Keep
public class MTHeadScale {
    private long nativeInstance;

    public MTHeadScale() {
        this.nativeInstance = 0L;
        try {
            this.nativeInstance = nativeCreate();
        } catch (java.lang.UnsatisfiedLinkError unused) {
            com.meitu.core.MTRtEffectConfigJNI.loadLibrary();
            this.nativeInstance = nativeCreate();
        }
    }

    private native long nativeCreate();

    private native int nativeDrawFrame(long j2, int i2, int i3, int i5, int i10, int i12, int i13, float f2);

    private native void nativeFinalizer(long j2);

    private native float[] nativeGetFaPoint(long j2);

    private native int nativeGetFaceID(long j2);

    private native int nativeGetFaceIndex(long j2);

    private native int nativeGetFacePointCount(long j2);

    private native float[] nativeGetFaceRect(long j2);

    private native float nativeGetMiniFace(long j2);

    private native float[] nativeGetVertexForBackgroundRepair(long j2);

    private native int nativeGetVertexNumForBackGroundRepair(long j2);

    private native void nativeInit(long j2);

    private native void nativeRelease(long j2);

    private native void nativeResetMeshData(long j2);

    private native void nativeRunBackgroundRepair(long j2, int i2, int i3, int i5, int i10, int i12, int i13);

    private native void nativeSetAssignFaceIndex(long j2, int i2);

    private native void nativeSetDenseMesh(long j2, boolean z12);

    private native void nativeSetFaceData(long j2, long j3);

    private native void nativeSetGroupParaWeight(long j2, float f2);

    private native void nativeSetGroupfieMode(long j2, int i2);

    private native void nativeSetHeadScale(long j2, int i2);

    private native void nativeSetIsGradualChange(long j2, boolean z12);

    private native void nativeSetIsMiniFaceLimit(long j2, boolean z12);

    private native void nativeSetIsNeedFixFaceID(long j2, boolean z12);

    private native void nativeSetPortraitMaskWithBytebuffer(long j2, java.nio.ByteBuffer byteBuffer, int i2, int i3, int i5, int i10);

    private native void nativeSetSmartFaceIntensity(long j2, float f2);

    private native void nativeSetVertexForBackgroundRepair(long j2, float[] fArr, int i2);

    public int drawFrame(int i2, int i3, int i5, int i10, int i12, int i13, float f2) {
        return nativeDrawFrame(this.nativeInstance, i2, i3, i5, i10, i12, i13, f2);
    }

    protected void finalize() throws java.lang.Throwable {
        try {
            nativeFinalizer(this.nativeInstance);
        } finally {
            super.finalize();
        }
    }

    public int getFaceID() {
        return nativeGetFaceID(this.nativeInstance);
    }

    public int getFaceIndex() {
        return nativeGetFaceIndex(this.nativeInstance);
    }

    public float[] getFacePoint() {
        return nativeGetFaPoint(this.nativeInstance);
    }

    public int getFacePointCount() {
        return nativeGetFacePointCount(this.nativeInstance);
    }

    public float[] getFaceRect() {
        return nativeGetFaceRect(this.nativeInstance);
    }

    public float getMiniFace() {
        return nativeGetMiniFace(this.nativeInstance);
    }

    public float[] getVertexForBackGroundRepair() {
        return nativeGetVertexForBackgroundRepair(this.nativeInstance);
    }

    public int getVertexNumForBackGroundRepair() {
        return nativeGetVertexNumForBackGroundRepair(this.nativeInstance);
    }

    public void init() {
        try {
            nativeInit(this.nativeInstance);
        } catch (java.lang.UnsatisfiedLinkError unused) {
            com.meitu.core.MTRtEffectConfigJNI.loadLibrary();
            nativeInit(this.nativeInstance);
        }
    }

    public void release() {
        nativeRelease(this.nativeInstance);
    }

    public void resetMeshData() {
        nativeResetMeshData(this.nativeInstance);
    }

    public void runBackgroundRepair(int i2, int i3, int i5, int i10, int i12, int i13) {
        nativeRunBackgroundRepair(this.nativeInstance, i2, i3, i5, i10, i12, i13);
    }

    public void setAssignFaceIndex(int i2) {
        nativeSetAssignFaceIndex(this.nativeInstance, i2);
    }

    public void setDenseMesh(boolean z12) {
        nativeSetDenseMesh(this.nativeInstance, z12);
    }

    public void setFaceData(com.meitu.core.MTRtEffectFaceData mTRtEffectFaceData) {
        nativeSetFaceData(this.nativeInstance, mTRtEffectFaceData.nativeInstance());
    }

    public void setGroupParaWeight(float f2) {
        nativeSetGroupParaWeight(this.nativeInstance, f2);
    }

    public void setGroupfieMode(int i2) {
        nativeSetGroupfieMode(this.nativeInstance, i2);
    }

    public void setHeadScale(int i2) {
        nativeSetHeadScale(this.nativeInstance, i2);
    }

    public void setIsGradualChange(boolean z12) {
        nativeSetIsGradualChange(this.nativeInstance, z12);
    }

    public void setIsMiniFaceLimit(boolean z12) {
        nativeSetIsMiniFaceLimit(this.nativeInstance, z12);
    }

    public void setIsNeedFixFaceID(boolean z12) {
        nativeSetIsNeedFixFaceID(this.nativeInstance, z12);
    }

    public void setPortraitMask(java.nio.ByteBuffer byteBuffer, int i2, int i3, int i5, int i10) {
        nativeSetPortraitMaskWithBytebuffer(this.nativeInstance, byteBuffer, i2, i3, i5, i10);
    }

    public void setSmartFaceIntensity(float f2) {
        nativeSetSmartFaceIntensity(this.nativeInstance, f2);
    }

    public void setVertexForBackGroundRepair(float[] fArr, int i2) {
        nativeSetVertexForBackgroundRepair(this.nativeInstance, fArr, i2);
    }
}
