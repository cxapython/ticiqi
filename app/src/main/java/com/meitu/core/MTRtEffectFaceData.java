// SPDX-License-Identifier: GPL-3.0-or-later
package com.meitu.core;

import android.graphics.PointF;
import android.graphics.RectF;

import androidx.annotation.Keep;

import java.nio.ByteBuffer;

/**
 * Verbatim copy of the official @Keep wrapper in beautycam (classes5.dex);
 * libmtrteffectcore.so binds these native methods statically.
 */
@Keep
public class MTRtEffectFaceData {
    private static final int LANDMARK_TYPE_2D = 2;
    private static final int LANDMARK_TYPE_2D_Update = 4;
    private static final int LANDMARK_TYPE_HEAD_2D = 5;
    protected final long nativeInstance = nativeCreate();

    public enum RtEffectEyelidType {
        MTEYELID_NONE(-1),
        MTEYELID_SINGLE(0),
        MTEYELID_DOUBLE(1),
        MTEYELID_DOUBLE_INSIDE(2);

        public int f17537id;

        RtEffectEyelidType(int i2) {
            this.f17537id = i2;
        }

        @Override
        public String toString() {
            int i2 = this.f17537id;
            return i2 == -1 ? "MTEYELID_NONE" : i2 == 0 ? "MTEYELID_SINGLE" : i2 == 1 ? "MTEYELID_DOUBLE" : i2 == 2 ? "MTEYELID_DOUBLE_INSIDE" : super.toString();
        }
    }

    public enum RtEffectGender {
        UNDEFINE_GENDER(-1),
        FEMALE(0),
        MALE(1);

        public int f17538id;

        RtEffectGender(int i2) {
            this.f17538id = i2;
        }

        @Override
        public String toString() {
            int i2 = this.f17538id;
            return i2 == -1 ? "UNDEFINE_GENDER" : i2 == 0 ? "FEMALE" : i2 == 1 ? "MALE" : super.toString();
        }
    }

    public enum RtEffectRace {
        UNDEFINE_SKIN_RACE(-1),
        BLACK_SKIN_RACE(0),
        WHITE_SKIN_RACE(1),
        YELLOW_SKIN_RACE(2);

        public int f17539id;

        RtEffectRace(int i2) {
            this.f17539id = i2;
        }

        @Override
        public String toString() {
            int i2 = this.f17539id;
            return i2 == -1 ? "UNDEFINE_SKIN_RACE" : i2 == 0 ? "BLACK_SKIN_RACE" : i2 == 1 ? "WHITE_SKIN_RACE" : i2 == 2 ? "YELLOW_SKIN_RACE" : super.toString();
        }
    }

    private static native void finalizer(long j2);

    private static native void nativeClear(long j2);

    private static native long nativeCreate();

    private static native int nativeGetAge(long j2, int i2);

    private static native int nativeGetDetectHeight(long j2);

    private static native int nativeGetDetectWidth(long j2);

    private static native int nativeGetFaceCount(long j2);

    private static native int nativeGetFaceID(long j2, int i2);

    private static native float[] nativeGetFaceRect(long j2, int i2);

    private static native int nativeGetGender(long j2, int i2);

    private static native boolean nativeGetHasFaceLandmark2D_Update(long j2, int i2);

    private static native float[] nativeGetLandmark(long j2, int i2, int i3);

    private static native int nativeGetRace(long j2, int i2);

    private static native void nativeSetAge(long j2, int i2, int i3);

    private static native void nativeSetDetectSize(long j2, int i2, int i3);

    private static native void nativeSetEyelidType(long j2, int i2, int i3, int i5);

    private static native void nativeSetFaceCount(long j2, int i2);

    private static native void nativeSetFaceID(long j2, int i2, int i3);

    private static native void nativeSetFaceRect(long j2, int i2, float[] fArr);

    private static native void nativeSetFullFaceMask(long j2, ByteBuffer byteBuffer, int i2, int i3, int i5, int i10, int i12, int i13, float[] fArr, boolean z12);

    private static native boolean nativeSetFullFaceMaskDetectSize(long j2, int i2, int i3, int i5);

    private static native boolean nativeSetFullFaceMaskMatrix(long j2, int i2, float[] fArr);

    private static native void nativeSetFullFaceMaskTexture(long j2, int i2, int i3, int i5, int i10);

    private static native void nativeSetGender(long j2, int i2, int i3);

    private static native void nativeSetHasGlasses(long j2, int i2, int i3);

    private static native boolean nativeSetLandmark(long j2, int i2, int i3, float[] fArr);

    private static native boolean nativeSetLandmarkVisible(long j2, int i2, int i3, float[] fArr);

    private static native void nativeSetMouthMask(long j2, ByteBuffer byteBuffer, int i2, int i3, int i5, int i10, float[] fArr, boolean z12);

