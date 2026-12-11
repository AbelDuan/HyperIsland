package com.android.systemui.faceisland;

/** 保存单次指纹成功的可见起点，并采样锁梁、旧图形和纹理展开进度。 */
public final class FaceIslandFingerprintMotion {
    public static final long DURATION_MS = 320L;
    private static final long MIN_TRANSITION_MS = 100L;
    private static final long FINAL_FRAME_MS = 16L;
    private FaceIslandMotion.Frame origin, next;
    private boolean hadVisible;
    private long resultAtMs = -1L, startAtMs = -1L, endAtMs = -1L;
    private double initialLockOffset, lastProgress;

    /** 左右绘制器共用的指纹单帧结果，结果身份始终使用原始成功时间。 */
    public static final class Sample {
        public final FaceIslandMotion.Frame frame, previousFrame;
        public final double previousAlpha, progress, lockOffsetX;
        public final long resultAtMs;
        public final boolean started;

        private Sample(FaceIslandMotion.Frame frame, FaceIslandMotion.Frame previousFrame,
                double previousAlpha, double progress, double lockOffsetX,
                long resultAtMs, boolean started) {
            this.frame = frame;
            this.previousFrame = previousFrame;
            this.previousAlpha = previousAlpha;
            this.progress = progress;
            this.lockOffsetX = lockOffsetX;
            this.resultAtMs = resultAtMs;
            this.started = started;
        }
    }

    /** 清理旧周期或旧尝试的指纹结果。 */
    public void reset() {
        origin = next = null;
        hadVisible = false;
        resultAtMs = startAtMs = endAtMs = -1L;
        initialLockOffset = lastProgress = 0.0;
    }

    public boolean isActive() { return origin != null; }

    /** 成功被接受时保存旧画面，播放起点由真实视图首次可见确定。 */
    public void begin(FaceIslandMotion.Frame before, FaceIslandMotion.Frame after,
            boolean wasVisible, long acceptedAtMs, long now, long returnStartMs) {
        reset();
        hadVisible = wasVisible;
        origin = wasVisible ? before : FaceIslandMotion.sample(
                FaceIslandMotion.PHASE_IDLE, false, -1L, -1L, now);
        next = wasVisible ? after : origin;
        resultAtMs = acceptedAtMs;
        initialLockOffset = wasVisible && before.phase == FaceIslandMotion.PHASE_RETURNING
                ? FaceIslandMotion.failureShakeOffset(returnStartMs, now) : 0.0;
    }

    /** 只启动一次，首次显示过晚时按当前关闭期限压缩过渡。 */
    public void onVisible(long now, long closeAtMs) {
        if (!isActive() || startAtMs >= 0L) return;
        startAtMs = now;
        long budget = closeAtMs < 0L ? DURATION_MS : Math.max(0L, closeAtMs - now - FINAL_FRAME_MS);
        endAtMs = now + (budget < MIN_TRANSITION_MS ? 0L : Math.min(DURATION_MS, budget));
    }

    /** 隐藏期间平移视觉时间，真实成功时间及场景关闭期限继续生效。 */
    public void shiftTimes(long durationMs) {
        if (startAtMs < 0L) return;
        long duration = Math.max(0L, durationMs);
        startAtMs += duration;
        endAtMs += duration;
    }

    /** 对同一结果采样，提前到达的退出期限只会让当前过渡加速。 */
    public Sample sample(long now, long closeAtMs) {
        if (!isActive()) return null;
        if (startAtMs >= 0L && closeAtMs >= 0L) {
            endAtMs = Math.min(endAtMs, Math.max(startAtMs, closeAtMs - FINAL_FRAME_MS));
        }
        double progress = startAtMs < 0L ? 0.0 : endAtMs <= startAtMs ? 1.0
                : clamp((double) (now - startAtMs) / (endAtMs - startAtMs));
        progress = Math.max(lastProgress, progress);
        lastProgress = progress;
        double fade = smooth(progress * DURATION_MS / 120.0);
        double unlock = smooth(progress * DURATION_MS / 200.0);
        double shackle = origin.shackleAngle
                + (FaceIslandMotion.SHACKLE_OPEN_ANGLE - origin.shackleAngle) * unlock;
        FaceIslandMotion.Frame previous = coast(progress);
        int phase = progress >= 1.0 ? FaceIslandMotion.PHASE_SUCCESS_HOLD
                : FaceIslandMotion.PHASE_SUCCESS_TRANSITION;
        FaceIslandMotion.Frame frame = new FaceIslandMotion.Frame(phase,
                previous.shape, previous.yaw, previous.roll, previous.pitch,
                previous.projectionX, previous.trailAlpha, previous.glowAlpha,
                previous.highlightAlpha, previous.faceAlpha, shackle,
                previous.artworkRingAlpha, previous.projectionSettle, progress >= 1.0,
                previous.referenceAlpha, previous.ringAlpha);
        double glyphProgress = hadVisible ? clamp((progress * DURATION_MS - 40.0) / 280.0) : progress;
        return new Sample(frame, previous, hadVisible ? 1.0 - fade : 0.0,
                glyphProgress, initialLockOffset * (1.0 - fade), resultAtMs, startAtMs >= 0L);
    }

    private FaceIslandMotion.Frame coast(double progress) {
        double elapsed = Math.min(120.0, progress * DURATION_MS);
        double travel = elapsed - elapsed * elapsed / 240.0;
        return new FaceIslandMotion.Frame(origin.phase, origin.shape,
                origin.yaw + (next.yaw - origin.yaw) * travel,
                origin.roll + (next.roll - origin.roll) * travel,
                origin.pitch + (next.pitch - origin.pitch) * travel,
                origin.projectionX, origin.trailAlpha, origin.glowAlpha,
                origin.highlightAlpha, origin.faceAlpha, origin.shackleAngle,
                origin.artworkRingAlpha, origin.projectionSettle, origin.complete,
                origin.referenceAlpha, origin.ringAlpha);
    }

    private static double smooth(double value) {
        double t = clamp(value);
        return t * t * (3.0 - 2.0 * t);
    }

    private static double clamp(double value) { return Math.max(0.0, Math.min(1.0, value)); }
}
