package com.android.systemui.faceisland;

/** 保留认证结束的原因，避免把取消和普通收尾画成识别失败。 */
enum FaceIslandAuthStopReason {
    FAILED, ERROR, CANCELLED, STOPPED;

    /** FaceManager 沿用系统生物识别错误码，5 和 10 分别为系统及用户取消。 */
    static FaceIslandAuthStopReason fromError(int code) {
        return code == 5 || code == 10 ? CANCELLED : ERROR;
    }
}
