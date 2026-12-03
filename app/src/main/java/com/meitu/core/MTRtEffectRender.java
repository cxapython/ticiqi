// SPDX-License-Identifier: GPL-3.0-or-later
package com.meitu.core;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PointF;
import android.graphics.Rect;
import android.util.Log;

import androidx.annotation.Keep;
import androidx.annotation.WorkerThread;

import java.io.ByteArrayInputStream;
import java.io.Serializable;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Iterator;

/**
 * Verbatim copy of the official @Keep wrapper in beautycam (classes5.dex) with
 * two adaptations: the mtmvcore ApplicationThread.DEFAULT_WIDTH/HEIGHT
 * constants are inlined as local constants, and the synthetic switch-map over
 * RtEffectExternDataType is replaced by a direct ordinal check (the mapping is
 * identity). Class/inner-class/field/method names are untouched because
 * libmtrteffectcore.so binds them statically and resolves the parameter
 * structs field-by-field via JNI.
 */
@Keep
public class MTRtEffectRender {
    static final String TAG = "lier_MTRtEffectRender";
    private MTRtEffectListener mRtEffectListener;
    private long nativeInstance;
    private RtEffectMaskTexture mRtEffectMaskTexture = new RtEffectMaskTexture();
    private RtEffectConfig mRtEffectConfig = new RtEffectConfig();
    private AnattaParameter mAnattaParameter = new AnattaParameter();
    private AnattaParameter[] mAnattaParameterForFace = new AnattaParameter[10];
    private CommonParameter mCommonParameter = new CommonParameter();
    private final ArrayList<Long> mCompactBeautyBlurDataList = new ArrayList<>();

    public static class AnattaParameter implements Cloneable, Serializable {
        public float acneCleanAlpha;
        public float aegyosalFillAlpha;
        public float ambianceAlpha;
        public float angulusOrisFillAlpha;
        public float appleCheekFillersAlpha;
        public float autoContrastAlpha;
        public float autoToningAlpha;
        public float blueFaceLightenAlpha;
        public float blurAlpha;
        public float bodyBlurAlpha;
        public float bodyDullnessRemoveAlpha;
        public float brightEyeAlpha;
        public float brightPupilAlpha;
        public float browArchFillAlpha;
        public float chinFillersAlpha;
        public float chinShinyCleanAlpha;
        public float clearEyeAlpha;
        public float clearPupilAlpha;
        public float contourSmoothAlpha;
        public float contrastAlpha;
        public float dodgeBurnAlpha;
        public float dullnessRemoveAlpha;
        public float exposureCorrectionAlpha;
        public float eyeSocketFillersAlpha;
        public float eyebrowDeepenAlpha;
        public float eyebrowRemoverAlpha;
        public float eyebrowShinyCleanAlpha;
        public float eyelidEvenAlpha;
        public float eyeshadowDeepenAlpha;
        public float eyeshadowRemoverAlpha;
        public float faceColor0060Alpha;
        public float faceColor0060AlphaAll;
        public float faceColorAlpha;
        public float faceColorHueAlpha;
        public int faceID;
        public float facialDeepenAlpha;
        public float facialRemoverAlpha;
        public float facialShinyCleanAlpha;
        public float flawBrightenAlpha;
        public float flawDarkenAlpha;
        public boolean fleckFlawSwitch;
        public float foreheadFillersAlpha;
        public float foreheadShinyCleanAlpha;
        public float hairCleanAlpha;
        public float highlightColorAlpha;
        public float jawlineRetouchLeftAlpha;
        public float jawlineRetouchRightAlpha;
        public float jawlineShadowLeftAlpha;
        public float jawlineShadowRightAlpha;
        public float jowlFillAlpha;
        public float laughLineAlpha;
        public float laughLineNewAlpha;
        public float lipPrintsRemoveAlpha;
        public float lipstickDeepenAlpha;
        public float lipstickRemoverAlpha;
        public float mouthShinyCleanAlpha;
        public float necklineRemoveAlpha;
        public boolean needFleckFlawMaskDetect;
        public boolean needMidBrowProtect;
        public float noiseAlpha;
        public float noseFillersAlpha;
        public float noseShinyCleanAlpha;
        public float poresRefineAlpha;
        public float rednessLightenAlpha;
        public float removePouchAlpha;
        public float saturationAlpha;
        public float shadowColorAlpha;
        public float shadowLightAlpha;
        public float shadowSmoothAlpha;
        public float sharpenAlpha;
        public float skinCleanAlpha;
        public float tearTroughAlpha;
        public float textureBlendAlpha;
        public float upperEyelidFatRemovalAlpha;
        public float upperEyelidRadianSmoothAlpha;
        public float upperEyelidSideRadianSmoothAlpha;
        public float whiteTeethAlpha;

