package com.android.systemui.faceisland;

/** 纯 Java 面部解锁动画采样模型，不依赖 Android 绘制类。 */
public final class FaceIslandMotion {
    public static final int PHASE_CLOSED = 0;
    public static final int PHASE_IDLE = 1;
    public static final int PHASE_SCANNING = 2;
    public static final int PHASE_SUCCESS_TRANSITION = 3;
    public static final int PHASE_SUCCESS_HOLD = 4;
    public static final int PHASE_RETURNING = 5;

    public static final long SCAN_INTRO_MS = 400L;
    public static final long SCAN_CYCLE_MS = 1200L;
    public static final long RETURN_MS = 250L;
    public static final long FAILURE_SHAKE_DURATION_MS = RETURN_MS;
    public static final long RESUME_MS = 200L;
    public static final long SUCCESS_CONVERGE_MS = 420L;
    public static final long SUCCESS_TOTAL_MS = 800L;
    public static final long SHACKLE_START_MS = 420L;
    public static final long SHACKLE_DURATION_MS = 200L;
    public static final double SHACKLE_OPEN_ANGLE = -28.0;
    public static final long FACE_REVEAL_DURATION_MS = 320L;
    public static final long RING_SETTLE_DURATION_MS = 380L;

    private static final double TAU = Math.PI * 2.0;
    private static final double FAILURE_SHAKE_AMPLITUDE = 3.0;
    private static final double FAILURE_SHAKE_CYCLES = 2.0;
    private static final double SCAN_ANGULAR_SPEED = TAU / (SCAN_CYCLE_MS / 1000.0);
    private static final double MIN_PROJECTED_WIDTH = 0.000001;

    private FaceIslandMotion() {
    }

    /** 单帧绘制所需的几何姿态和透明度；角度单位为弧度，锁梁角度单位为度。 */
    public static final class Frame {
        public final int phase;
        public final double shape;
        public final double yaw;
        public final double roll;
        public final double pitch;
        public final double projectionX;
        public final double trailAlpha;
        public final double glowAlpha;
        public final double highlightAlpha;
        public final double faceAlpha;
        public final double shackleAngle;
        public final double artworkRingAlpha;
        public final double projectionSettle;
        public final double referenceAlpha;
        public final double ringAlpha;
        public final boolean complete;

        private Frame(int phase, double shape, double yaw, double roll, double pitch,
                double projectionX, double trailAlpha, double glowAlpha,
                double highlightAlpha, double faceAlpha, double shackleAngle,
                double artworkRingAlpha, double projectionSettle, boolean complete) {
            this(phase, shape, yaw, roll, pitch, projectionX, trailAlpha, glowAlpha,
                    highlightAlpha, faceAlpha, shackleAngle, artworkRingAlpha,
                    projectionSettle, complete,
                    phase == PHASE_IDLE ? 1.0 : (phase == PHASE_SCANNING
                            || phase == PHASE_SUCCESS_TRANSITION)
                            ? (1.0 - shape) * (1.0 - artworkRingAlpha) : 0.0,
                    phase == PHASE_SCANNING ? 1.0 : phase == PHASE_SUCCESS_TRANSITION
                            ? 1.0 - artworkRingAlpha : 0.0);
        }

        Frame(int phase, double shape, double yaw, double roll, double pitch,
                double projectionX, double trailAlpha, double glowAlpha,
                double highlightAlpha, double faceAlpha, double shackleAngle,
                double artworkRingAlpha, double projectionSettle, boolean complete,
                double referenceAlpha, double ringAlpha) {
            this.phase = phase;
            this.shape = clamp01(shape);
            this.yaw = finiteOrZero(yaw);
            this.roll = finiteOrZero(roll);
            this.pitch = finiteOrZero(pitch);
            this.projectionX = clampProjectedWidth(projectionX);
            this.trailAlpha = clamp01(trailAlpha);
            this.glowAlpha = clamp01(glowAlpha);
            this.highlightAlpha = clamp01(highlightAlpha);
            this.faceAlpha = clamp01(faceAlpha);
            this.shackleAngle = finiteOrZero(shackleAngle);
            this.artworkRingAlpha = clamp01(artworkRingAlpha);
            this.projectionSettle = clamp01(projectionSettle);
            this.referenceAlpha = clamp01(referenceAlpha);
            this.ringAlpha = clamp01(ringAlpha);
            this.complete = complete;
        }
    }

