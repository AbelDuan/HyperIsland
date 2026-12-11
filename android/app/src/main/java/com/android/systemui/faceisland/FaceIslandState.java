package com.android.systemui.faceisland;

/** 与视图寿命分离的解锁状态；所有时间均为单调毫秒。 */
public final class FaceIslandState {
    public static final long MIN_START_MS = 200;
    public static final long SUCCESS_MS = 800;
    public static final long EXIT_HOLD_MS = 400;
    public static final long SUCCESS_GLYPH_HOLD_MS = 800;
    /** 兼容旧调用的默认值；实际周期使用 successExitHoldMs。 */
    public static final long SUCCESS_EXIT_HOLD_MS = 800;
    public static final long MIN_SUCCESS_EXIT_HOLD_MS = 0;
    public static final long MAX_SUCCESS_EXIT_HOLD_MS = 5000;
    /** 结果视图或完成回调缺失时沿用有界视觉回收。 */
    public static final long RESULT_VISUAL_TIMEOUT_MS = 3500;
    private static final long EXIT_CALLBACK_FALLBACK_MS = 1000;
    private static final long EARLY_EXIT_COMPLETION_WINDOW_MS = 1000;
    public long cycle, round, viewGen, authRequest = -1;
    public int user = -1;
    public boolean active, authRunning, detectRunning, successLatched, faceSuccess;
    public long scanStartMs = -1, visibleStartMs = -1, successStartMs = -1;
    public long goingAwayMs = -1, closeAtMs = -1;
    public long successGlyphVisibleAtMs = -1;
    public String source = "NONE", lastCleanup = "INIT";
    public final FaceIslandVisualTimeline visual = new FaceIslandVisualTimeline();
    private final FaceIslandFingerprintMotion fingerprint = new FaceIslandFingerprintMotion();
    private boolean superVisualSeen;
    private long producedCycle = -1, producedRound = -1, producedAt = -1;
    private long authStartedAt = -1;
    private long stoppedScanStart = -1, stoppedVisibleStart = -1;
    private int producedUser = -1;
    private String credentialSource;
    private long credentialCycle = -1, credentialAt = -1;
    private int credentialUser = -1;
    private long successExitHoldMs = SUCCESS_EXIT_HOLD_MS;
    private boolean hideRequested;
    private long keyguardGoneObservedAtMs = -1;
    private long earlyHideFinishedMs = -1;
    private long failedFaceRequest = -1;
    private boolean failedFaceReady;
    private long superVisualPausedAt = -1;
    private FaceIslandMotion.Frame pausedSuperFrame;
    private boolean collapseAfterResult, resultVisualFinished, resultCollapseHandled, resultCollapseComplete;
    private long resultVisualWaitAt = -1;
    private long resultHoldMs, resultHoldUntilMs = -1;

    /** 开启一次亮屏锁屏周期。 */
    public void begin(int nextUser, long now) {
        begin(nextUser, now, SUCCESS_EXIT_HOLD_MS);
    }

    /** 开启一次亮屏锁屏周期，并固定本周期的桌面后保留时长。 */
    public void begin(int nextUser, long now, long nextSuccessExitHoldMs) {
        begin(nextUser, now, nextSuccessExitHoldMs, false);
    }

    /** 固定本轮收起策略，设置页的新选择从下一轮锁屏开始使用。 */
    public void begin(int nextUser, long now, long nextSuccessExitHoldMs, boolean afterResult) {
        begin(nextUser, now, nextSuccessExitHoldMs, afterResult, 0L);
    }

    /** 同时固定成功和失败画面的保留时间，真实退锁后继续完成当前结果。 */
    public void begin(int nextUser, long now, long nextSuccessExitHoldMs, boolean afterResult,
                      long nextResultHoldMs) {
        end("NEW_CYCLE");
        cycle++;
        user = nextUser;
        active = true;
        round = 0;
        viewGen++;
        successExitHoldMs = clampSuccessExitHoldMs(nextSuccessExitHoldMs);
        collapseAfterResult = afterResult;
        resultHoldMs = clampSuccessExitHoldMs(nextResultHoldMs);
    }

