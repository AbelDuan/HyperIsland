package com.android.systemui.faceisland;

/** 保存过程动画的衔接点；不决定认证是否成功或系统是否退锁。 */
public final class FaceIslandVisualTimeline {
    private int mode = FaceIslandMotion.PHASE_IDLE;
    private long scanEpoch = -1, resumeAt = -1, returnAt = -1;
    private double yawOffset;
    private FaceIslandMotion.Frame origin, next;
    private boolean successCompleted;

    /** 清除上一周期的所有绘制姿态。 */
    public void reset() {
        mode = FaceIslandMotion.PHASE_IDLE;
        scanEpoch = resumeAt = returnAt = -1;
        yawOffset = 0.0;
        origin = next = null;
        successCompleted = false;
    }

    /** 实际启动认证时接入扫描，回框尚未结束时沿用当前画面。 */
    public void start(long now) {
        int before = phase(now);
        FaceIslandMotion.Frame beforeFrame = base(now);
        FaceIslandMotion.Frame afterFrame = base(now + 1);
        reset();
        mode = FaceIslandMotion.PHASE_SCANNING;
        if (before == FaceIslandMotion.PHASE_RETURNING || before == FaceIslandMotion.PHASE_SCANNING) {
            origin = beforeFrame;
            next = afterFrame;
            resumeAt = now;
            scanEpoch = now - FaceIslandMotion.SCAN_INTRO_MS;
            yawOffset = origin.yaw - 2.0 * Math.PI * FaceIslandMotion.SCAN_INTRO_MS
                    / FaceIslandMotion.SCAN_CYCLE_MS;
        } else {
            scanEpoch = now;
        }
    }

    /** 第一次实际显示时重设普通起步；重试衔接不能跳回固定首帧。 */
    public void visible(long now) {
        if (mode == FaceIslandMotion.PHASE_SCANNING && resumeAt < 0) scanEpoch = now;
    }

    /** 只有已显示的扫描才收尾；重复停止保持原来的回框起点。 */
    public void stop(long now, boolean wasVisible) {
        if (mode != FaceIslandMotion.PHASE_SCANNING) return;
        if (!wasVisible) { reset(); return; }
        FaceIslandMotion.Frame before = base(now), after = base(now + 1);
        origin = before;
        next = after;
        returnAt = now;
        mode = FaceIslandMotion.PHASE_RETURNING;
    }

    public long returnStartMs() { return returnAt; }

    /** 手动画面隐藏的时长只平移视觉时钟，系统认证及退出时间另行保存。 */
    public void shiftTimes(long durationMs) {
        if (scanEpoch >= 0) scanEpoch += durationMs;
        if (resumeAt >= 0) resumeAt += durationMs;
        if (returnAt >= 0) returnAt += durationMs;
    }

    public int phase(long now) {
        if (successCompleted) return FaceIslandMotion.PHASE_SUCCESS_HOLD;
        if (mode == FaceIslandMotion.PHASE_RETURNING && now - returnAt >= FaceIslandMotion.RETURN_MS)
            return FaceIslandMotion.PHASE_IDLE;
        return mode;
    }

    /** 指纹等已确认直达结果需要立即显示最终成功图标。 */
    public void completeSuccess() {
        successCompleted = true;
    }

    /** 成功之前采样原过程，成功之后从同一过程的对应姿态平滑接出。 */
    public FaceIslandMotion.Frame sample(boolean success, long successAt, long now) {
        if (!success) return base(now);
        if (successCompleted) {
            return FaceIslandMotion.sample(FaceIslandMotion.PHASE_SUCCESS_HOLD,
                    true, -1L, -1L, now);
        }
        if (now < successAt) return base(now);
        return FaceIslandMotion.sampleSuccessFrom(base(successAt), base(successAt + 1), successAt, now);
    }

    private FaceIslandMotion.Frame base(long now) {
        if (mode == FaceIslandMotion.PHASE_RETURNING) {
            return FaceIslandMotion.sampleReturn(origin, next, returnAt, now);
        }
        if (mode != FaceIslandMotion.PHASE_SCANNING) {
            return FaceIslandMotion.sample(FaceIslandMotion.PHASE_IDLE, false, -1, -1, now);
        }
        FaceIslandMotion.Frame target = FaceIslandMotion.sampleScan(scanEpoch, now, yawOffset);
        if (resumeAt < 0 || now - resumeAt >= FaceIslandMotion.RESUME_MS) return target;
        return FaceIslandMotion.sampleResume(origin, next,
                FaceIslandMotion.sampleScan(scanEpoch, resumeAt, yawOffset),
                FaceIslandMotion.sampleScan(scanEpoch, resumeAt + 1, yawOffset), target, resumeAt, now);
    }
}