        public AnattaParameter m41clone() throws CloneNotSupportedException {
            return (AnattaParameter) super.clone();
        }
    }

    public static class CommonParameter implements Cloneable, Serializable {
        public boolean bSwitch1 = true;
        public boolean bSwitch2 = true;
        public boolean bSwitch3 = true;
        public int nNum1 = 0;
        public int nNum2 = 0;
        public int nNum3 = 0;
        public float fAlpha1 = 0.0f;
        public float fAlpha2 = 0.0f;
        public float fAlpha3 = 0.0f;
        public PointF pPoint1 = new PointF(0.0f, 0.0f);
        public PointF pPoint2 = new PointF(0.0f, 0.0f);
        public PointF pPoint3 = new PointF(0.0f, 0.0f);
        public PointF pSize1 = new PointF(0.0f, 0.0f);
        public PointF pSize2 = new PointF(0.0f, 0.0f);
        public PointF pSize3 = new PointF(0.0f, 0.0f);

        public CommonParameter m42clone() throws CloneNotSupportedException {
            return (CommonParameter) super.clone();
        }
    }

    public enum CropType {
        Crop_UnKnow,
        Crop_1_1,
        Crop_3_4_3,
        Crop_16_9_16,
        Crop_18_9_18
    }

    public enum DeviceGrade {
        DeviceGrade_Unknow,
        DeviceGrade_Hight,
        DeviceGrade_Middle,
        DeviceGrade_Low
    }

    public enum EffectDataRequireType {
        EffectRequire_2DFaceData,
        EffectRequire_25DFaceData,
        EffectRequire_3DFaceData,
        EffectRequire_ForeheadLandmark2D,
        EffectRequire_FacialLandmark2DVisible,
        EffectRequire_FacePosture,
        EffectRequire_Gender,
        EffectRequire_Race,
        EffectRequire_Age,
        EffectRequire_Child,
        EffectRequire_FaceCode,
        EffectRequire_Glasses,
        EffectRequire_EyelidClassify,
        EffectRequire_SkinSegmentTexture,
        EffectRequire_BodySegmentTexture,
        EffectRequire_HairSegmentTexture,
        EffectRequire_EyeSegmentTexture,
        EffectRequire_MouthSegmentTexture,
        EffectRequire_InstanceSegmentTexture,
        EffectRequire_FaceParsingTexture,
        EffectRequire_FaceAnalysisMaskTexture,
        EffectRequire_NecklineMaskTexture,
        EffectRequire_FacialContourMaskTexture,
        EffectRequire_NevusMaskTexture,
        EffectRequire_FleckFlawMaskTexture,
        EffectRequire_RGBAData,
        EffectRequire_YPlanData,
        EffectRequire_UVPlanData,
        EffectRequire_ColorTransferData,
        EffectRequire_NevusMaskData,
        EffectRequire_FleckMaskData,
        EffectRequire_InstanceData,
        EffectRequire_BodySegmentData,
        EffectRequire_SkinSegmentData,
        EffectRequire_HairSegmentData,
        EffectRequire_FaceParsintData,
        EffectRequire_MouthSegmentData,
        EffectRequire_CompactBeautyData,
        EffectRequire_MAXENUM
    }

    public enum MLabRtEffectFrameType {
        MLabRtEffectFrameType_VideoFrame,
        MLabRtEffectFrameType_LastFrame,
        MLabRtEffectFrameType_CaptureFrame,
        MLabRtEffectFrameType_IsolateFrame
    }

    public enum MLabRtEffectType {
        MLabRtEffectType_NO,
        MLabRtEffectType_MYXJ,
        MLabRtEffectType_O2Cam,
        MLabRtEffectType_MTXX,
        MLabRtEffectType_BeautyPlus
    }