    /** 终结周期，旧视图和候选此后均不可恢复它。 */
    public void end(String reason) {
        active = authRunning = detectRunning = successLatched = faceSuccess = false;
        scanStartMs = visibleStartMs = successStartMs = goingAwayMs = closeAtMs = -1;
        successGlyphVisibleAtMs = -1;
        successExitHoldMs = SUCCESS_EXIT_HOLD_MS;
        collapseAfterResult = false;
        resultHoldMs = 0L;
        resetResultCollapse();
        hideRequested = false;
        keyguardGoneObservedAtMs = -1;
        earlyHideFinishedMs = -1;
        clearFaceFailure();
        source = "NONE";
        authRequest = -1;
        authStartedAt = -1;
        stoppedScanStart = stoppedVisibleStart = -1;
        visual.reset();
        fingerprint.reset();
        superVisualSeen = false;
        clearSuperVisualPause();
        lastCleanup = reason;
        clearProduced();
        clearCredential();
    }

    public long newView() { return ++viewGen; }

    /** 只有真实绘制的过程动画才能建立最短起步的计时起点。 */
    public boolean visible(long expectedCycle, long generation, long now) {
        if (!active || expectedCycle != cycle || generation != viewGen) return false;
        if (pausedSuperFrame != null) return false;
        superVisualSeen = true;
        if (fingerprint.isActive()) {
            fingerprint.onVisible(now, closeAtMs);
            return true;
        }
        if (scanStartMs >= 0 && visibleStartMs < 0
                && visual.phase(now) == FaceIslandMotion.PHASE_SCANNING
                && (!successLatched || (faceSuccess && now < successStartMs))) {
            visibleStartMs = now;
            scanStartMs = now;
            visual.visible(now);
            if (successLatched) {
                successStartMs = now + MIN_START_MS;
                recalculateClose();
            }
            return true;
        }
        return false;
    }

    public void detection(boolean running) { detectRunning = running; }

    /** 仅在系统执行身份认证时进入扫描。 */
    public boolean authStart(long now, long request) {
        return authStart(now, request, now);
    }

    /** 原事件时间用于请求归属，可见动画从主线程当前画面衔接。 */
    public boolean authStart(long now, long request, long visualNow) {
        if (!active || successLatched || request < 0 || request <= authRequest) return false;
        earlyHideFinishedMs = -1;
        resumeSuperVisual(visualNow);
        boolean hadVisible = visibleStartMs >= 0 || stoppedVisibleStart >= 0;
        authRunning = true;
        authRequest = request;
        authStartedAt = now;
        stoppedScanStart = stoppedVisibleStart = -1;
        round++;
        scanStartMs = now;
        visibleStartMs = -1;
        visual.start(hadVisible ? Math.max(now, visualNow) : now);
        clearProduced();
        clearCredential();
        clearFaceFailure();
        resetResultCollapse();
        return true;
    }

    /** 旧请求的停止和结果不能改变同一锁屏周期内的新请求。 */
    public boolean isCurrentAuth(long request) {
        return active && request >= 0 && request == authRequest;
    }

    /** 旧认证请求创建的退锁回调不能影响同周期的后续重试。 */
    public boolean isCurrentExitCallback(long createdAt) {
        return active && createdAt >= 0 && (authStartedAt < 0 || createdAt >= authStartedAt);
    }

    /** 明确失败只登记一次，中岛仍在收起时暂不显示锁定超级岛。 */
    public boolean faceFailed(long request) {
        if (!isCurrentAuth(request) || authRunning || successLatched || hideRequested
                || goingAwayMs >= 0 || failedFaceRequest == request) return false;
        failedFaceRequest = request;
        failedFaceReady = false;
        resetResultCollapse();
        clearProduced();
        return true;
    }

