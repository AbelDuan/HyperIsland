package com.android.systemui.faceisland;

import com.leon.superisland.applock.AppLockEventProtocol;

/** 保存应用锁事实与独立视觉时钟，页面结束和原生放行分别处理。 */
public final class FaceIslandAppLockState {
    private static final long RESULT_WATCHDOG_MS = 5000L;
    public boolean active, authRunning, successLatched, faceSuccess, credential;
    public long cycle, round, viewGen;
    public long sessionId, attemptId, sequence, startedAtMs, lastMessageAtMs;
    public long scanStartMs = -1L, successStartMs = -1L;
    public long releasedAtMs = -1L, hiddenAtMs = -1L;
    public String sourceEpoch = "", source = "NONE", status = "OPEN";
    public final FaceIslandVisualTimeline visual = new FaceIslandVisualTimeline();
    private long visibleAtMs = -1L, pausedAtMs = -1L;
    private long visualFinishedAtMs = -1L, acceptedAtMs = -1L;
    private final FaceIslandFingerprintMotion fingerprint = new FaceIslandFingerprintMotion();
    private FaceIslandMotion.Frame pausedFrame;

    /** 接收完整快照，旧页面、旧尝试和乱序事件在这里失效。 */
    public boolean accept(AppLockEventProtocol.Event event, long now) {
        if (!event.validAt(now)) return false;
        boolean same = event.sessionId == sessionId && event.sourceEpoch.equals(sourceEpoch);
        if (same && (!active || event.sequence <= sequence || event.attemptId < attemptId)) return false;
        if (!same) {
            if (event.startedAtMs < startedAtMs
                    || (event.startedAtMs == startedAtMs && event.sessionId <= sessionId)) return false;
            end();
            cycle++;
            viewGen++;
            sourceEpoch = event.sourceEpoch;
            sessionId = event.sessionId;
            startedAtMs = event.startedAtMs;
            active = true;
        }
        sequence = event.sequence;
        lastMessageAtMs = event.occurredAtMs;
        boolean newAttempt = event.attemptId > attemptId || !same;
        attemptId = event.attemptId;
        round = attemptId;
        status = event.state;
        credential = "CREDENTIAL".equals(status);
        authRunning = "SCANNING".equals(status);
        if (newAttempt) {
            fingerprint.reset();
            acceptedAtMs = releasedAtMs = hiddenAtMs = -1L;
            successLatched = faceSuccess = false;
            successStartMs = -1L;
            if (!authRunning) {
                visibleAtMs = scanStartMs = pausedAtMs = visualFinishedAtMs = -1L;
                pausedFrame = null;
                visual.reset();
            }
        }
        if (newAttempt && authRunning) {
            successLatched = faceSuccess = false;
            visibleAtMs = successStartMs = -1L;
            scanStartMs = now;
            pausedAtMs = -1L;
            pausedFrame = null;
            visual.start(now);
            visualFinishedAtMs = -1L;
        }
        boolean fingerprintTakeover = successLatched && faceSuccess
                && "FINGERPRINT".equals(event.authKind) && event.acceptedAtMs >= 0
                && event.acceptedAtMs >= acceptedAtMs
                && (event.releasedAtMs < 0 || event.acceptedAtMs <= event.releasedAtMs)
                && (releasedAtMs < 0 || event.acceptedAtMs <= releasedAtMs);
        boolean validFingerprintFact = !"FINGERPRINT".equals(event.authKind)
                || event.releasedAtMs < 0 || event.acceptedAtMs <= event.releasedAtMs;
        if (event.acceptedAtMs >= 0 && validFingerprintFact && (!successLatched || fingerprintTakeover)) {
            long visualNow = pausedAtMs >= 0 ? pausedAtMs : now;
            FaceIslandMotion.Frame origin = pausedFrame != null ? pausedFrame
                    : visual.sample(successLatched, successStartMs, visualNow);
            FaceIslandMotion.Frame next = pausedFrame != null ? pausedFrame
                    : visual.sample(successLatched, successStartMs, visualNow + 1);
            boolean hadVisible = visibleAtMs >= 0 && pausedAtMs < 0;
            successLatched = true;
            acceptedAtMs = event.acceptedAtMs;
            faceSuccess = "FACE".equals(event.authKind);
            source = event.authKind;
            if (scanStartMs < 0) {
                scanStartMs = now;
                visual.start(now);
            }
            successStartMs = Math.max(visualNow, visibleAtMs < 0 ? visualNow : visibleAtMs + 200L);
            if ("FINGERPRINT".equals(source)) {
                fingerprint.begin(origin, next, hadVisible, acceptedAtMs, visualNow, visual.returnStartMs());
                pausedFrame = null;
            } else if (!faceSuccess) {
                visual.completeSuccess();
            }
        }
        if (successLatched) credential = false;
        releasedAtMs = Math.max(releasedAtMs, event.releasedAtMs);
        hiddenAtMs = Math.max(hiddenAtMs, event.hiddenAtMs);
        if (!authRunning && !successLatched) visual.stop(now, visibleAtMs >= 0);
        if ("CLOSED".equals(status) && releasedAtMs < 0) end();
        return true;
    }