    /** 按快照状态和单调时钟采样动画；成功起点由控制器锁存。 */
    public static Frame sample(int phase, boolean faceSuccess, long scanStartMs,
            long successStartMs, long nowMs) {
        if (phase <= PHASE_CLOSED) {
            return closedFrame();
        }
        if (phase == PHASE_IDLE) {
            return idleFrame();
        }
        if (phase == PHASE_SCANNING) {
            if (faceSuccess && successStartMs >= 0L && nowMs >= successStartMs) {
                return sampleSuccess(scanStartMs, successStartMs, nowMs);
            }
            return sampleScan(scanStartMs, nowMs);
        }
        if (phase == PHASE_SUCCESS_HOLD) {
            return successHold();
        }
        if (phase == PHASE_SUCCESS_TRANSITION
                || (faceSuccess && successStartMs >= 0L && nowMs >= successStartMs)) {
            long start = successStartMs < 0L ? nowMs : successStartMs;
            return sampleSuccess(scanStartMs, start, nowMs);
        }
        return idleFrame();
    }

    /** 采样 400 毫秒起步以及随后每 1.2 秒一周的三轴环形运动。 */
    public static Frame sampleScan(long scanStartMs, long nowMs) {
        return sampleScan(scanStartMs, nowMs, 0.0);
    }

    /** 重试可以保留上一姿态的纵轴相位，不从固定角度重新开始。 */
    public static Frame sampleScan(long scanStartMs, long nowMs, double yawOffset) {
        if (scanStartMs < 0L) {
            return idleFrame();
        }
        double elapsed = nonNegativeDifference(nowMs, scanStartMs);
        double yaw;
        double shape;
        double trail;
        if (elapsed < SCAN_INTRO_MS) {
            double progress = elapsed / SCAN_INTRO_MS;
            shape = smoothStep(progress);
            trail = 0.18 + 0.82 * shape;
            yaw = SCAN_ANGULAR_SPEED * elapsed / 1000.0;
        } else {
            double cycle = positiveModulo(elapsed - SCAN_INTRO_MS, SCAN_CYCLE_MS);
            shape = 1.0;
            trail = 1.0;
            yaw = SCAN_ANGULAR_SPEED * (SCAN_INTRO_MS / 1000.0 + cycle / 1000.0);
        }
        yaw += finiteOrZero(yawOffset);
        double pitch = FaceIslandGeometry.pitchForPhase(yaw);
        double roll = FaceIslandGeometry.rollForPhase(yaw);
        double width = projectedWidth(yaw, pitch, roll);
        return frame(PHASE_SCANNING, shape, yaw, roll, pitch, width,
                trail, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, false);
    }