    /** 当前失败结果到达交接点后进入稳定锁定画面，并核对请求身份。 */
    public boolean finishFaceFailure(long request) {
        if (!isCurrentAuth(request) || failedFaceRequest != request || failedFaceReady
                || authRunning || successLatched || hideRequested || goingAwayMs >= 0) return false;
        failedFaceReady = true;
        scanStartMs = visibleStartMs = stoppedScanStart = stoppedVisibleStart = -1;
        visual.reset();
        clearSuperVisualPause();
        return true;
    }

    /** 锁屏失败等待持续到真实重试、成功、退锁或周期清理。 */
    public boolean isWaitingForRetry() {
        return isCurrentAuth(failedFaceRequest) && failedFaceReady && !authRunning
                && !successLatched && !hideRequested && goingAwayMs < 0;
    }

    /** 失败视觉尚未结束时，也保留同一真实请求的重试资格。 */
    public boolean hasFaceFailure() {
        return isCurrentAuth(failedFaceRequest) && !authRunning && !successLatched
                && !hideRequested && goingAwayMs < 0;
    }

    /** 取消、重试和成功均作废此前的失败交接资格。 */
    public void clearFaceFailure() {
        failedFaceRequest = -1;
        failedFaceReady = false;
    }

    public void authStop(long now, long request) {
        authStop(now, request, now);
    }

    /** 已显示的过程按当前画面收尾，较早的停止时间不会令动画跳过开头。 */
    public void authStop(long now, long request, long visualNow) {
        if (request >= 0 && request != authRequest) return;
        if (authRunning && !successLatched) resumeSuperVisual(visualNow);
        authRunning = false;
        if (!successLatched && !matchesProduced(user, authRequest, now)) {
            visual.stop(Math.max(now, visualNow), visibleStartMs >= 0);
            if (scanStartMs >= 0) {
                stoppedScanStart = scanStartMs;
                stoppedVisibleStart = visibleStartMs;
            }
            scanStartMs = visibleStartMs = -1;
        }
    }

    /** 保留原始成功来源，允许系统收尾先清除运行标记。 */
    public boolean produced(int resultUser, long request, long now) {
        // 入口已通过原回调的 running 门禁；排队后的消费不能再用当前 running 否决原事实。
        if (!active || request != authRequest || request < 0 || authStartedAt < 0 || now < authStartedAt
                || user != resultUser || successLatched) return false;
        producedCycle = cycle;
        producedRound = round;
        producedUser = resultUser;
        producedAt = now;
        if (scanStartMs < 0 && stoppedScanStart >= 0) {
            scanStartMs = stoppedScanStart;
            visibleStartMs = stoppedVisibleStart;
            // 从未显示的真实过程可以供极快成功起步；已显示的回框不可倒回扫描。
            if (stoppedVisibleStart < 0) visual.start(stoppedScanStart);
        }
        return true;
    }

    public boolean matchesProduced(int resultUser, long request, long now) {
        return active && producedCycle == cycle && producedRound == round
                && request >= 0 && request == authRequest
                && producedUser == resultUser && producedAt >= 0
                && now >= producedAt && now - producedAt <= 2000;
    }

    /** 锁存成功。停止、取消和清空人脸记录不经过此入口撤销成功。 */
    public boolean success(int resultUser, String successSource, boolean fromFace, long now) {
        return success(resultUser, successSource, fromFace, now, now);
    }