    private static native boolean nativeSetNecklineTexture(long j2, int i2, int i3, int i5, int i10, float[] fArr);

    private static native void nativeSetPitchAngle(long j2, int i2, float f2);

    private static native void nativeSetRace(long j2, int i2, int i3);

    private static native void nativeSetRollAngle(long j2, int i2, float f2);

    private static native void nativeSetYawAngle(long j2, int i2, float f2);

    public void clear() {
        nativeClear(this.nativeInstance);
    }

    protected void finalize() throws Throwable {
        try {
            finalizer(this.nativeInstance);
        } finally {
            super.finalize();
        }
    }

    public int getAge(int i2) {
        return nativeGetAge(this.nativeInstance, i2);
    }

    public int getDetectHeight() {
        return nativeGetDetectHeight(this.nativeInstance);
    }

    public int getDetectWidth() {
        return nativeGetDetectWidth(this.nativeInstance);
    }

    public int getFaceCount() {
        return nativeGetFaceCount(this.nativeInstance);
    }

    public int getFaceID(int i2) {
        return nativeGetFaceID(this.nativeInstance, i2);
    }

    public PointF[] getFaceLandmark2D(int i2) {
        float[] fArrNativeGetLandmark = nativeGetLandmark(this.nativeInstance, 2, i2);
        if (fArrNativeGetLandmark == null || fArrNativeGetLandmark.length <= 0) {
            return null;
        }
        PointF[] pointFArr = new PointF[fArrNativeGetLandmark.length / 2];
        for (int i3 = 0; i3 < fArrNativeGetLandmark.length / 2; i3++) {
            int i5 = i3 * 2;
            pointFArr[i3].x = fArrNativeGetLandmark[i5];
            pointFArr[i3].y = fArrNativeGetLandmark[i5 + 1];
        }
        return pointFArr;
    }

    public PointF[] getFaceLandmark2D_Update(int i2) {
        float[] fArrNativeGetLandmark = nativeGetLandmark(this.nativeInstance, 4, i2);
        if (fArrNativeGetLandmark == null || fArrNativeGetLandmark.length <= 0) {
            return null;
        }
        PointF[] pointFArr = new PointF[fArrNativeGetLandmark.length / 2];
        for (int i3 = 0; i3 < fArrNativeGetLandmark.length / 2; i3++) {
            int i5 = i3 * 2;
            pointFArr[i3].x = fArrNativeGetLandmark[i5];
            pointFArr[i3].y = fArrNativeGetLandmark[i5 + 1];
        }
        return pointFArr;
    }

    public RectF getFaceRect(int i2) {
        float[] fArrNativeGetFaceRect = nativeGetFaceRect(this.nativeInstance, i2);
        if (fArrNativeGetFaceRect == null || fArrNativeGetFaceRect.length != 4) {
            return null;
        }
        return new RectF(fArrNativeGetFaceRect[0], fArrNativeGetFaceRect[1], fArrNativeGetFaceRect[0] + fArrNativeGetFaceRect[2], fArrNativeGetFaceRect[1] + fArrNativeGetFaceRect[3]);
    }

    public RtEffectGender getGender(int i2) {
        int iNativeGetGender = nativeGetGender(this.nativeInstance, i2);
        return iNativeGetGender != 0 ? iNativeGetGender != 1 ? RtEffectGender.UNDEFINE_GENDER : RtEffectGender.MALE : RtEffectGender.FEMALE;
    }

    public boolean getHasFaceLandmark2D_Update(int i2) {
        return nativeGetHasFaceLandmark2D_Update(this.nativeInstance, i2);
    }

    public RtEffectRace getRace(int i2) {
        int iNativeGetRace = nativeGetRace(this.nativeInstance, i2);
        return iNativeGetRace != 0 ? iNativeGetRace != 1 ? iNativeGetRace != 2 ? RtEffectRace.UNDEFINE_SKIN_RACE : RtEffectRace.YELLOW_SKIN_RACE : RtEffectRace.WHITE_SKIN_RACE : RtEffectRace.BLACK_SKIN_RACE;
    }

    public long nativeInstance() {
        return this.nativeInstance;
    }

    public void setAge(int i2, int i3) {
        nativeSetAge(this.nativeInstance, i2, i3);
    }

    public void setDetectSize(int i2, int i3) {
        nativeSetDetectSize(this.nativeInstance, i2, i3);
    }

    public void setEyelidType(int i2, RtEffectEyelidType rtEffectEyelidType, RtEffectEyelidType rtEffectEyelidType2) {
        nativeSetEyelidType(this.nativeInstance, i2, rtEffectEyelidType.f17537id, rtEffectEyelidType2.f17537id);
    }

