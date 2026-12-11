package com.android.systemui.faceisland;

/** 动态光环档按解锁来源选择循环素材，其余档沿用原有的一次性成功动画资源。 */
final class FaceIslandSuccessAsset {
    /** 项目自制的循环素材，随模块打包。 */
    static final String FACE_LOOP = "loop_face_ring";
    static final String FINGERPRINT_LOOP = "loop_fingerprint";

    private FaceIslandSuccessAsset() {
    }

    static String forSource(boolean fingerprint) {
        return fingerprint ? FINGERPRINT_LOOP : FACE_LOOP;
    }

    static boolean isLoopAsset(String resourceName) {
        return FACE_LOOP.equals(resourceName) || FINGERPRINT_LOOP.equals(resourceName);
    }
}