    /** 从当前画面平滑淡出扫描环、恢复初始人脸，不经过成功正圆。 */
    public static Frame sampleReturn(Frame origin, Frame next, long startMs, long nowMs) {
        double elapsed = nonNegativeDifference(nowMs, startMs);
        double yawSpeed = angleVelocity(origin.yaw, next.yaw);
        double yawEnd = origin.yaw + yawSpeed * RETURN_MS / 2000.0;
        if (elapsed >= RETURN_MS) return visualFrame(PHASE_IDLE, 0.0, yawEnd, 0.0,
                0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0);
        double t = elapsed / RETURN_MS;
        double shape = hermite(origin.shape, 0.0, velocity(origin.shape, next.shape),
                0.0, RETURN_MS, t);
        double yaw = hermite(origin.yaw, yawEnd,
                yawSpeed, 0.0, RETURN_MS, t);
        double pitch = hermite(origin.pitch, 0.0,
                velocity(origin.pitch, next.pitch), 0.0, RETURN_MS, t);
        double roll = hermite(origin.roll, 0.0,
                velocity(origin.roll, next.roll), 0.0, RETURN_MS, t);
        return visualFrame(PHASE_RETURNING, shape, yaw, pitch, roll,
                fade(origin.trailAlpha, next.trailAlpha, RETURN_MS, t),
                fade(origin.glowAlpha, next.glowAlpha, RETURN_MS, t),
                fade(origin.highlightAlpha, next.highlightAlpha, RETURN_MS, t),
                hermite(origin.referenceAlpha, 1.0,
                        velocity(origin.referenceAlpha, next.referenceAlpha), 0.0, RETURN_MS, t),
                origin.ringAlpha * (1.0 - smoothStep(t)), 0.0, 0.0, 0.0, 0.0);
    }

    /** 失败回框时让锁身和锁梁一起做短时水平阻尼晃动。 */
    public static double failureShakeOffset(long startMs, long nowMs) {
        if (startMs < 0L || nowMs <= startMs) return 0.0;
        double elapsed = nonNegativeDifference(nowMs, startMs);
        if (elapsed >= FAILURE_SHAKE_DURATION_MS) return 0.0;
        double progress = elapsed / FAILURE_SHAKE_DURATION_MS;
        double envelope = 1.0 - smoothStep(progress);
        return FAILURE_SHAKE_AMPLITUDE * envelope
                * Math.sin(TAU * FAILURE_SHAKE_CYCLES * progress);
    }

    /** 用逐渐消失的位移和速度差接入真实新扫描，保证两个端点连续。 */
    public static Frame sampleResume(Frame origin, Frame next, Frame targetStart,
            Frame targetNext, Frame targetNow, long startMs, long nowMs) {
        double elapsed = nonNegativeDifference(nowMs, startMs);
        if (elapsed >= RESUME_MS) return targetNow;
        double t = elapsed / RESUME_MS;
        return visualFrame(PHASE_SCANNING,
                resume(origin.shape, next.shape, targetStart.shape, targetNext.shape, targetNow.shape, t),
                resumeAngle(origin.yaw, next.yaw, targetStart.yaw, targetNext.yaw, targetNow.yaw, t),
                resume(origin.pitch, next.pitch, targetStart.pitch, targetNext.pitch, targetNow.pitch, t),
                resume(origin.roll, next.roll, targetStart.roll, targetNext.roll, targetNow.roll, t),
                resume(origin.trailAlpha, next.trailAlpha, targetStart.trailAlpha,
                        targetNext.trailAlpha, targetNow.trailAlpha, t),
                resume(origin.glowAlpha, next.glowAlpha, targetStart.glowAlpha,
                        targetNext.glowAlpha, targetNow.glowAlpha, t),
                resume(origin.highlightAlpha, next.highlightAlpha, targetStart.highlightAlpha,
                        targetNext.highlightAlpha, targetNow.highlightAlpha, t),
                resume(origin.referenceAlpha, next.referenceAlpha, targetStart.referenceAlpha,
                        targetNext.referenceAlpha, targetNow.referenceAlpha, t),
                resume(origin.ringAlpha, next.ringAlpha, targetStart.ringAlpha,
                        targetNext.ringAlpha, targetNow.ringAlpha, t),
                0.0, 0.0, 0.0, 0.0);
    }

