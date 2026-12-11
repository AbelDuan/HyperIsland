package com.android.systemui.faceisland;

/** 独立保存笑脸中岛的视觉时间，使用与超级岛相同的逐帧运动计算。 */
final class FaceIslandMiddleFaceTimeline {
    private static final double SCAN_START_YAW_OFFSET = -2.0 * Math.PI
            * FaceIslandMotion.SCAN_INTRO_MS / FaceIslandMotion.SCAN_CYCLE_MS;
    /** 不可变播放快照，跨窗口恢复时从保存的位置继续。 */
    static final class Snapshot {
        final int phase;
        final long positionMs;
        final boolean playing;
        final FaceIslandMotion.Frame origin, next;

        private Snapshot(int phase, long positionMs, boolean playing,
                FaceIslandMotion.Frame origin, FaceIslandMotion.Frame next) {
            this.phase = phase;
            this.positionMs = positionMs;
            this.playing = playing;
            this.origin = origin;
            this.next = next;
        }

        static Snapshot scanning() {
            return new Snapshot(FaceIslandMotion.PHASE_SCANNING, 0, true, null, null);
        }

        static Snapshot result(boolean success) {
            return new Snapshot(success ? FaceIslandMotion.PHASE_SUCCESS_HOLD : FaceIslandMotion.PHASE_IDLE,
                    0, false, null, null);
        }
    }

    private int phase;
    private long positionMs;
    private long startedAt = -1;
    private FaceIslandMotion.Frame origin, next;

    FaceIslandMiddleFaceTimeline() {
        this(Snapshot.scanning());
    }

    FaceIslandMiddleFaceTimeline(Snapshot snapshot) {
        phase = snapshot.phase;
        positionMs = snapshot.positionMs;
        origin = snapshot.origin;
        next = snapshot.next;
    }

    /** 首帧就绪或切回中岛时启动自己的视觉时钟。 */
    void resume(long now) {
        if (startedAt < 0 && (phase == FaceIslandMotion.PHASE_SCANNING || remainingMs(now) > 0)) {
            startedAt = now;
        }
    }

    /** 收起前固定当前画面，后续回收只改变容器几何与透明度。 */
    void pause(long now) {
        positionMs = position(now);
        startedAt = -1;
    }

    /** 一个扫描请求只消费一次结果，过渡沿用当前姿态及其速度。 */
    boolean showResult(boolean success, long now) {
        if (phase != FaceIslandMotion.PHASE_SCANNING) return false;
        origin = frame(now);
        next = frame(now + 1);
        phase = success ? FaceIslandMotion.PHASE_SUCCESS_TRANSITION : FaceIslandMotion.PHASE_RETURNING;
        positionMs = 0;
        startedAt = now;
        return true;
    }

    FaceIslandMotion.Frame frame(long now) {
        long elapsed = position(now);
        switch (phase) {
            case FaceIslandMotion.PHASE_SCANNING:
                // 中岛从完整光环起步，抵消起步时间对应的相位后从零度开始旋转。
                return FaceIslandMotion.sampleScan(0, elapsed + FaceIslandMotion.SCAN_INTRO_MS,
                        SCAN_START_YAW_OFFSET);
            case FaceIslandMotion.PHASE_SUCCESS_TRANSITION:
                return FaceIslandMotion.sampleSuccessFrom(origin, next, 0, elapsed);
            case FaceIslandMotion.PHASE_RETURNING:
                return FaceIslandMotion.sampleReturn(origin, next, 0, elapsed);
            default:
                return FaceIslandMotion.sample(phase, phase == FaceIslandMotion.PHASE_SUCCESS_HOLD,
                        -1, -1, 0);
        }
    }

    Snapshot snapshot(long now) {
        return snapshot(now, isAnimating(now));
    }

    Snapshot snapshot(long now, boolean playing) {
        return new Snapshot(frame(now).phase, position(now), playing, origin, next);
    }

    boolean isAnimating(long now) {
        return startedAt >= 0 && (phase == FaceIslandMotion.PHASE_SCANNING || remainingMs(now) > 0);
    }

    long remainingMs(long now) {
        long duration;
        if (phase == FaceIslandMotion.PHASE_SUCCESS_TRANSITION) duration = FaceIslandMotion.SUCCESS_TOTAL_MS;
        else if (phase == FaceIslandMotion.PHASE_RETURNING) duration = FaceIslandMotion.RETURN_MS;
        else return 0;
        return Math.max(0, duration - position(now));
    }

    private long position(long now) {
        return positionMs + (startedAt < 0 ? 0 : Math.max(0, now - startedAt));
    }
}