    /** 可见结果从消费时刻开始；隐藏时间线保留原时刻，防止过期结果在桌面补播。 */
    public boolean success(int resultUser, String successSource, boolean fromFace, long now, long visualNow) {
        if (!active || resultUser != user || successLatched) return false;
        boolean fromFingerprint = "FINGERPRINT".equals(successSource);
        boolean oldVisible = superVisualSeen && pausedSuperFrame == null;
        resumeSuperVisual(visualNow);
        FaceIslandMotion.Frame before = fromFingerprint ? frame(visualNow) : null;
        FaceIslandMotion.Frame after = fromFingerprint ? frame(visualNow + 1L) : null;
        successLatched = true;
        resetResultCollapse();
        clearFaceFailure();
        faceSuccess = fromFace;
        source = successSource;
        authRunning = false;
        boolean hadVisible = visibleStartMs >= 0 || stoppedVisibleStart >= 0;
        long start = hadVisible ? Math.max(now, visualNow) : now;
        successStartMs = fromFace && visibleStartMs >= 0
                ? Math.max(start, visibleStartMs + MIN_START_MS) : start;
        // 同周期已经验证的凭据仍可能在系统确认退锁时接管人脸成功。
        if (!fromFace) clearCredential();
        if (fromFingerprint) {
            fingerprint.begin(before, after, oldVisible, now, visualNow, visual.returnStartMs());
        }
        recalculateClose();
        return true;
    }

    /** 仅供已经通过系统指纹或凭据策略的结果接管，事件时间决定能否替换人脸来源。 */
    public boolean acceptNonFaceSuccess(int resultUser, String successSource, long now, long visualNow) {
        boolean knownSource = "FINGERPRINT".equals(successSource) || "PIN".equals(successSource)
                || "PASSWORD".equals(successSource) || "PATTERN".equals(successSource);
        if (!knownSource || !active || resultUser != user || now < 0
                || (goingAwayMs >= 0 && now > goingAwayMs)) return false;
        if (!successLatched) return success(resultUser, successSource, false, now, visualNow);
        if (!faceSuccess) return false;
        boolean fromFingerprint = "FINGERPRINT".equals(successSource);
        boolean oldVisible = superVisualSeen && pausedSuperFrame == null;
        resumeSuperVisual(visualNow);
        FaceIslandMotion.Frame before = fromFingerprint ? frame(visualNow) : null;
        FaceIslandMotion.Frame after = fromFingerprint ? frame(visualNow + 1L) : null;
        faceSuccess = false;
        resetResultCollapse();
        source = successSource;
        authRunning = false;
        successStartMs = Math.max(now, visualNow);
        successGlyphVisibleAtMs = -1L;
        if (fromFingerprint) {
            fingerprint.begin(before, after, oldVisible, now, visualNow, visual.returnStartMs());
        }
        clearProduced();
        clearCredential();
        recalculateClose();
        return true;
    }

    /** 判断是否已请求或完成退锁，防止恢复已经退出的扫描。 */
    public boolean isExitRequested() {
        return hideRequested || goingAwayMs >= 0;
    }

    /** 记录系统开始退锁，但暂不启动桌面保留计时。 */
    public void requestHide() {
        requestHide(-1);
    }

    /** 同周期完成事件先到时，按其原始时间补启动关闭计时。 */
    public boolean requestHide(long at) {
        if (!active) return false;
        hideRequested = true;
        long finishedAt = earlyHideFinishedMs;
        earlyHideFinishedMs = -1;
        if (goingAwayMs >= 0 || finishedAt < 0 || at < 0) return false;
        long gap = at >= finishedAt ? at - finishedAt : finishedAt - at;
        if (gap > EARLY_EXIT_COMPLETION_WINDOW_MS) return false;
        hideRequested = false;
        goingAway(finishedAt);
        return true;
    }

    /** 锁屏退出动画完成后才开始计算进入桌面的保留时间。 */
    public boolean hideAnimationFinished(long now) {
        if (!active || now < 0 || goingAwayMs >= 0) return false;
        if (!hideRequested) {
            if (now > earlyHideFinishedMs) earlyHideFinishedMs = now;
            return false;
        }
        hideRequested = false;
        earlyHideFinishedMs = -1;
        goingAway(now);
        return true;
    }

    /** 退锁被取消时清除尚未开始的桌面保留请求。 */
    public void cancelHideRequest() {
        hideRequested = false;
        keyguardGoneObservedAtMs = -1;
        earlyHideFinishedMs = -1;
    }