    /** 成功从当前扫描或回框姿态接出，保留当前位置及起点速度。 */
    public static Frame sampleSuccessFrom(Frame origin, Frame next, long startMs, long nowMs) {
        double elapsed = nonNegativeDifference(nowMs, startMs);
        if (elapsed >= SUCCESS_TOTAL_MS) return successHold();
        double t = Math.min(1.0, elapsed / SUCCESS_CONVERGE_MS);
        double yawSpeed = angleVelocity(origin.yaw, next.yaw);
        double yaw = hermite(origin.yaw, origin.yaw + yawSpeed * SUCCESS_CONVERGE_MS / 2000.0,
                yawSpeed, 0.0, SUCCESS_CONVERGE_MS, t);
        double shape = hermite(origin.shape, 1.0, velocity(origin.shape, next.shape),
                0.0, SUCCESS_CONVERGE_MS, t);
        double pitch = hermite(origin.pitch, 0.0, velocity(origin.pitch, next.pitch),
                0.0, SUCCESS_CONVERGE_MS, t);
        double roll = hermite(origin.roll, 0.0, velocity(origin.roll, next.roll),
                0.0, SUCCESS_CONVERGE_MS, t);
        // 没有过程环时只交接两张素材，不凭空补出扫描环。
        double artworkRing = origin.ringAlpha > 0.001
                ? smoothStep((elapsed - SHACKLE_START_MS) / RING_SETTLE_DURATION_MS)
                : smoothStep(elapsed / SUCCESS_CONVERGE_MS);
        double reference = fade(origin.referenceAlpha, next.referenceAlpha, SUCCESS_CONVERGE_MS, t);
        double shackle = SHACKLE_OPEN_ANGLE
                * unlockProgress((elapsed - SHACKLE_START_MS) / SHACKLE_DURATION_MS);
        return visualFrame(PHASE_SUCCESS_TRANSITION, shape, yaw, pitch, roll,
                fade(origin.trailAlpha, next.trailAlpha, SUCCESS_CONVERGE_MS, t),
                hermite(origin.glowAlpha, 0.36, velocity(origin.glowAlpha, next.glowAlpha),
                        0.0, SUCCESS_CONVERGE_MS, t),
                fade(origin.highlightAlpha, next.highlightAlpha, SUCCESS_CONVERGE_MS, t),
                reference, origin.ringAlpha * (1.0 - artworkRing), smootherStep(t),
                artworkRing, smoothStep((elapsed - SHACKLE_START_MS) / FACE_REVEAL_DURATION_MS), shackle);
    }

    private static Frame visualFrame(int phase, double shape, double yaw, double pitch,
            double roll, double trail, double glow, double highlight, double reference,
            double ring, double settle, double artworkRing, double face, double shackle) {
        double width = FaceIslandGeometry.blendedHorizontalExtent(yaw, pitch, roll, settle);
        return new Frame(phase, shape, yaw, roll, pitch, width, trail, glow, highlight,
                face, shackle, artworkRing, settle, false, reference, ring);
    }

    private static double fade(double value, double next, double duration, double t) {
        return hermite(value, 0.0, velocity(value, next), 0.0, duration, t);
    }

    private static double velocity(double value, double next) {
        return (next - value) * 1000.0;
    }

    private static double angleVelocity(double value, double next) {
        double delta = next - value;
        while (delta > Math.PI) delta -= TAU;
        while (delta < -Math.PI) delta += TAU;
        return delta * 1000.0;
    }

    private static double resume(double origin, double next, double start,
            double startNext, double target, double t) {
        return target + hermite(origin - start, 0.0,
                velocity(origin, next) - velocity(start, startNext), 0.0, RESUME_MS, t);
    }

    private static double resumeAngle(double origin, double next, double start,
            double startNext, double target, double t) {
        return target + hermite(origin - start, 0.0,
                angleVelocity(origin, next) - angleVelocity(start, startNext), 0.0, RESUME_MS, t);
    }