    /** 真实绘制后才固定扫描和最短成功过渡的起点。 */
    public void visible(long now) { visible(now, 0L); }

    /** 指纹结果首帧与扫描首帧分别记录。 */
    public void visible(long now, long holdMs) {
        if (!active || pausedAtMs >= 0) return;
        if (visibleAtMs < 0) {
            visibleAtMs = now;
            visual.visible(now);
            if (successLatched && faceSuccess) successStartMs = Math.max(successStartMs, now + 200L);
        }
        fingerprint.onVisible(now, closeAt(holdMs));
    }

    public FaceIslandSnapshot snapshot(long now) { return snapshot(now, 0L); }

    public FaceIslandSnapshot snapshot(long now, long holdMs) {
        long sampledAt = pausedAtMs >= 0 ? pausedAtMs : now;
        FaceIslandFingerprintMotion.Sample motion = fingerprint.isActive()
                ? fingerprint.sample(sampledAt, closeAt(holdMs)) : null;
        FaceIslandMotion.Frame frame = motion != null ? motion.frame : pausedFrame != null ? pausedFrame
                : visual.sample(successLatched, successStartMs, sampledAt);
        return new FaceIslandSnapshot(cycle, round, viewGen, sampledAt, scanStartMs,
                successStartMs, visual.returnStartMs(), active ? frame.phase
                : FaceIslandMotion.PHASE_CLOSED, faceSuccess, source, frame, motion);
    }

    /** 隐藏只暂停超级岛的视觉时钟，原生事实和退出计时继续推进。 */
    public void pause(long now) {
        if (pausedAtMs >= 0) return;
        pausedFrame = visual.sample(successLatched, successStartMs, now);
        pausedAtMs = now;
    }

    public void resume(long now) {
        if (pausedAtMs < 0) return;
        long duration = Math.max(0, now - pausedAtMs);
        visual.shiftTimes(duration);
        fingerprint.shiftTimes(duration);
        if (successStartMs >= 0) successStartMs += duration;
        pausedAtMs = -1L;
        pausedFrame = null;
    }

    /** 成功图案真正提交到屏幕后，固定本次视觉完成时刻。 */
    public void visualFinished(long now) {
        if (active && successLatched && visualFinishedAtMs < 0) visualFinishedAtMs = now;
    }

    /** 成功放行与可见成功动画都完成后，再计算独立保留时长。 */
    public boolean finished(long now, long holdMs) {
        if (!active || releasedAtMs < 0 || !successLatched) return false;
        return now >= closeAt(holdMs);
    }

    /** 非人脸结果的截止时间只使用认证与页面事实。 */
    private long closeAt(long holdMs) {
        if (releasedAtMs < 0 || !successLatched) return -1L;
        long exitAt = hiddenAtMs >= 0 ? hiddenAtMs : releasedAtMs + 1000L;
        long visualEnd = faceSuccess
                ? (visualFinishedAtMs >= 0 ? visualFinishedAtMs : releasedAtMs + RESULT_WATCHDOG_MS)
                : acceptedAtMs;
        return Math.max(exitAt, visualEnd) + Math.max(0, Math.min(5000L, holdMs));
    }

    /** 屏幕边界丢弃旧会话的指纹过渡。 */
    public void clearFingerprint() { fingerprint.reset(); }

    /** 结束画面并保留最近页面边界，使延迟消息无法复活它。 */
    public void end() {
        active = authRunning = successLatched = faceSuccess = credential = false;
        scanStartMs = successStartMs = visibleAtMs = releasedAtMs = hiddenAtMs = -1L;
        pausedAtMs = -1L;
        visualFinishedAtMs = acceptedAtMs = -1L;
        fingerprint.reset();
        pausedFrame = null;
        source = "NONE";
        visual.reset();
    }
}