    /** 退出回调缺失时，锁屏持续消失一段时间后按原配置开始关闭计时。 */
    public boolean observeKeyguardGone(boolean confirmedGone, long now) {
        if (!active || !successLatched || goingAwayMs >= 0 || !confirmedGone || now < 0) {
            keyguardGoneObservedAtMs = -1;
            return false;
        }
        if (keyguardGoneObservedAtMs < 0 || now < keyguardGoneObservedAtMs) {
            keyguardGoneObservedAtMs = now;
            return false;
        }
        if (now - keyguardGoneObservedAtMs < EXIT_CALLBACK_FALLBACK_MS) return false;
        hideRequested = false;
        goingAway(now);
        return true;
    }

    /** 兼容状态检查入口；控制器正常通过 hideAnimationFinished 调用。 */
    public void goingAway(long now) {
        if (!active) return;
        keyguardGoneObservedAtMs = -1;
        earlyHideFinishedMs = -1;
        if (goingAwayMs < 0) {
            goingAwayMs = now;
        }
        recalculateClose();
    }

    /** 条目已提交但尚未画出过程首帧时，保留一个有上限的短起步窗口。 */
    public void expectFirstProcessFrame(long now) {
        if (successLatched && faceSuccess && scanStartMs >= 0 && visibleStartMs < 0) {
            successStartMs = now + MIN_START_MS;
            recalculateClose();
        }
    }

    /** 退出撤回后依据系统认证有效性保留或重置成功。 */
    public void cancelExit(boolean authenticationValid, long now) {
        if (!active) return;
        hideRequested = false;
        keyguardGoneObservedAtMs = -1;
        earlyHideFinishedMs = -1;
        goingAwayMs = closeAtMs = -1;
        if (!authenticationValid) {
            resetResultCollapse();
            clearFaceFailure();
            clearSuperVisualPause();
            successLatched = faceSuccess = authRunning = false;
            authRequest = -1;
            authStartedAt = -1;
            stoppedScanStart = stoppedVisibleStart = -1;
            successStartMs = scanStartMs = visibleStartMs = -1;
            successGlyphVisibleAtMs = -1;
            visual.reset();
            fingerprint.reset();
            superVisualSeen = false;
            source = "NONE";
            clearProduced();
            clearCredential();
        }
    }

    private void recalculateClose() {
        if (goingAwayMs < 0) { closeAtMs = -1; return; }
        if (collapseAfterResult && successLatched) {
            // 展开、结果播放和收缩分别有有界等待，成功保留拥有独立的完整时长。
            long deadline = resultHoldUntilMs >= 0 ? resultHoldUntilMs
                    : Math.max(goingAwayMs, resultVisualWaitAt) + RESULT_VISUAL_TIMEOUT_MS + resultHoldMs;
            closeAtMs = resultCollapseComplete ? goingAwayMs
                    : Math.max(goingAwayMs, deadline) + RESULT_VISUAL_TIMEOUT_MS;
            return;
        }
        closeAtMs = successLatched
                ? goingAwayMs + successExitHoldMs
                : goingAwayMs + EXIT_HOLD_MS;
    }

    /** 结果获得超级岛显示资格后再开始等待完成帧。 */
    public void expectResultVisual(long now) {
        if (active && (successLatched || hasFaceFailure()) && resultVisualWaitAt < 0) {
            resultVisualWaitAt = now;
            recalculateClose();
        }
    }

    /** 只有当前可见视图的真实末帧能够结束结果动画。 */
    public boolean resultAnimationFinished(long expectedCycle, long generation, long expectedRound,
                                           int sampledPhase, long now) {
        if (!active || expectedCycle != cycle || generation != viewGen || expectedRound != round
                || resultVisualFinished || pausedSuperFrame != null || sampledPhase != frame(now).phase) return false;
        boolean finished = successLatched ? sampledPhase == FaceIslandMotion.PHASE_SUCCESS_HOLD
                : hasFaceFailure() && sampledPhase == FaceIslandMotion.PHASE_IDLE;
        if (!finished) return false;
        resultVisualFinished = true;
        return true;
    }

