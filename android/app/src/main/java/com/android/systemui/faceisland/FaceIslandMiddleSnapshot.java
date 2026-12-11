package com.android.systemui.faceisland;

import com.leon.superisland.module.RuntimeSettings;

/** 保存中岛素材及播放位置，窗口销毁后仍可按同一请求恢复。 */
final class FaceIslandMiddleSnapshot {
    static final String SCAN = "applock_face_start";
    static final String SUCCESS = "applock_face_success_scan";
    static final String FAILURE = "applock_face_error";
    static final String SOURCE_FINGERPRINT = "FINGERPRINT";
    static final String SOURCE_FACE = "FACE";
    final String resource;
    final String source;
    final float progress, speed;
    final boolean looping, playing;
    final FaceIslandMiddleFaceTimeline.Snapshot face;

    FaceIslandMiddleSnapshot(String resource, float progress, float speed, boolean looping, boolean playing) {
        this(resource, progress, speed, looping, playing, null, SOURCE_FACE);
    }

    private FaceIslandMiddleSnapshot(String resource, float progress, float speed, boolean looping,
            boolean playing, FaceIslandMiddleFaceTimeline.Snapshot face, String source) {
        this.resource = resource;
        this.source = SOURCE_FINGERPRINT.equals(source) ? SOURCE_FINGERPRINT : SOURCE_FACE;
        this.progress = Float.isFinite(progress) ? Math.max(0, Math.min(1, progress)) : 0;
        this.speed = Float.isFinite(speed) && speed > 0 ? speed : 1;
        this.looping = looping;
        this.playing = playing;
        this.face = face;
    }

    /** 按解锁来源返回成功素材；dynamicLoop 档使用对应来源的循环素材，其余档沿用原成功动画。 */
    static String successResource(String source) {
        return successResource(RuntimeSettings.isDynamicLoopGlyphMode(), source);
    }

    /** 预览按面板当前选项取素材，不受尚未应用的保存值影响。 */
    static String successResource(boolean dynamicLoop, String source) {
        if (!dynamicLoop) return SUCCESS;
        return FaceIslandSuccessAsset.forSource(SOURCE_FINGERPRINT.equals(source));
    }

    /** 循环素材按原生 60fps 播放，一次性素材保持原有 1.5 倍速。 */
    static float successSpeed(String resource) {
        return FaceIslandSuccessAsset.isLoopAsset(resource) ? 1f : 1.5f;
    }

    /** 保存代码绘制的人脸阶段、姿态与播放位置，同时提供通用的阶段标识。 */
    static FaceIslandMiddleSnapshot face(FaceIslandMiddleFaceTimeline.Snapshot snapshot) {
        boolean scanning = snapshot.phase == FaceIslandMotion.PHASE_SCANNING;
        boolean success = snapshot.phase == FaceIslandMotion.PHASE_SUCCESS_TRANSITION
                || snapshot.phase == FaceIslandMotion.PHASE_SUCCESS_HOLD;
        long duration = success ? FaceIslandMotion.SUCCESS_TOTAL_MS : FaceIslandMotion.RETURN_MS;
        float progress = snapshot.phase == FaceIslandMotion.PHASE_IDLE
                || snapshot.phase == FaceIslandMotion.PHASE_SUCCESS_HOLD ? 1 : snapshot.positionMs / (float) duration;
        return new FaceIslandMiddleSnapshot(scanning ? SCAN : success ? SUCCESS : FAILURE,
                progress, 1, scanning, snapshot.playing, snapshot, SOURCE_FACE);
    }

    static FaceIslandMiddleSnapshot scanning() {
        return scanning(SOURCE_FACE);
    }

    /** dynamicLoop 档扫描阶段直接用来源对应的循环素材，中途不换图。 */
    static FaceIslandMiddleSnapshot scanning(String source) {
        if (!RuntimeSettings.isDynamicLoopGlyphMode()) return new FaceIslandMiddleSnapshot(SCAN, 0, 1, true, true);
        return new FaceIslandMiddleSnapshot(successResource(source), 0, 1, true, true, null, source);
    }

    /** 直接从成功素材的开头播放，不显示扫描过程。 */
    static FaceIslandMiddleSnapshot successStarting() {
        return successStarting(SOURCE_FACE);
    }

    static FaceIslandMiddleSnapshot successStarting(String source) {
        return successStarting(RuntimeSettings.isDynamicLoopGlyphMode(), source);
    }

    static FaceIslandMiddleSnapshot successStarting(boolean dynamicLoop, String source) {
        FaceIslandMiddleFaceTimeline timeline = new FaceIslandMiddleFaceTimeline();
        timeline.showResult(true, 0);
        timeline.pause(0);
        FaceIslandMiddleFaceTimeline.Snapshot face = timeline.snapshot(0, true);
        String resource = successResource(dynamicLoop, source);
        return new FaceIslandMiddleSnapshot(resource, 0, successSpeed(resource), false, true, face, source);
    }

    /** 明确失败接管普通停止时从失败开头播放，不补播扫描。 */
    static FaceIslandMiddleSnapshot failureStarting() {
        FaceIslandMiddleFaceTimeline timeline = new FaceIslandMiddleFaceTimeline();
        timeline.showResult(false, 0);
        timeline.pause(0);
        FaceIslandMiddleFaceTimeline.Snapshot face = timeline.snapshot(0, true);
        return new FaceIslandMiddleSnapshot(FAILURE, 0, 1, false, true, face, SOURCE_FACE);
    }

    /** 隐藏期间收到终态时，恢复该结果的静止末帧。 */
    static FaceIslandMiddleSnapshot result(boolean success) {
        return result(success, SOURCE_FACE);
    }

    static FaceIslandMiddleSnapshot result(boolean success, String source) {
        if (!success) return new FaceIslandMiddleSnapshot(FAILURE, 1, 1, false, false, null, source);
        String resource = successResource(source);
        return new FaceIslandMiddleSnapshot(resource, 1, successSpeed(resource), false, false, null, source);
    }

    boolean scanningStage() {
        return SCAN.equals(resource) || (FaceIslandSuccessAsset.isLoopAsset(resource) && looping);
    }

    boolean successStage() { return resource.contains("success"); }
}
