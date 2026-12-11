package com.android.systemui.faceisland;

/** 一帧绘制所需的只读快照，不保存任何凭据或认证令牌。 */
public final class FaceIslandSnapshot {
    public final long cycle, round, viewGen, nowMs, scanStartMs, successStartMs,
            returnStartMs;
    public final int phase;
    public final boolean faceSuccess;
    public final String source;
    public final FaceIslandMotion.Frame frame;
    public final FaceIslandFingerprintMotion.Sample fingerprint;
    public FaceIslandSnapshot(FaceIslandState state, long now) {
        this(state.cycle, state.round, state.viewGen, now, state.scanStartMs,
                state.successStartMs, state.visual.returnStartMs(), state.phase(now),
                state.faceSuccess, state.source, state.frame(now), state.fingerprintFrame(now));
    }

    /** 从独立认证场景生成绘制快照，所有认证判断由所属控制器完成。 */
    public FaceIslandSnapshot(long cycle, long round, long viewGen, long nowMs,
            long scanStartMs, long successStartMs, long returnStartMs, int phase,
            boolean faceSuccess, String source, FaceIslandMotion.Frame frame) {
        this(cycle, round, viewGen, nowMs, scanStartMs, successStartMs, returnStartMs,
                phase, faceSuccess, source, frame, null);
    }

    /** 指纹结果附带共用时间线的采样，视图重建沿用同一进度。 */
    public FaceIslandSnapshot(long cycle, long round, long viewGen, long nowMs,
            long scanStartMs, long successStartMs, long returnStartMs, int phase,
            boolean faceSuccess, String source, FaceIslandMotion.Frame frame,
            FaceIslandFingerprintMotion.Sample fingerprint) {
        this.cycle = cycle;
        this.round = round;
        this.viewGen = viewGen;
        this.nowMs = nowMs;
        this.scanStartMs = scanStartMs;
        this.successStartMs = successStartMs;
        this.returnStartMs = returnStartMs;
        this.phase = phase;
        this.faceSuccess = faceSuccess;
        this.source = source;
        this.frame = frame;
        this.fingerprint = fingerprint;
    }
}