    /** 每个真实结果只自动收起一次，用户恢复显示后不会再次被后台刷新隐藏。 */
    public boolean consumeResultCollapse(long now) {
        if (!active || !collapseAfterResult || resultCollapseHandled
                || (!successLatched && !hasFaceFailure())) return false;
        if (!resultVisualReadyOrTimedOut(now)) return false;
        if (resultHoldUntilMs < 0) {
            resultHoldUntilMs = now + resultHoldMs;
            recalculateClose();
        }
        if (now < resultHoldUntilMs) return false;
        resultCollapseHandled = true;
        return true;
    }

    /** 原生收回动画完成只结束显示，实际退锁完成后才回收认证周期。 */
    public void resultCollapseCompleted() {
        if (!active || !resultCollapseHandled) return;
        resultCollapseComplete = true;
        recalculateClose();
    }

    /** 结果末帧已提交，或等待末帧超过兜底期限。 */
    public boolean resultVisualReadyOrTimedOut(long now) {
        return resultVisualFinished || (resultVisualWaitAt >= 0 && now - resultVisualWaitAt >= RESULT_VISUAL_TIMEOUT_MS);
    }
    public boolean collapseAfterResult() { return collapseAfterResult; }
    public boolean resultCollapseHandled() { return resultCollapseHandled; }

    /** 用户或显示策略主动收起结果时，消费本轮自动收起并撤销保留计时。 */
    public void dismissResultHold() {
        if (!active || !collapseAfterResult || (!successLatched && !hasFaceFailure())) return;
        resultCollapseHandled = true;
        resultHoldUntilMs = -1;
        recalculateClose();
    }

    /** 返回当前周期锁存的成功和失败画面共用保留时间。 */
    public long resultHoldMs() { return resultHoldMs; }

    private void resetResultCollapse() {
        resultVisualWaitAt = -1;
        resultHoldUntilMs = -1;
        resultVisualFinished = resultCollapseHandled = resultCollapseComplete = false;
    }

    /** 普通成功可直接完成视觉，指纹结果沿用专用过渡。 */
    public void completeSuccessVisual() {
        if (active && successLatched && !fingerprint.isActive()) visual.completeSuccess();
    }

    /** 返回当前周期固定的桌面后保留时长，便于状态检查和诊断。 */
    public long successExitHoldMs() {
        return successExitHoldMs;
    }

    private static long clampSuccessExitHoldMs(long value) {
        return Math.max(MIN_SUCCESS_EXIT_HOLD_MS,
                Math.min(MAX_SUCCESS_EXIT_HOLD_MS, value));
    }

    /** 解锁后的图标实际首帧只记一次，旧视图不能延长成功保留时间。 */
    public boolean successGlyphVisible(long expectedCycle, long generation, long now) {
        if (!active || expectedCycle != cycle || generation != viewGen || !successLatched
                || successGlyphVisibleAtMs >= 0
                || (closeAtMs >= 0 && now >= closeAtMs)) return false;
        if (fingerprint.isActive()) {
            if (frame(now).phase != FaceIslandMotion.PHASE_SUCCESS_HOLD) return false;
        } else if (now < successStartMs + SUCCESS_MS) return false;
        successGlyphVisibleAtMs = now;
        recalculateClose();
        return true;
    }

    public boolean tick(long now) {
        if (!active) return false;
        if (closeAtMs >= 0 && now >= closeAtMs) { end("NORMAL_CLOSE"); return true; }
        if (!authRunning && !successLatched && producedAt >= 0 && now - producedAt > 2000) {
            visual.stop(now, visibleStartMs >= 0);
            scanStartMs = visibleStartMs = -1;
            clearProduced();
        }
        return false;
    }