    public void setFaceCount(int i2) {
        nativeSetFaceCount(this.nativeInstance, i2);
    }

    public void setFaceID(int i2, int i3) {
        nativeSetFaceID(this.nativeInstance, i2, i3);
    }

    public void setFaceLandmark2D(PointF[] pointFArr, int i2) {
        if (pointFArr == null || pointFArr.length <= 0) {
            return;
        }
        float[] fArr = new float[pointFArr.length * 2];
        for (int i3 = 0; i3 < pointFArr.length; i3++) {
            int i5 = i3 * 2;
            fArr[i5] = pointFArr[i3].x;
            fArr[i5 + 1] = pointFArr[i3].y;
        }
        nativeSetLandmark(this.nativeInstance, 2, i2, fArr);
    }

    public void setFaceLandmark2DVisible(float[] fArr, int i2) {
        if (fArr == null || fArr.length <= 0) {
            return;
        }
        nativeSetLandmarkVisible(this.nativeInstance, 2, i2, fArr);
    }

    public void setFaceRect(int i2, RectF rectF) {
        if (rectF == null) {
            return;
        }
        nativeSetFaceRect(this.nativeInstance, i2, new float[]{rectF.left, rectF.top, rectF.width(), rectF.height()});
    }

    public void setFullFaceMask(int i2, ByteBuffer byteBuffer, int i3, int i5, int i10, int i12, int i13, float[] fArr, boolean z12) {
        nativeSetFullFaceMask(this.nativeInstance, byteBuffer, i2, i3, i5, i10, i12, i13, fArr, z12);
    }

    public void setFullFaceMaskDetectSize(int i2, int i3, int i5) {
        nativeSetFullFaceMaskDetectSize(this.nativeInstance, i2, i3, i5);
    }

    public void setFullFaceMaskMatrix(float[] fArr, int i2) {
        if (fArr == null || fArr.length <= 0) {
            return;
        }
        float[] fArr2 = new float[fArr.length];
        for (int i3 = 0; i3 < fArr.length; i3++) {
            fArr2[i3] = fArr[i3];
        }
        nativeSetFullFaceMaskMatrix(this.nativeInstance, i2, fArr2);
    }

    public void setFullFaceMaskTexture(int i2, int i3, int i5, int i10) {
        nativeSetFullFaceMaskTexture(this.nativeInstance, i2, i3, i5, i10);
    }

    public void setGender(int i2, RtEffectGender rtEffectGender) {
        nativeSetGender(this.nativeInstance, i2, rtEffectGender.f17538id);
    }

    public void setHasGlasses(int i2, int i3) {
        nativeSetHasGlasses(this.nativeInstance, i2, i3);
    }

    public void setHeadLandmark2D(PointF[] pointFArr, int i2) {
        if (pointFArr == null || pointFArr.length <= 0) {
            return;
        }
        float[] fArr = new float[pointFArr.length * 2];
        for (int i3 = 0; i3 < pointFArr.length; i3++) {
            int i5 = i3 * 2;
            fArr[i5] = pointFArr[i3].x;
            fArr[i5 + 1] = pointFArr[i3].y;
        }
        nativeSetLandmark(this.nativeInstance, 5, i2, fArr);
    }

    public void setMouthMask(int i2, ByteBuffer byteBuffer, int i3, int i5, int i10, float[] fArr, boolean z12) {
        nativeSetMouthMask(this.nativeInstance, byteBuffer, i2, i3, i5, i10, fArr, z12);
    }

    public boolean setNecklineTexture(int i2, int i3, int i5, int i10, float[] fArr) {
        return nativeSetNecklineTexture(this.nativeInstance, i2, i3, i5, i10, fArr);
    }

    public void setPitchAngle(int i2, float f2) {
        nativeSetPitchAngle(this.nativeInstance, i2, f2);
    }

    public void setRace(int i2, RtEffectRace rtEffectRace) {
        nativeSetRace(this.nativeInstance, i2, rtEffectRace.f17539id);
    }

    public void setRollAngle(int i2, float f2) {
        nativeSetRollAngle(this.nativeInstance, i2, f2);
    }

    public void setYawAngle(int i2, float f2) {
        nativeSetYawAngle(this.nativeInstance, i2, f2);
    }

    public String toString() {
        String str = "\nfaceCount: " + getFaceCount() + "\ndetect image width: " + getDetectWidth() + "; height: " + getDetectHeight();
        for (int i2 = 0; i2 < getFaceCount(); i2++) {
            str = str + "\n{\n  landmarks2D count: " + getFaceLandmark2D(i2).length + "; landmarks2D: " + getFaceLandmark2D(i2)[0] + ";\n  age: " + getAge(i2) + "; race: " + getRace(i2) + "; Gender: " + getGender(i2) + ";\n}";
        }
        return str;
    }
}