    public enum MTFilterScaleType {
        Filter_Scale_NO,
        Filter_Scale_4_3,
        Filter_Scale_16_9,
        Filter_Scale_1_1,
        Filter_Scale_FullScreen
    }

    public enum MTRTDevicePlatformType {
        Others,
        OPPO_R9s,
        OPPO_A57,
        OPPO_A57_Pilipinas,
        OPPO_R11,
        OPPO_R9sPlus,
        OPPO_a37,
        VIVO_Y66,
        VIVO_X7,
        VIVO_X9,
        OPPO_A59s,
        VIVO_x20a,
        OPPO_R17,
        OPPO_R11S,
        OPPO_A5,
        OPPO_R15,
        VIVO_X21,
        ELE_AL00
    }

    public interface MTRtEffectListener {
        boolean face2DReconstruct(int i2, int i3, long j2, int i5, int i10, float f2, float f10);

        boolean face3DReconstruct(int i2, int i3, int i5, int i10, long j2, boolean z12, boolean z13);

        void loadConfigFinish(boolean z12, String str);

        void onError(int i2, String str);

        void screenCapture(boolean z12);
    }

    public static class RtEffectConfig {
        // Inlined from com.meitu.mtmvcore...ApplicationThread.DEFAULT_WIDTH/HEIGHT:
        // only a default display rect; actual frame size flows through renderToTexture.
        private static final int DEFAULT_VIEW_WIDTH = 1080;
        private static final int DEFAULT_VIEW_HEIGHT = 1920;
        public Rect displayViewRect = new Rect(0, 0, DEFAULT_VIEW_WIDTH, DEFAULT_VIEW_HEIGHT);
        public MTFilterScaleType previewRatioType = MTFilterScaleType.Filter_Scale_16_9;
        public float filterAlpha = 0.8f;
        public boolean isFrontCamera = true;
        public MLabRtEffectFrameType frameType = MLabRtEffectFrameType.MLabRtEffectFrameType_VideoFrame;
        public PointF focusPoint = new PointF(0.5f, 0.5f);
        public float ISO = 50.0f;
        public float ambianceAlpha = 0.0f;
        public float saturationAlpha = 0.0f;
        public float GrainAlpha = 0.0f;
        public boolean bNeedCompactReturnData = true;
        public float fEyeVisMinValue = 0.9f;
    }

    public enum RtEffectExternDataType {
        kExternDataType_UnKnown,
        kExternDataType_Common1,
        kExternDataType_Common2,
        kExternDataType_Common3,
        kExternDataType_NevusMask,
        kExternDataType_SkinMask,
        kExternDataType_FleckMask
    }

    public enum RtEffectFeatureType {
        kEffectFeatureType_UnKnown,
        kEffectFeatureType_AutoShinyClean,
        kEffectFeatureType_Details
    }

    public static class RtEffectMaskTexture {
        public int bodyMaskTexture;
        public int facialContourMaskTexture;
        public int fleckFlawMaskTexture;
        public int hairMaskTexture;
        public int inputImageNevusMaskTexture;
        public int skinMaskTexture;
        public int skinMaskTextureHeight;
        public int skinMaskTextureWidth;
    }