    private static Frame sampleSuccess(long scanStartMs, long successStartMs, long nowMs) {
        double elapsed = nonNegativeDifference(nowMs, successStartMs);
        if (elapsed >= SUCCESS_TOTAL_MS) {
            return successHold();
        }

        boolean hasScan = scanStartMs >= 0L;
        Frame origin = hasScan
                ? sampleScan(scanStartMs, successStartMs)
                : idleFrame();
        double shapeVelocity = hasScan ? scanShapeVelocity(scanStartMs, successStartMs) : 0.0;
        double yawVelocity = hasScan ? SCAN_ANGULAR_SPEED : 0.0;
        double pitchVelocity = hasScan
                ? 0.55 * Math.cos(origin.yaw + 0.3) * SCAN_ANGULAR_SPEED : 0.0;
        double rollVelocity = hasScan
                ? (-Math.toRadians(25.0) * Math.cos(origin.yaw)
                    + 0.8 * Math.cos(2.0 * origin.yaw)) * SCAN_ANGULAR_SPEED
                : 0.0;
        double trailVelocity = hasScan ? scanTrailVelocity(scanStartMs, successStartMs) : 0.0;

        double progress = Math.min(1.0, elapsed / SUCCESS_CONVERGE_MS);
        double yawTarget = origin.yaw + yawVelocity * SUCCESS_CONVERGE_MS / 2000.0;
        double shape = hermite(origin.shape, 1.0, shapeVelocity, 0.0,
                SUCCESS_CONVERGE_MS, progress);
        double yaw = hermite(origin.yaw, yawTarget, yawVelocity, 0.0,
                SUCCESS_CONVERGE_MS, progress);
        double roll = hermite(origin.roll, 0.0, rollVelocity, 0.0,
                SUCCESS_CONVERGE_MS, progress);
        double pitch = hermite(origin.pitch, 0.0, pitchVelocity, 0.0,
                SUCCESS_CONVERGE_MS, progress);
        double trail = hasScan
                ? hermite(origin.trailAlpha, 0.0, trailVelocity, 0.0,
                    SUCCESS_CONVERGE_MS, progress)
                : 0.0;
        double glow = hermite(origin.glowAlpha, 0.36, 0.0, 0.0,
                SUCCESS_CONVERGE_MS, progress);
        double face = smoothStep((elapsed - SHACKLE_START_MS) / FACE_REVEAL_DURATION_MS);
        double ring = smoothStep((elapsed - SHACKLE_START_MS) / RING_SETTLE_DURATION_MS);
        // 几何收圆先在 420ms 完成，静态素材外环随后换入，两者不能共用进度。
        double projectionSettle = smootherStep(progress);
        double projection = FaceIslandGeometry.blendedHorizontalExtent(
                yaw, pitch, roll, projectionSettle);
        double shackleProgress = unlockProgress(
                (elapsed - SHACKLE_START_MS) / SHACKLE_DURATION_MS);
        return frame(PHASE_SUCCESS_TRANSITION, shape, yaw, roll, pitch, projection,
                trail, glow, 1.0 - smoothStep(progress), face,
                SHACKLE_OPEN_ANGLE * shackleProgress, ring, projectionSettle, false);
    }

    private static double scanShapeVelocity(long scanStartMs, long atMs) {
        double elapsed = nonNegativeDifference(atMs, scanStartMs);
        if (elapsed >= SCAN_INTRO_MS) {
            return 0.0;
        }
        double progress = elapsed / SCAN_INTRO_MS;
        return smoothStepDerivative(progress) * 1000.0 / SCAN_INTRO_MS;
    }

    private static double scanTrailVelocity(long scanStartMs, long atMs) {
        return 0.82 * scanShapeVelocity(scanStartMs, atMs);
    }

    private static double projectedWidth(double yaw, double pitch, double roll) {
        return Math.max(MIN_PROJECTED_WIDTH,
                FaceIslandGeometry.horizontalExtent(yaw, pitch, roll));
    }

    private static Frame closedFrame() {
        return frame(PHASE_CLOSED, 0.0, 0.0, 0.0, 0.0, 0.0,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, false);
    }