    public int phase(long now) {
        if (!active) return 0;
        if (fingerprint.isActive()) return fingerprintFrame(now).frame.phase;
        if (pausedSuperFrame != null) return pausedSuperFrame.phase;
        if (successLatched && visual.phase(now) == FaceIslandMotion.PHASE_SUCCESS_HOLD) {
            return FaceIslandMotion.PHASE_SUCCESS_HOLD;
        }
        if (successLatched && now >= successStartMs)
            return now >= successStartMs + SUCCESS_MS ? 4 : 3;
        return visual.phase(now);
    }

    /** 系统事实与绘制姿态共用快照，但视觉回框不改变认证结果。 */
    public FaceIslandMotion.Frame frame(long now) {
        if (active && fingerprint.isActive()) return fingerprintFrame(now).frame;
        if (active && pausedSuperFrame != null) return pausedSuperFrame;
        return active ? visual.sample(successLatched, successStartMs, now)
                : FaceIslandMotion.sample(FaceIslandMotion.PHASE_CLOSED, false, -1, -1, now);
    }

    /** 按当前视觉时钟采样指纹，关闭期限始终使用本轮系统退出时间。 */
    public FaceIslandFingerprintMotion.Sample fingerprintFrame(long now) {
        if (!active || !fingerprint.isActive()) return null;
        return fingerprint.sample(superVisualPausedAt >= 0L ? superVisualPausedAt : now, closeAtMs);
    }

    /** 只暂停超级岛的画面采样，识别结果及桌面关闭期限继续生效。 */
    public void pauseSuperVisual(long now) {
        if (!active || pausedSuperFrame != null) return;
        pausedSuperFrame = frame(now);
        superVisualPausedAt = now;
        superVisualSeen = false;
    }

    /** 显示同一阶段时接续原进度，不延长系统退出后的保留时间。 */
    public void resumeSuperVisual(long now) {
        if (pausedSuperFrame == null) return;
        long duration = Math.max(0, now - superVisualPausedAt);
        visual.shiftTimes(duration);
        fingerprint.shiftTimes(duration);
        if (scanStartMs >= 0) scanStartMs += duration;
        if (visibleStartMs >= 0) visibleStartMs += duration;
        if (stoppedScanStart >= 0) stoppedScanStart += duration;
        if (stoppedVisibleStart >= 0) stoppedVisibleStart += duration;
        if (successStartMs >= 0) successStartMs += duration;
        if (successGlyphVisibleAtMs >= 0) successGlyphVisibleAtMs += duration;
        if (resultVisualWaitAt >= 0) resultVisualWaitAt += duration;
        clearSuperVisualPause();
    }

    private void clearSuperVisualPause() {
        superVisualPausedAt = -1;
        pausedSuperFrame = null;
    }

    public void credentialChecked(int checkedUser, String kind, long now) {
        clearCredential();
        if (!active || user != checkedUser || (successLatched && !faceSuccess) || kind == null
                || (goingAwayMs >= 0 && now > goingAwayMs)) return;
        credentialCycle = cycle;
        credentialUser = checkedUser;
        credentialSource = kind;
        credentialAt = now;
    }

    /** 消费本次有效凭据候选；仅精确匹配的安全模式才能创建退锁事务。 */
    public String credentialFinish(int finishUser, String mode, long now) {
        String result = credentialSource;
        if (!active || credentialCycle != cycle || credentialUser != finishUser
                || result == null || !result.equals(mode) || now < credentialAt) {
            result = null;
        }
        clearCredential();
        return result;
    }

    public boolean hasCredential() { return credentialSource != null; }
    private void clearProduced() {
        producedCycle = producedRound = producedAt = -1;
        producedUser = -1;
    }
    public void clearCredential() {
        credentialCycle = credentialAt = -1;
        credentialUser = -1;
        credentialSource = null;
    }
}