    public MTRtEffectRender(MLabRtEffectType mLabRtEffectType, MTRTDevicePlatformType mTRTDevicePlatformType) {
        this.nativeInstance = 0L;
        try {
            this.nativeInstance = nCreate(mLabRtEffectType.ordinal(), mTRTDevicePlatformType.ordinal());
        } catch (UnsatisfiedLinkError unused) {
            MTRtEffectConfigJNI.loadLibrary();
            this.nativeInstance = nCreate(mLabRtEffectType.ordinal(), mTRTDevicePlatformType.ordinal());
        }
        for (int i2 = 0; i2 < 10; i2++) {
            this.mAnattaParameterForFace[i2] = new AnattaParameter();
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

    private native long nCreate(int i2, int i3);

    private native void nEnableFramebufferReads(long j2, boolean z12);

    private native void nFinalizer(long j2);

    private native void nGetAnattaParameter(long j2, AnattaParameter anattaParameter);

    private native void nGetAnattaParameterForFace(long j2, AnattaParameter[] anattaParameterArr);

    private native void nGetCommonParameter(long j2, CommonParameter commonParameter);

    private native float nGetDarkAlpha(long j2);

    private static native float[] nGetFaceLandmark2D_Update(long j2, int i2);

    private native float nGetFaceLum(long j2);

    private native boolean nGetHasFaceLandmark2D_Update(long j2, int i2);

    private native boolean nGetIsNeedBodySegment(long j2);

    private native boolean nGetIsNeedFaceDetector(long j2);

    private native boolean nGetIsNeedRunCompactBeautyBlurData(long j2);

    private native float nGetOtherLum(long j2);

    private native void nGetRtEffectConfig(long j2, RtEffectConfig rtEffectConfig);

    private native boolean nGetRtEffectDataRequire(long j2, int i2);

    private native void nGetRtEffectMaskTexture(long j2, RtEffectMaskTexture rtEffectMaskTexture);

    private native int nGetSkinSmoothType(long j2);

    private native void nInit(long j2);

    private native boolean nLoadBeautyConfig(long j2, String str);

    private native boolean nLoadReshapeConfig(long j2, String str);

    private native void nRelease(long j2);

    private static native void nReleaseCompactBeautyData(long j2, long j3);

    private native int nRenderToOutTexture(long j2, int i2, int i3, int i5, int i10, int i12, int i13);

    private native int nRenderToRegionTexture(long j2, int i2, int i3, int i5, float f2);

    private native void nResetAnattaParameter(long j2);

    private native long nRunCompactBeautyData(long j2, ByteBuffer byteBuffer, int i2, int i3, int i5);

    private native void nSetAnattaParameter(long j2, AnattaParameter anattaParameter);

    private native void nSetAnattaParameterForFace(long j2, AnattaParameter[] anattaParameterArr);

    private native void nSetBodyMaskData(long j2, byte[] bArr, int i2, int i3);

    private native void nSetBodySegmentDataWithBytebuffer(long j2, ByteBuffer byteBuffer, int i2, int i3, int i5, int i10);

    private native void nSetBodyTexture(long j2, int i2, int i3, int i5);

    private native void nSetCommonParameter(long j2, CommonParameter commonParameter);

    private native void nSetCompactBeautyData(long j2, long j3);

    private native void nSetDataRequireLevel(long j2, int i2);

    private native void nSetDeviceGrade(long j2, int i2);

    private native void nSetDeviceOrientation(long j2, int i2);

    private native void nSetDodgeBurnDeviceType(long j2, int i2);

    private native void nSetDodgeBurnEffectType(long j2, int i2);

    private native void nSetExternalData(long j2, ByteBuffer byteBuffer, int i2, int i3, int i5, int i10, int i12);

    private native void nSetExternalTexture(long j2, int i2, int i3, int i5, int i10, int i12);

    private native void nSetFace2DStructData(long j2, int i2, int i3, int i5, long j3, long j5, int i10, long j10, long j12);

    private native void nSetFace3DStructData(long j2, int i2, int i3, int i5, long j3, long j5, int i10, long j10, long j12, long j13);

    private native void nSetFaceData(long j2, long j3);

    private native boolean nSetFilterStatusAtIndex(long j2, boolean z12, int i2);

    private native boolean nSetFilterStatusAtName(long j2, boolean z12, String str);

    private native void nSetHairSegmentData(long j2, ByteBuffer byteBuffer, int i2, int i3);

    private native void nSetImagePixelsData(long j2, byte[] bArr, int i2, int i3, int i5, int i10, int i12);

    private native void nSetImageWithByteBuffer(long j2, ByteBuffer byteBuffer, int i2, int i3, int i5, int i10, int i12);

    private native void nSetIsNeedShadowDarkAlpha(long j2, boolean z12);

    private native void nSetMTRtEffectListener(long j2, MTRtEffectListener mTRtEffectListener);

    private native void nSetNeedHookPMS(long j2, boolean z12);

    private native void nSetNeedSeparateFaceIndex(long j2, boolean z12);

    private native void nSetNevusMaskTexture(long j2, int i2, int i3, int i5);

    private native void nSetRtEffectConfig(long j2, RtEffectConfig rtEffectConfig);

    private native void nSetRtEffectMaskTexture(long j2, RtEffectMaskTexture rtEffectMaskTexture);

    private native void nSetSkinBlanceModelPath(long j2, String str);

    private native void nSetSkinSegmentData(long j2, ByteBuffer byteBuffer, int i2, int i3);

    private native void nUpdateDataRequire(long j2);

    private void releaseCompactBeautyDataArrayList() {
        synchronized (this.mCompactBeautyBlurDataList) {
            Iterator<Long> it2 = this.mCompactBeautyBlurDataList.iterator();
            while (it2.hasNext()) {
                nReleaseCompactBeautyData(this.nativeInstance, it2.next().longValue());
            }
            this.mCompactBeautyBlurDataList.clear();
        }
    }

    public void activeEffect() {
        nActiveEffect(this.nativeInstance);
    }

    public void enableFramebufferReads(boolean z12) {
        nEnableFramebufferReads(this.nativeInstance, z12);
    }

    protected void finalize() throws Throwable {
        if (this.mCompactBeautyBlurDataList.size() > 0) {
            Log.e("wfc", "MTRtEffectRender finalize: mCompactBeautyBlurDataList size: " + this.mCompactBeautyBlurDataList.size());
        }
        try {
            nFinalizer(this.nativeInstance);
        } finally {
            super.finalize();
        }
    }

    public void flushAnattaParameter() {
        nSetAnattaParameter(this.nativeInstance, this.mAnattaParameter);
    }

    public void flushCommonParameter() {
        nSetCommonParameter(this.nativeInstance, this.mCommonParameter);
    }

    public void flushRtEffectConfig() {
        nSetRtEffectConfig(this.nativeInstance, this.mRtEffectConfig);
    }

    public void flushRtEffectMaskTexture() {
        nSetRtEffectMaskTexture(this.nativeInstance, this.mRtEffectMaskTexture);
    }

    public AnattaParameter getAnattaParameter() {
        nGetAnattaParameter(this.nativeInstance, this.mAnattaParameter);
        return this.mAnattaParameter;
    }

    public AnattaParameter[] getAnattaParameterForFace() {
        nGetAnattaParameterForFace(this.nativeInstance, this.mAnattaParameterForFace);
        return this.mAnattaParameterForFace;
    }

    public CommonParameter getCommonParameter() {
        nGetCommonParameter(this.nativeInstance, this.mCommonParameter);
        return this.mCommonParameter;
    }

    public float getDarkAlpha() {
        return nGetDarkAlpha(this.nativeInstance);
    }

    public PointF[] getFaceLandmark2D_Update(int i2) {
        float[] fArrNGetFaceLandmark2D_Update = nGetFaceLandmark2D_Update(this.nativeInstance, i2);
        if (fArrNGetFaceLandmark2D_Update == null || fArrNGetFaceLandmark2D_Update.length <= 0) {
            return null;
        }
        PointF[] pointFArr = new PointF[fArrNGetFaceLandmark2D_Update.length / 2];
        for (int i3 = 0; i3 < fArrNGetFaceLandmark2D_Update.length / 2; i3++) {
            pointFArr[i3] = new PointF();
            int i5 = i3 * 2;
            pointFArr[i3].x = fArrNGetFaceLandmark2D_Update[i5];
            pointFArr[i3].y = fArrNGetFaceLandmark2D_Update[i5 + 1];
        }
        return pointFArr;
    }

    public float getFaceLum() {
        return nGetFaceLum(this.nativeInstance);
    }

    public boolean getHasFaceLandmark2D_Update(int i2) {
        return nGetHasFaceLandmark2D_Update(this.nativeInstance, i2);
    }

    public float getOtherLum() {
        return nGetOtherLum(this.nativeInstance);
    }

    public RtEffectConfig getRtEffectConfig() {
        return this.mRtEffectConfig;
    }

    public boolean getRtEffectDataRequire(int i2) {
        return nGetRtEffectDataRequire(this.nativeInstance, i2);
    }

    public RtEffectMaskTexture getRtEffectMaskTexture() {
        return this.mRtEffectMaskTexture;
    }

    public int getSkinSmoothType() {
        return nGetSkinSmoothType(this.nativeInstance);
    }

    public void init() {
        nInit(this.nativeInstance);
    }

    public boolean isNeedBodySegmentDetector() {
        return nGetIsNeedBodySegment(this.nativeInstance);
    }

    public boolean isNeedCompactBeautyBlurData() {
        return nGetIsNeedRunCompactBeautyBlurData(this.nativeInstance);
    }

    public boolean isNeedFaceDetector() {
        return nGetIsNeedFaceDetector(this.nativeInstance);
    }

    public boolean loadBeautyConfig(String str) {
        return nLoadBeautyConfig(this.nativeInstance, str);
    }

    public boolean loadReshapeConfig(String str) {
        return nLoadReshapeConfig(this.nativeInstance, str);
    }

    public void release() {
        releaseCompactBeautyDataArrayList();
        nRelease(this.nativeInstance);
    }

    public void renderToRegionTexture(RtEffectFeatureType rtEffectFeatureType, int i2, int i3, float f2) {
        nRenderToRegionTexture(this.nativeInstance, rtEffectFeatureType.ordinal(), i2, i3, f2);
    }

    @WorkerThread
    public int renderToTexture(int i2, int i3, int i5, int i10, int i12, int i13) {
        return nRenderToOutTexture(this.nativeInstance, i2, i3, i5, i10, i12, i13);
    }

    public void resetAnattaParameter() {
        nResetAnattaParameter(this.nativeInstance);
    }

    public long runCompactBeautyData(ByteBuffer byteBuffer, int i2, int i3, int i5, int i10) {
        long jNRunCompactBeautyData = nRunCompactBeautyData(this.nativeInstance, byteBuffer, i2, i3, i5);
        synchronized (this.mCompactBeautyBlurDataList) {
            this.mCompactBeautyBlurDataList.add(Long.valueOf(jNRunCompactBeautyData));
        }
        return jNRunCompactBeautyData;
    }

    public void setAnattaParameterForFace() {
        nSetAnattaParameterForFace(this.nativeInstance, this.mAnattaParameterForFace);
    }

    public void setBodyMaskData(byte[] bArr, int i2, int i3) {
        nSetBodyMaskData(this.nativeInstance, bArr, i2, i3);
    }

    public void setBodySegmentDataWithBytebuffer(ByteBuffer byteBuffer, int i2, int i3, int i5, int i10) {
        nSetBodySegmentDataWithBytebuffer(this.nativeInstance, byteBuffer, i2, i3, i5, i10);
    }

    @WorkerThread
    public void setBodyTexture(int i2, int i3, int i5) {
        nSetBodyTexture(this.nativeInstance, i2, i3, i5);
    }

    public void setCompactBeautyData(long j2) {
        synchronized (this.mCompactBeautyBlurDataList) {
            if (this.mCompactBeautyBlurDataList.contains(Long.valueOf(j2))) {
                int iIndexOf = this.mCompactBeautyBlurDataList.indexOf(Long.valueOf(j2));
                if (iIndexOf > 0) {
                    ArrayList<Long> arrayList = new ArrayList<>();
                    for (int i2 = 0; i2 < iIndexOf; i2++) {
                        long jLongValue = this.mCompactBeautyBlurDataList.get(i2).longValue();
                        arrayList.add(Long.valueOf(jLongValue));
                        nReleaseCompactBeautyData(this.nativeInstance, jLongValue);
                    }
                    this.mCompactBeautyBlurDataList.removeAll(arrayList);
                }
                this.mCompactBeautyBlurDataList.remove(Long.valueOf(j2));
            } else {
                j2 = 0;
            }
        }
        nSetCompactBeautyData(this.nativeInstance, j2);
    }

    public void setDataRequireLevel(int i2) {
        nSetDataRequireLevel(this.nativeInstance, i2);
    }

    public void setDeviceGrade(DeviceGrade deviceGrade) {
        nSetDeviceGrade(this.nativeInstance, deviceGrade.ordinal());
    }

    public void setDeviceOrientation(int i2) {
        nSetDeviceOrientation(this.nativeInstance, i2);
    }

    public void setDodgeBurnDeviceType(int i2) {
        nSetDodgeBurnDeviceType(this.nativeInstance, i2);
    }

    public void setDodgeBurnEffectType(int i2) {
        nSetDodgeBurnEffectType(this.nativeInstance, i2);
    }

    public void setExternalData(ByteBuffer byteBuffer, int i2, int i3, RtEffectExternDataType rtEffectExternDataType) {
        setExternalData(byteBuffer, i2, i3, rtEffectExternDataType, 0);
    }

    public void setExternalData(ByteBuffer byteBuffer, int i2, int i3, RtEffectExternDataType rtEffectExternDataType, int i5) {
        setExternalData(byteBuffer, i2, i3, rtEffectExternDataType, i5, 0);
    }

    public void setExternalData(ByteBuffer byteBuffer, int i2, int i3, RtEffectExternDataType rtEffectExternDataType, int i5, int i10) {
        int code = externTypeCode(rtEffectExternDataType);
        if (code <= 0) {
            return;
        }
        nSetExternalData(this.nativeInstance, byteBuffer, i2, i3, code, i5, i10);
    }

    public void setExternalTexture(int i2, int i3, int i5, RtEffectExternDataType rtEffectExternDataType, int i10) {
        int code = externTypeCode(rtEffectExternDataType);
        if (code <= 0) {
            return;
        }
        nSetExternalTexture(this.nativeInstance, i2, i3, i5, code, i10);
    }

    public void setExternalTexture(ByteBuffer byteBuffer, int i2, int i3, RtEffectExternDataType rtEffectExternDataType) {
        setExternalData(byteBuffer, i2, i3, rtEffectExternDataType, 0);
    }

    /** Identity mapping: enum ordinal is the native data type code; UnKnown is rejected. */
    private static int externTypeCode(RtEffectExternDataType type) {
        int code = type.ordinal();
        if (code <= 0) {
            Log.e(TAG, "setExternalData: dataType = " + type);
            return -1;
        }
        return code;
    }

    public void setFace2DStructData(int i2, int i3, int i5, long j2, long j3, int i10, long j5, long j10) {
        nSetFace2DStructData(this.nativeInstance, i2, i3, i5, j2, j3, i10, j5, j10);
    }

    public void setFace3DStructData(int i2, int i3, int i5, long j2, long j3, int i10, long j5, long j10, long j12) {
        nSetFace3DStructData(this.nativeInstance, i2, i3, i5, j2, j3, i10, j5, j10, j12);
    }

    public void setFaceData(MTRtEffectFaceData mTRtEffectFaceData) {
        nSetFaceData(this.nativeInstance, mTRtEffectFaceData != null ? mTRtEffectFaceData.nativeInstance() : 0L);
    }

    public void setFilterStatusAtIndex(boolean z12, int i2) {
        nSetFilterStatusAtIndex(this.nativeInstance, z12, i2);
    }

    public void setFilterStatusAtName(boolean z12, String str) {
        nSetFilterStatusAtName(this.nativeInstance, z12, str);
    }

    public void setHairSegmentData(ByteBuffer byteBuffer, int i2, int i3) {
        nSetHairSegmentData(this.nativeInstance, byteBuffer, i2, i3);
    }

    public void setImagePixelsData(byte[] bArr, int i2, int i3, int i5, int i10, int i12) {
        nSetImagePixelsData(this.nativeInstance, bArr, i2, i3, i5, i10, i12);
    }

    public void setImageWithByteBuffer(ByteBuffer byteBuffer, int i2, int i3, int i5, int i10, int i12) {
        nSetImageWithByteBuffer(this.nativeInstance, byteBuffer, i2, i3, i5, i10, i12);
    }

    public void setIsNeedShadowDarkAlpha(boolean z12) {
        nSetIsNeedShadowDarkAlpha(this.nativeInstance, z12);
    }

    public void setNeedHookPMS(boolean z12) {
        nSetNeedHookPMS(this.nativeInstance, z12);
    }

    public void setNeedSeparateFaceIndex(boolean z12) {
        nSetNeedSeparateFaceIndex(this.nativeInstance, z12);
    }

    @WorkerThread
    public void setNevusMaskTexture(int i2, int i3, int i5) {
        nSetNevusMaskTexture(this.nativeInstance, i2, i3, i5);
    }

    public void setRtEffectListener(MTRtEffectListener mTRtEffectListener) {
        this.mRtEffectListener = mTRtEffectListener;
        nSetMTRtEffectListener(this.nativeInstance, mTRtEffectListener);
    }

    public void setSkinBlanceModelPath(String str) {
        nSetSkinBlanceModelPath(this.nativeInstance, str);
    }

    public void setSkinSegmentData(ByteBuffer byteBuffer, int i2, int i3) {
        nSetSkinSegmentData(this.nativeInstance, byteBuffer, i2, i3);
    }

    public void updateDataRequire() {
        nUpdateDataRequire(this.nativeInstance);
    }
}