    private static Frame idleFrame() {
        return frame(PHASE_IDLE, 0.0, 0.0, 0.0, 0.0, 1.0,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, false);
    }

    private static Frame successHold() {
        return frame(PHASE_SUCCESS_HOLD, 1.0, 0.0, 0.0, 0.0, 1.0,
                0.0, 0.36, 0.0, 1.0, SHACKLE_OPEN_ANGLE, 1.0, 1.0, true);
    }

    private static Frame frame(int phase, double shape, double yaw, double roll,
            double pitch, double projectionX, double trailAlpha, double glowAlpha,
            double highlightAlpha, double faceAlpha, double shackleAngle,
            double artworkRingAlpha, double projectionSettle, boolean complete) {
        return new Frame(phase, shape, yaw, roll, pitch, projectionX,
                trailAlpha, glowAlpha, highlightAlpha, faceAlpha,
                shackleAngle, artworkRingAlpha, projectionSettle, complete);
    }

    private static double hermite(double start, double end, double velocityPerSecond,
            double endVelocityPerSecond, double durationMs, double t) {
        double t2 = t * t;
        double t3 = t2 * t;
        double startTangent = velocityPerSecond * durationMs / 1000.0;
        double endTangent = endVelocityPerSecond * durationMs / 1000.0;
        return (2.0 * t3 - 3.0 * t2 + 1.0) * start
                + (t3 - 2.0 * t2 + t) * startTangent
                + (-2.0 * t3 + 3.0 * t2) * end
                + (t3 - t2) * endTangent;
    }

    private static double smoothStep(double t) {
        double value = clamp01(t);
        return value * value * (3.0 - 2.0 * value);
    }

    /** 收圆的起点和终点均保持零速度、零加速度，避免突然改变实际投影点的运动。 */
    private static double smootherStep(double t) {
        double value = clamp01(t);
        return value * value * value * (10.0 + value * (-15.0 + 6.0 * value));
    }

    private static double smoothStepDerivative(double t) {
        double value = clamp01(t);
        return 6.0 * value * (1.0 - value);
    }

    /** 使用 lock_animation.py 的 cubic-bezier(0.35, 0, 0.2, 1) 曲线。 */
    private static double unlockProgress(double t) {
        double targetX = clamp01(t);
        if (targetX <= 0.0 || targetX >= 1.0) {
            return targetX;
        }
        double low = 0.0;
        double high = 1.0;
        for (int iteration = 0; iteration < 14; iteration++) {
            double u = (low + high) * 0.5;
            double inverse = 1.0 - u;
            double x = 3.0 * inverse * inverse * u * 0.35
                    + 3.0 * inverse * u * u * 0.2 + u * u * u;
            if (x < targetX) {
                low = u;
            } else {
                high = u;
            }
        }
        double u = (low + high) * 0.5;
        double inverse = 1.0 - u;
        return 3.0 * inverse * u * u + u * u * u;
    }

    private static double positiveModulo(double value, double modulus) {
        double result = value % modulus;
        return result < 0.0 ? result + modulus : result;
    }

    private static double nonNegativeDifference(long later, long earlier) {
        if (later <= earlier) {
            return 0.0;
        }
        return (double) later - (double) earlier;
    }

    private static double clamp01(double value) {
        if (Double.isNaN(value)) {
            return 0.0;
        }
        return value < 0.0 ? 0.0 : value > 1.0 ? 1.0 : value;
    }

    private static double finiteOrZero(double value) {
        return Double.isNaN(value) || Double.isInfinite(value) ? 0.0 : value;
    }

    private static double clampProjectedWidth(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return MIN_PROJECTED_WIDTH;
        }
        return value < MIN_PROJECTED_WIDTH ? MIN_PROJECTED_WIDTH
                : value > 1.0 ? 1.0 : value;
    }
}
