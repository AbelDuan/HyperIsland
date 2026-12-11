package com.android.systemui.faceisland;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import com.leon.superisland.module.RuntimeSettings;
import com.leon.superisland.settings.FaceAnimationMode;
import com.leon.superisland.settings.LockStyle;
import com.leon.superisland.settings.LockscreenCollapseMode;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** 在主线程协调认证、系统退锁与插件条目，不拦截系统放行。 */
public final class FaceIslandController implements FaceIslandRenderOwner, FaceIslandMiddleOwner {
    static final String KEY = "face_island_unlock";
    static final String DEBUG_KEY = "face_island_debug_preview";
    private static final FaceIslandController INSTANCE = new FaceIslandController();
    final FaceIslandState state = new FaceIslandState();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final FaceIslandAnimationCoordinator animationCoordinator =
            new FaceIslandAnimationCoordinator();
    private final FaceIslandNativePreviewController nativeFacePreview =
            new FaceIslandNativePreviewController();
    private final FaceIslandLocalPreviewController localFacePreview =
            new FaceIslandLocalPreviewController();
    private final FaceIslandLockscreenVisualController localFaceAuth =
            new FaceIslandLockscreenVisualController();
    private final FaceIslandDisplaySelection displaySelection = new FaceIslandDisplaySelection();
    private final FaceIslandSuperVisibility superVisibility = new FaceIslandSuperVisibility();
    private final FaceIslandSuperVisibility initialResultVisibility = new FaceIslandSuperVisibility();
    private Object initialResultData;
    private long initialResultCycle = -1;
    private long initialResultRequest = -1;
    private long initialResultRound = -1;
    private long initialResultView = -1;
    private boolean initialResultReady;
    private final FaceIslandHoleRetryWindow holeRetryWindow = new FaceIslandHoleRetryWindow();
    private FaceIslandMiddleResultRequest middleResult;
    private boolean middleSuccessFinished, middleVisualUnavailable;
    private boolean aodFingerprintMiddleEnabled;
    private long middleGoneObservedAt = -1;
    private final AtomicLong invalidationSequence = new AtomicLong();
    private volatile long invalidatedAtMs = -1;
    private long appliedInvalidationSequence;
    private final ArrayList<WeakReference<View>> renderers = new ArrayList<WeakReference<View>>();
    private final FaceIslandWakeBuffer<FaceIslandAuthRequest> wakeEvents =
            new FaceIslandWakeBuffer<FaceIslandAuthRequest>();
    private Object repository, monitor, mediator, islandOwner;
    private Context context;
    private Object publishedContent, publishedReal, data;
    private FaceIslandHostView publishedHost;
    private String publishedKey;
    private final FaceIslandEntryState entryState = new FaceIslandEntryState();
    private boolean started, removing, retryPending, observedAuth, observedDetect, cancellation, entryInvalidated;
    private boolean showing, interactive, asleep, displaySuppressed, closedUntilRelock;
    private boolean localFaceHandoffReady;
    private boolean fingerprintHiddenForCycle;
    private boolean checkGlyphMode;
    private boolean isDynamicLoopGlyphMode;
    private String lockStyle = LockStyle.DEFAULT;
    private FaceIslandAuthRequest currentFaceRequest;
    private boolean debugPreview;
    private String statusBarOwnershipReason = "";
    private int appliedWidthPercent = -1;
    private int appliedIconEdgeOffsetDp = -1;
    private long debugPreviewSuppressedUntilMs;
    private long cycleStartedMs, retryAtMs, lastPublishMs = -10000;
    private long lastShowRequest = -1;
    private long latestAuthRequest = -1;
    private long nextExitToken, exitToken;
    private Class<?> exitBridge;
    private boolean sleepRequested;
    private boolean snapshotWasInvalid;
    private FaceIslandFingerprintFlow.Token pendingFingerprint;
    /** 系统插件自己登记的 face_recognition 条目，仅用于等待其真实移除。 */
    private String nativeFaceKey;
    private boolean nativeFaceActive;
    private Object nativeFaceContent, nativeFaceData;
    private long nativeFaceCycle = -1L;
    private boolean nativeFaceOwned;
    /** 直达指纹唤醒没有系统退锁回调，需要在认证事件中标记其桌面计时起点。 */
    private boolean pendingFingerprintDirect;
    private boolean heartbeatFailing;
    private final Runnable heartbeat = new Runnable() {
        public void run() {
            try {
                refresh(SystemClock.elapsedRealtime());
                heartbeatFailing = false;
            } catch (Throwable error) {
                if (!heartbeatFailing) {
                    heartbeatFailing = true;
                    com.leon.superisland.module.RuntimeSettings.persistError("SuperIsland", "心跳刷新失败", error);
                }
            }
            main.postDelayed(this, state.active ? 80 : 500);
        }
    };
    private FaceIslandController() {}
    static FaceIslandController get() { return INSTANCE; }

    long screenBoundary() { return invalidationSequence.get(); }

    /** 读取原生入口当时的非交互或 AOD 状态，不以延迟绘制时的屏幕状态推断来源。 */
    boolean isNonInteractiveFingerprintContext() {
        return Boolean.FALSE.equals(FaceIslandReflect.optionalField(mediator, "mDeviceInteractive"))
                || Boolean.TRUE.equals(FaceIslandReflect.optionalField(mediator, "mDozing"))
                || Boolean.TRUE.equals(FaceIslandReflect.optionalField(mediator, "mAodShowing"))
                || Boolean.TRUE.equals(FaceIslandReflect.optionalField(mediator, "mGoingToSleep"));
    }
    long showRequestIdentity() {
        Object value = FaceIslandReflect.optionalField(mediator, "mLastShowRequest");
        return value instanceof Number ? ((Number) value).longValue() : -1;
    }

    /** 在原始熄屏/AOD信号的线程记录边界，避免快速再亮屏覆盖它。 */
    void recordInvalidation(long at) {
        invalidatedAtMs = at;
        invalidationSequence.incrementAndGet();
        FaceIslandAppLockController.get().screenBoundary();
    }

    /** 同一次 AOD 唤醒中的重复非交互快照不反复制造新的认证边界。 */
    synchronized void recordSystemSnapshot(boolean invalid, long at) {
        if (invalid && !snapshotWasInvalid) recordInvalidation(at);
        snapshotWasInvalid = invalid;
    }

    /** 早期熄屏入口与后续状态快照共用一次失效边界。 */
    synchronized void recordSleepStarted(long at) {
        if (snapshotWasInvalid) return;
        snapshotWasInvalid = true;
        recordInvalidation(at);
    }

    /** 所有系统入口经此串行化，异常只影响视觉。 */
    void dispatch(final String event, final Object owner, final int user, final int code,
                  final boolean flag, final String detail, final long occurredAt) {
        final long boundary = invalidationSequence.get();
        final long lockRequest = showRequestIdentity();
        Runnable task = new Runnable() {
            public void run() {
                try {
                    handle(event, owner, user, code, flag, detail, occurredAt, boundary, lockRequest);
                    FaceIslandRuntimeTrace.event(event, owner, user, code, flag, detail, occurredAt);
                } catch (Throwable error) {
                    com.leon.superisland.module.RuntimeSettings.persistError("SuperIsland",
                            "认证事件处理失败：" + event + "，已保留系统原始逻辑", error);
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) task.run(); else main.post(task);
    }

    private void handle(String event, Object owner, int user, int code, boolean flag,
                        String detail, long at, long boundary, long lockRequest) throws Exception {
        if (event.startsWith("BIND_")) {
            if ("BIND_REPOSITORY".equals(event)) {
                if (repository != owner) wakeEvents.clear();
                repository = owner;
            }
            if ("BIND_MONITOR".equals(event)) monitor = owner;
            if ("BIND_MEDIATOR".equals(event)) {
                if (mediator != owner) wakeEvents.clear();
                mediator = owner;
            }
            if ("BIND_ISLAND".equals(event)) islandOwner = owner;
            Object ctx = FaceIslandReflect.optionalField(owner, "context");
            if (!(ctx instanceof Context)) ctx = FaceIslandReflect.optionalField(owner, "mContext");
            if (ctx instanceof Context) context = (Context) ctx;
            if (context != null) {
                FaceIslandAppLockController.get().bind(context);
                FaceIslandSettingsPreviewHost.bind(context);
            }

            if (!started) { started = true; main.post(heartbeat); }
            return;
        }
        if (isRealAuthenticationEvent(event)) FaceIslandSettingsPreviewHost.cancelForAuthentication();
        if (!RuntimeSettings.lockscreenEnabled()) return;
        if (at < invalidatedAtMs || boundary < invalidationSequence.get()) {

            return;
        }
        if (debugPreview && isRealAuthenticationEvent(event)) {
            stopDebugPreview("REAL_AUTH_EVENT");
        }
        if ("FINGERPRINT_PRODUCED".equals(event) || "FINGERPRINT_POLICY_END".equals(event)) {

            return;
        }
        if ("SLEEP_FINISHED".equals(event)) {
            if (owner != mediator || (FaceIslandReflect.boolField(mediator, "mDeviceInteractive")
                    && !FaceIslandReflect.boolField(mediator, "mGoingToSleep"))) return;
            sleepRequested = true;
            applyInvalidation();
            // 该通知可能先于可见熄屏过渡，视觉层自行按显示状态或动画完成回收。

            return;
        }
        if ("WAKE_BEGIN".equals(event)) {
            if (owner != mediator) return;
            sleepRequested = false;
            localFaceAuth.cancelDetachedExit("WAKE_BEGIN");
            cancelSleepExit();
            syncSystem(SystemClock.elapsedRealtime());
            updatePresentation(SystemClock.elapsedRealtime());
            return;
        }
        if ("SYSTEM_SLEEP".equals(event) || "SLEEP_BEGIN".equals(event)) {
            if (owner != mediator) return;
            if ("SLEEP_BEGIN".equals(event)) sleepRequested = true;
            applyInvalidation();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if ("FINGERPRINT_ACCEPTED".equals(event)
                || "FINGERPRINT_DIRECT_ACCEPTED".equals(event)) {
            FaceIslandFingerprintFlow.Token token = owner instanceof FaceIslandFingerprintFlow.Token
                    ? (FaceIslandFingerprintFlow.Token) owner : null;
            if (token == null || token.acceptedAt < 0 || !FaceIslandFingerprintFlow.valid(token,
                    monitor, currentUser(), boundary, lockRequest, now)) {

                return;
            }
            // 先终结旧周期，再交接已按当前边界验证的结果，避免新锁屏沿用旧关闭标记。
            syncSystem(now);
            if (closedUntilRelock) return;
            pendingFingerprintDirect = "FINGERPRINT_DIRECT_ACCEPTED".equals(event);
            pendingFingerprint = token;
            syncSystem(now);
            replayFingerprint(now);

            updatePresentation(now);
            return;
        }
        syncSystem(now);
        if ("SYSTEM_STATE".equals(event)) { updatePresentation(now); return; }
        FaceIslandAuthRequest auth = owner instanceof FaceIslandAuthRequest ? (FaceIslandAuthRequest) owner : null;
        if (auth != null && (auth.screenBoundary != boundary || auth.showRequest != lastShowRequest
                || auth.repository != repository || auth.user != currentUser())) {

            updatePresentation(now);
            return;
        }
        if ("AUTH_START".equals(event) && auth != null) {
            if (auth.id < latestAuthRequest) {

                updatePresentation(now);
                return;
            }
            latestAuthRequest = auth.id;
        }
        if (("HIDE".equals(event) || "HIDE_CANCELLED".equals(event))
                && (owner != mediator || lockRequest != lastShowRequest)) {

            updatePresentation(now);
            return;
        }
        if ("HIDE_ANIMATION_FINISHED".equals(event)) {
            FaceIslandExitCallback.Token exit = FaceIslandExitCallback.consume(
                    owner, mediator, currentUser(), boundary, lockRequest);
            if (exit == null || lockRequest != lastShowRequest) {
                updatePresentation(now);
                return;
            }
            owner = exit;
        }
        boolean currentPrecycleEvent = auth != null && auth.id == state.authRequest
                && auth.screenBoundary == boundary && at >= auth.startedAt;
        if (!state.active || (at < cycleStartedMs && !currentPrecycleEvent)) {
            if (deferWakeEvent(event, owner, user, code, flag, detail, at, boundary, lockRequest)) {
                if (state.active) replayWakeEvents(SystemClock.elapsedRealtime(), lastShowRequest);
                updatePresentation(SystemClock.elapsedRealtime());
                return;
            }

            return;
        }
        handleActiveEvent(event, owner, user, code, flag, detail, at);
        updatePresentation(now);
    }

    /** 主线程处理已归属本周期的事件，唤醒前的真实事件也复用同一路径。 */
    private void handleActiveEvent(String event, Object owner, int user, int code, boolean flag,
                                   String detail, long at) throws Exception {
        long visualNow = SystemClock.elapsedRealtime();
        if ("AUTH_START".equals(event)) {
            FaceIslandAuthRequest request = owner instanceof FaceIslandAuthRequest ? (FaceIslandAuthRequest) owner : null;
            if (request != null && request.user == state.user && request.repository == repository) {
                boolean reopen = retryPending || displaySelection.superHidden();
                if (!state.authStart(at, request.id, visualNow)) return;
                clearInitialResultObservation();
                if (reopen) {
                    if (FaceAnimationMode.SUPER_ONLY.equals(animationCoordinator.mode())) {
                        // 保留隐藏条目的绑定，显示更新会接续原生展开动画。
                        displaySelection.setSuperHidden(state.cycle, false);
                    } else {
                        // 组合重试直接进入中岛，清理旧条目时沿用其隐藏姿态。
                        removePublished();
                        displaySelection.automatic();
                    }
                    localFaceAuth.cancel("RETRY_STARTED");
                }
                currentFaceRequest = request;
                middleResult = null;
                middleSuccessFinished = middleVisualUnavailable = false;
                holeRetryWindow.clear();
                observedAuth = true;
                retryPending = false;
                FaceIslandCredentialFlow.clear();
                animationCoordinator.authStarted(state.cycle, at);
                localFaceHandoffReady = false;
                startLocalFaceIfVisible();

            }
        } else if ("AUTH_STOP".equals(event)) {
            long request = owner instanceof FaceIslandAuthRequest ? ((FaceIslandAuthRequest) owner).id : -1;
            if (!state.isCurrentAuth(request) || state.successLatched) return;
            FaceIslandAuthStopReason reason;
            try { reason = FaceIslandAuthStopReason.valueOf(detail); }
            catch (IllegalArgumentException error) { reason = FaceIslandAuthStopReason.STOPPED; }
            // 仓库完成回调只携带仓库对象，新请求仍在运行时不能借它结束扫描。
            if (reason == FaceIslandAuthStopReason.STOPPED && readFlowBool(repository, "_isAuthRunning")) return;
            observedAuth = false;
            state.authStop(at, request, visualNow);
            finishStoppedFace(reason, at);

        } else if ("DETECTION".equals(event)) {
            observedDetect = readFlowBool(repository, "_isDetectRunning");
            state.detection(observedDetect);
        } else if ("FACE_PRODUCED".equals(event)) {
            // 原结果用户来自生产回调，不从当前用户反推。
            long request = owner instanceof FaceIslandAuthRequest ? ((FaceIslandAuthRequest) owner).id : -1;
            state.produced(user, request, at);

        } else if ("FACE_ACCEPTED".equals(event)) {
            long request = owner instanceof FaceIslandAuthRequest ? ((FaceIslandAuthRequest) owner).id : -1;
            String blocked = !state.matchesProduced(user, request, at) ? "NO_MATCHING_PRODUCED" : faceBlockReason(user);
            boolean accepted = blocked == null && state.success(user, "FACE", true, at, visualNow);
            if (accepted) {
                state.expectFirstProcessFrame(at);
                if (isMiddleOnly()) {
                    holeRetryWindow.clear();
                    if (displaySuppressed || asleep) {
                        middleSuccessFinished = true;
                    } else if (localFaceAuth.isManuallyHidden(state.cycle)
                            || localFaceAuth.isActive(state.cycle, request)) {
                        localFaceAuth.showSuccess(this, state.cycle, request);
                        middleSuccessFinished = localFaceAuth.isResultFinished(state.cycle);
                    } else {
                        showMiddleAcceptedSuccess("FACE", request);
                    }
                } else if (FaceAnimationMode.MIDDLE_PLUS_SUPER.equals(animationCoordinator.mode())) {
                    if (displaySuppressed || asleep) {
                        localFaceHandoffReady = true;
                    } else {
                        localFaceAuth.showSuccess(this, state.cycle, request);
                        if (!localFaceAuth.isActive(state.cycle, request)) {
                            localFaceHandoffReady = true;
                        }
                    }
                }
            }


        } else if ("CREDENTIAL_CHECKED".equals(event)) {
            String kind = credentialKind(owner, code);
            state.credentialChecked(user, kind, at);

        } else if ("CREDENTIAL_REJECTED".equals(event)) {
            if (user == state.user) state.clearCredential();

        } else if ("MEDIATOR_DONE".equals(event)) {
            FaceIslandCredentialFlow.Token token = owner instanceof FaceIslandCredentialFlow.Token
                    ? (FaceIslandCredentialFlow.Token) owner : null;
            boolean accepted = token != null && token.cycle == state.cycle && token.round == state.round
                    && token.user == currentUser() && !FaceIslandReflect.boolField(mediator, "mGoingToSleep")
                    && state.acceptNonFaceSuccess(token.user, token.source, at, visualNow);
            if (accepted) onNonFaceSuccess(token.source, false);


        } else if ("HIDE".equals(event)) {
            FaceIslandCredentialFlow.cancel(mediator);
            boolean completed = state.requestHide(at);
            beginUnlockClose(completed ? "KEYGUARD_HIDE_FINISHED_EARLY" : "KEYGUARD_HIDE");
            if (completed) {
                FaceIslandRuntimeTrace.nativeFaceBridge("KEYGUARD_HIDE_FINISHED_EARLY", null, null, null,
                        "cycle=" + state.cycle + " goingAwayMs=" + state.goingAwayMs
                                + " closeAtMs=" + state.closeAtMs);
            }

        } else if ("HIDE_ANIMATION_FINISHED".equals(event)) {
            FaceIslandExitCallback.Token exit = owner instanceof FaceIslandExitCallback.Token
                    ? (FaceIslandExitCallback.Token) owner : null;
            if (exit != null && state.isCurrentExitCallback(exit.createdAt)
                    && state.hideAnimationFinished(at)) beginUnlockClose("KEYGUARD_HIDE_FINISHED");

        } else if ("HIDE_CANCELLED".equals(event)) {
            // 没有pending lock的系统取消仍将结束退锁，不撤销已确认的退出。
            state.cancelHideRequest();
            if (FaceIslandReflect.boolField(mediator, "mPendingLock")) {
                FaceIslandCredentialFlow.cancel(mediator);
                boolean valid = state.faceSuccess && faceBlockReason(state.user) == null
                        && readFlowBool(repository, "_isCurrentUserAuthenticated");
                state.cancelExit(valid, at);
                if (!valid) displaySelection.automatic();
                state.resumeSuperVisual(visualNow);
                if (isMiddleOnly() && valid) localFaceAuth.onSceneExitCancelled(state.cycle);
                else localFaceAuth.cancel("HIDE_CANCELLED");
                localFaceHandoffReady = valid;
                animationCoordinator.cancel("HIDE_CANCELLED");
                currentFaceRequest = null;

            } else {

            }
        }
    }

    private boolean deferWakeEvent(String event, Object owner, int user, int code, boolean flag,
                                    String detail, long at, long boundary, long lockRequest) throws Exception {
        FaceIslandWakeBuffer.Event item = new FaceIslandWakeBuffer.Event(event, owner, user, code, flag, detail, at);
        FaceIslandAuthRequest request = owner instanceof FaceIslandAuthRequest ? (FaceIslandAuthRequest) owner : null;
        boolean saved = false;
        boolean oldTimestampForCurrentRequest = request != null
                && request.id == latestAuthRequest && at < cycleStartedMs;
        if ("AUTH_START".equals(event) && request != null
                && (!state.active || state.round == 0 || oldTimestampForCurrentRequest)
                && !closedUntilRelock
                && request.user == currentUser() && request.repository == repository
                && request.screenBoundary == boundary
                && (request.showRequest < 0 || lastShowRequest < 0
                    || request.showRequest == lastShowRequest)
                && SystemClock.elapsedRealtime() - request.startedAt <= FaceIslandWakeBuffer.MAX_WAIT_MS) {
            wakeEvents.start(request, repository, request.user, boundary, request.showRequest, request.startedAt, item);
            FaceIslandRuntimeTrace.wakeBuffer("SAVE", "AUTH_START request=" + request.id);
            saved = true;
        } else if (!state.active && request != null && ("FACE_PRODUCED".equals(event)
                || "FACE_ACCEPTED".equals(event) || "AUTH_STOP".equals(event))) {
            saved = wakeEvents.append(request, item);
            FaceIslandRuntimeTrace.wakeBuffer(saved ? "SAVE" : "REJECT",
                    event + " request=" + request.id);
        } else if (!state.active && ("HIDE".equals(event)
                || "HIDE_ANIMATION_FINISHED".equals(event))) {
            saved = wakeEvents.appendExit(item, boundary, lockRequest);
            FaceIslandRuntimeTrace.wakeBuffer(saved ? "SAVE" : "REJECT", event);
        }

        return saved;
    }

    private void replayWakeEvents(long now, long showRequest) throws Exception {
        java.util.List<FaceIslandWakeBuffer.Event> events = wakeEvents.peek(repository, state.user,
                invalidationSequence.get(), showRequest, now);
        if (events.isEmpty()) return;
        java.util.ArrayList<FaceIslandWakeBuffer.Event> processed =
                new java.util.ArrayList<FaceIslandWakeBuffer.Event>();
        for (FaceIslandWakeBuffer.Event item : events) {
            try {
                handleActiveEvent(item.name, item.owner, item.user, item.code, item.flag, item.detail, item.at);
                processed.add(item);
            } catch (Throwable error) {
                FaceIslandRuntimeTrace.wakeBuffer("REPLAY_ERROR",
                        item.name + " reason=" + error.getClass().getSimpleName());
                break;
            }
        }
        wakeEvents.drop(processed);
        FaceIslandRuntimeTrace.wakeBuffer("REPLAY", "count=" + processed.size()
                + " total=" + events.size());
    }

    /** 指纹与人脸各自保存候选，AOD 直接退锁可先于可见周期提交。 */
    private void replayFingerprint(long now) throws Exception {
        FaceIslandFingerprintFlow.Token token = pendingFingerprint;
        if (token == null) return;
        if (!FaceIslandFingerprintFlow.valid(token, monitor, currentUser(), invalidationSequence.get(), lastShowRequest, now)) {
            pendingFingerprint = null;
            pendingFingerprintDirect = false;

            return;
        }
        if (!state.active || asleep) return;
        boolean direct = pendingFingerprintDirect;
        pendingFingerprint = null;
        pendingFingerprintDirect = false;
        if (FaceIslandFingerprintFlow.consume(token, monitor, state.user, invalidationSequence.get(), lastShowRequest, now)) {
            // AOD 候选已通过两秒期限，视觉从有效亮屏交接开始，原放行时刻仅作事实日志。
            boolean accepted = state.acceptNonFaceSuccess(token.user, "FINGERPRINT", token.acceptedAt, now);
            if (accepted) {
                FaceIslandRuntimeTrace.nativeFaceBridge("FINGERPRINT_MIDDLE_POLICY", null, null, null,
                        "originNonInteractive=" + token.fromNonInteractive + " direct=" + direct
                                + " middleOnly=" + isMiddleOnly() + " showAod=" + aodFingerprintMiddleEnabled);
                if (isMiddleOnly() && (!token.fromNonInteractive || !aodFingerprintMiddleEnabled)) {
                    suppressAodFingerprintMiddle();
                } else {
                    onNonFaceSuccess("FINGERPRINT", RuntimeSettings.hideAfterFingerprintUnlock());
                }
                if (direct) {
                    // 直达指纹唤醒分支没有退锁完成回调，认证事件发生时即已进入桌面。
                    state.goingAway(now);
                }
            }

        }
    }

    /** 保留系统已接受的成功，只撤销关闭开关对应的息屏指纹视觉。 */
    private void suppressAodFingerprintMiddle() {
        holeRetryWindow.clear();
        localFaceAuth.cancel("AOD_FINGERPRINT_MIDDLE_DISABLED");
        middleResult = null;
        middleSuccessFinished = true;
        middleVisualUnavailable = false;
        fingerprintHiddenForCycle = false;
        animationCoordinator.nonFaceSuccess("FINGERPRINT");
        removeNativeFace();
        if (data != null) removePublished();
        FaceIslandRuntimeTrace.nativeFaceBridge("AOD_FINGERPRINT_MIDDLE_DISABLED", null, null, null,
                "cycle=" + state.cycle + " accepted=true");
    }

    /** 系统接受成功后再决定其视觉，不改写实际认证结果。 */
    private void onNonFaceSuccess(String source, boolean hidden) {
        clearInitialResultObservation();
        if (isMiddleOnly()) {
            holeRetryWindow.clear();
            fingerprintHiddenForCycle = false;
            animationCoordinator.nonFaceSuccess(source);
            if (localFaceAuth.isManuallyHidden(state.cycle)) {
                middleSuccessFinished = localFaceAuth.isResultFinished(state.cycle);
            } else if (displaySuppressed || asleep) {
                localFaceAuth.cancel("MIDDLE_RESULT_NOT_VISIBLE");
                middleResult = null;
                middleSuccessFinished = true;
            } else {
                showMiddleAcceptedSuccess(source, state.round);
            }
            removeNativeFace();
            if (data != null) removePublished();
            return;
        }
        displaySelection.automatic();
        superVisibility.release();
        beginUnlockClose(source + "_TAKEOVER");
        fingerprintHiddenForCycle = hidden;
        animationCoordinator.nonFaceSuccess(source);
        removeNativeFace();
        lastPublishMs = -10000L;
        if (hidden) {
            closedUntilRelock = true;
            state.dismissResultHold();
            state.resultCollapseCompleted();
            removePublished();
        }
        FaceIslandRuntimeTrace.nativeFaceBridge("NON_FACE_TAKEOVER", null, null, null,
                "cycle=" + state.cycle + " request=" + state.authRequest
                        + " source=" + source + " hidden=" + hidden);
    }

    /** 系统退锁优先于剩余人脸阶段，普通回收与超级岛桌面计时分别完成。 */
    private void beginUnlockClose(String reason) {
        if (!state.successLatched) clearInitialResultObservation();
        if (isMiddleOnly()) {
            holeRetryWindow.clear();
            if (state.successLatched && state.goingAwayMs >= 0) {
                localFaceAuth.onSceneExited(this, state.cycle, state.goingAwayMs);
            }
            return;
        }
        // 识别后收起等待已接受的人脸结果完成本次交接，退锁事实由状态层独立记录。
        if (state.collapseAfterResult() && state.faceSuccess && !displaySelection.middle()
                && localFaceAuth.isActive(state.cycle)) return;
        displaySelection.finishMiddle();
        long now = SystemClock.elapsedRealtime();
        state.resumeSuperVisual(now);
        localFaceAuth.closeForUnlock(state.cycle, reason);
        localFaceHandoffReady = true;
        if (state.faceSuccess) animationCoordinator.localFaceAnimationFinished(now);
    }

    /** 已产生但尚未被系统接受的人脸结果沿用现有两秒关联窗口。 */
    private void finishStoppedFace(FaceIslandAuthStopReason reason, long at) {
        if (state.successLatched || state.matchesProduced(state.user, state.authRequest, at)) return;
        boolean failed = reason == FaceIslandAuthStopReason.FAILED || reason == FaceIslandAuthStopReason.ERROR;
        if (failed && !state.faceFailed(state.authRequest)) return;
        if (!failed) {
            state.clearFaceFailure();
            displaySelection.automatic();
            state.resumeSuperVisual(SystemClock.elapsedRealtime());
        }
        localFaceHandoffReady = false;
        animationCoordinator.cancel(reason.name());
        if (failed && FaceAnimationMode.SUPER_ONLY.equals(animationCoordinator.mode())) {
            state.expectResultVisual(SystemClock.elapsedRealtime());
            return;
        }
        if (failed) {
            localFaceAuth.showFailure(this, state.cycle, state.authRequest);
        } else {
            localFaceAuth.close(this, state.cycle, reason.name());
        }
        if (!displaySelection.superIsland()) removePublished();
        if (failed && !localFaceAuth.isActive(state.cycle)) completeFailureHandoff(state.authRequest);
    }

    /** 失败中岛到达交接点后允许超级岛显示闭合锁头与当前失败结果。 */
    private boolean completeFailureHandoff(long request) {
        if (!state.finishFaceFailure(request)) return false;
        if (isMiddleOnly()) return true;
        animationCoordinator.localFaceAnimationFinished(SystemClock.elapsedRealtime());
        lastPublishMs = -10000L;
        FaceIslandRuntimeTrace.nativeFaceBridge("LOCAL_FAILED_SUPER_READY", null, null, null,
                "cycle=" + state.cycle + " request=" + request + " success=false");
        return true;
    }

    /** 遮挡解除后只恢复当前仍有效的实际认证请求。 */
    private void startLocalFaceIfVisible() {
        if (!state.active || displaySuppressed || asleep || !state.authRunning || state.successLatched
                || !FaceAnimationMode.usesMiddle(animationCoordinator.mode())) return;
        if (displaySelection.superIsland()) {
            localFaceAuth.prepareHiddenScanning(state.cycle, state.authRequest);
            displaySelection.complete(state.cycle);
            return;
        }
        if (!localFaceAuth.startScanning(this, state.cycle, state.authRequest)) {
            localFaceHandoffReady = true;
            if (isMiddleOnly()) middleWindowUnavailable();
        }
    }

    private void refresh(long now) throws Exception {
        if (!RuntimeSettings.lockscreenEnabled()) {
            holeRetryWindow.clear();
            // 独立开关关闭后仍保留共用宿主，但必须归还原生视图的显示权。
            FaceIslandHooks.restoreNativeFaceViewMasks();
            FaceIslandPluginFaceFilter.restoreAll();
        }
        syncSystem(now);
        nativeFacePreview.refresh(this);
        localFacePreview.refresh(this);
        if (repository != null && state.active && !debugPreview) {
            boolean rawAuth = readFlowBool(repository, "_isAuthRunning");
            boolean rawDetect = readFlowBool(repository, "_isDetectRunning");
            cancellation = readFlowBool(repository, "cancellationInProgress");
            if (rawAuth != observedAuth) {
                observedAuth = rawAuth;
                // true 只能来自实际 authenticate 的独立请求，不能靠轮询猜测请求身份。
                if (!rawAuth && state.authRunning && currentFaceRequest != null
                        && state.isCurrentAuth(currentFaceRequest.id)) {
                    state.authStop(now, currentFaceRequest.id);
                    finishStoppedFace(currentFaceRequest.failureObserved
                            ? FaceIslandAuthStopReason.FAILED : FaceIslandAuthStopReason.STOPPED, now);
                }

            }
            if (rawDetect != observedDetect) {
                observedDetect = rawDetect;
                state.detection(rawDetect);

            }
            if (retryPending && now - retryAtMs > 1500) {
                retryPending = false;

            }
        }
        updatePresentation(now);
        FaceIslandKeyguardStatusBar.refresh();
    }

    private void syncSystem(long now) throws Exception {
        if (mediator == null || monitor == null) return;
        applyInvalidation();
        if (!RuntimeSettings.lockscreenEnabled()) {
            if (debugPreview) stopDebugPreview("MODULE_DISABLED");
            localFaceAuth.cancel("MODULE_DISABLED");
            if (state.active) cleanup("MODULE_DISABLED");
            return;
        }
        int selectedUser = currentUser();
        showing = FaceIslandReflect.boolField(mediator, "mShowing");
        interactive = FaceIslandReflect.boolField(mediator, "mDeviceInteractive");
        asleep = sleepRequested || FaceIslandReflect.boolField(mediator, "mGoingToSleep")
                || FaceIslandReflect.boolField(mediator, "mDozing")
                || FaceIslandReflect.boolField(mediator, "mAodShowing") || !interactive;
        boolean wasSuppressed = displaySuppressed;
        displaySuppressed = FaceIslandReflect.boolField(mediator, "mOccluded");
        Object request = FaceIslandReflect.optionalField(mediator, "mLastShowRequest");
        long showRequest = request instanceof Number ? ((Number) request).longValue() : -1;
        boolean relocked = lastShowRequest >= 0 && showRequest >= 0 && lastShowRequest != showRequest;
        lastShowRequest = showRequest;
        if (selectedUser != state.user || relocked) localFaceAuth.cancelDetachedExit("LOCK_BOUNDARY_CHANGED");
        boolean debugRequested = RuntimeSettings.isDebugPreviewActive();
        if (debugPreview && (!debugRequested || asleep || selectedUser < 0
                || selectedUser != state.user)) {
            stopDebugPreview(!debugRequested ? "DEBUG_PREVIEW_EXPIRED" : "DEBUG_PREVIEW_UNAVAILABLE");
        }
        if (debugRequested && !debugPreview && !state.active && interactive
                && selectedUser >= 0 && now >= debugPreviewSuppressedUntilMs) {
            startDebugPreview(selectedUser, now);
        }
        if (state.active) refreshActiveGeometry();
        if (asleep || relocked) closedUntilRelock = false;
        if (state.active && !debugPreview && (selectedUser != state.user || asleep || relocked)) {
            cleanup(selectedUser != state.user ? "USER_SWITCH" : asleep ? "SCREEN_OFF_OR_AOD" : "NEW_LOCK_REQUEST");
        }
        if (state.active && !debugPreview && displaySuppressed && !wasSuppressed) {
            if (!isMiddleOnly() && (state.collapseAfterResult() || "FINGERPRINT".equals(state.source))) {
                state.pauseSuperVisual(now);
            }
            holeRetryWindow.clear();
            if (!isMiddleOnly() || !localFaceAuth.suspendHeldResult(state.cycle)) {
                localFaceAuth.cancel("KEYGUARD_OCCLUDED");
                if (isMiddleOnly() && state.successLatched) middleSuccessFinished = true;
            }
            displaySelection.complete(state.cycle);
            completeFailureHandoff(state.authRequest);
            localFaceHandoffReady = state.successLatched && state.faceSuccess;
            removePublished();
        } else if (state.active && !displaySuppressed && wasSuppressed) {
            if (!isMiddleOnly() && (state.collapseAfterResult() || "FINGERPRINT".equals(state.source))) {
                state.resumeSuperVisual(now);
            }
            if (isMiddleOnly()) localFaceAuth.restoreHeldResult(this, state.cycle);
            if (displaySelection.middle() && canSwitchPresentation()) {
                displaySelection.automatic();
                restoreMiddleFromSuper();
            }
            if (state.authRunning && !readFlowBool(repository, "_isAuthRunning")) {
                state.authStop(now, state.authRequest);
                finishStoppedFace(FaceIslandAuthStopReason.STOPPED, now);
            } else {
                startLocalFaceIfVisible();
            }
        }
        boolean wakeSuccess = wakeEvents.hasAccepted(repository, selectedUser, invalidationSequence.get(), showRequest, now)
                || (pendingFingerprint != null && FaceIslandFingerprintFlow.valid(pendingFingerprint, monitor,
                        selectedUser, invalidationSequence.get(), showRequest, now));
        if (!debugPreview && !asleep && !closedUntilRelock && selectedUser >= 0 && !state.active && !displaySuppressed
                && ((showing && !FaceIslandReflect.boolField(mediator, "mHiding")) || wakeSuccess)) {
            localFaceAuth.cancelDetachedExit("NEW_CYCLE");
            cancelSleepExit();
            state.begin(selectedUser, now, RuntimeSettings.desktopExitHoldMs(),
                    LockscreenCollapseMode.AFTER_RESULT.equals(RuntimeSettings.lockscreenCollapseMode()),
                    RuntimeSettings.lockscreenSuccessHoldMs());
            checkGlyphMode = RuntimeSettings.isCheckGlyphMode();
            isDynamicLoopGlyphMode = RuntimeSettings.isDynamicLoopGlyphMode();
            lockStyle = RuntimeSettings.lockStyle();
            animationCoordinator.begin(state.cycle, now);
            localFaceAuth.configureMiddleOnly(isMiddleOnly(), state.collapseAfterResult());
            localFaceAuth.configureLockscreenCollapse(state.collapseAfterResult(),
                    state.resultHoldMs(), state.successExitHoldMs());
            aodFingerprintMiddleEnabled = RuntimeSettings.aodFingerprintMiddleEnabled();
            holeRetryWindow.clear();
            middleResult = null;
            middleSuccessFinished = middleVisualUnavailable = false;
            middleGoneObservedAt = -1;
            displaySelection.begin(state.cycle,
                    FaceAnimationMode.MIDDLE_PLUS_SUPER.equals(animationCoordinator.mode()));
            localFaceHandoffReady = false;
            fingerprintHiddenForCycle = false;
            currentFaceRequest = null;
            clearNativeFaceState();
            cycleStartedMs = now;
            observedAuth = observedDetect = false;
            retryPending = false;

            replayWakeEvents(now, showRequest);
        }
        if (!debugPreview) replayFingerprint(now);
    }

    private void applyInvalidation() {
        long sequence = invalidationSequence.get();
        if (sequence == appliedInvalidationSequence) return;
        appliedInvalidationSequence = sequence;
        wakeEvents.clear();
        if (pendingFingerprint != null && pendingFingerprint.boundary != sequence) {
            pendingFingerprint = null;
            pendingFingerprintDirect = false;
        }
        if (state.active && invalidatedAtMs >= cycleStartedMs) {
            if (debugPreview) stopDebugPreview("SCREEN_OFF_OR_AOD_SIGNAL");
            else cleanup("SCREEN_OFF_OR_AOD_SIGNAL");
        }
        closedUntilRelock = false;
    }

    private void startDebugPreview(int user, long now) {
        displaySelection.end();
        localFaceAuth.cancelDetachedExit("DEBUG_PREVIEW");
        cancelSleepExit();
        state.begin(user, now);
        checkGlyphMode = RuntimeSettings.isCheckGlyphMode();
        isDynamicLoopGlyphMode = RuntimeSettings.isDynamicLoopGlyphMode();
        lockStyle = RuntimeSettings.lockStyle();
        cycleStartedMs = now;
        debugPreview = true;
        appliedWidthPercent = RuntimeSettings.widthPercent();
        appliedIconEdgeOffsetDp = RuntimeSettings.iconEdgeOffsetDp();
        retryPending = false;
        observedAuth = observedDetect = false;
    }

    private void stopDebugPreview(String reason) {
        if (!debugPreview) return;
        debugPreview = false;
        if ("REAL_AUTH_EVENT".equals(reason)) {
            debugPreviewSuppressedUntilMs = SystemClock.elapsedRealtime() + 1000L;
        }
        appliedWidthPercent = appliedIconEdgeOffsetDp = -1;
        state.end(reason);
        animationCoordinator.end();
        removePublished();
        invalidateRenderers();
    }

    /** 设置变化后重建当前模块条目，让宽度和边缘间距立即生效。 */
    private void refreshActiveGeometry() {
        int width = RuntimeSettings.widthPercent();
        int offset = RuntimeSettings.iconEdgeOffsetDp();
        String previewStyle = debugPreview ? RuntimeSettings.lockStyle() : lockStyle;
        if (width == appliedWidthPercent && offset == appliedIconEdgeOffsetDp
                && previewStyle.equals(lockStyle)) return;
        lockStyle = previewStyle;
        appliedWidthPercent = width;
        appliedIconEdgeOffsetDp = offset;
        if (data != null) {
            removePublished();
            lastPublishMs = -10000L;
        }
    }

    private static boolean isRealAuthenticationEvent(String event) {
        return "AUTH_START".equals(event) || "AUTH_STOP".equals(event)
                || "FACE_PRODUCED".equals(event) || "FACE_ACCEPTED".equals(event)
                || "FINGERPRINT_ACCEPTED".equals(event)
                || "FINGERPRINT_DIRECT_ACCEPTED".equals(event)
                || "CREDENTIAL_CHECKED".equals(event) || "CREDENTIAL_REJECTED".equals(event)
                || "MEDIATOR_DONE".equals(event) || "HIDE".equals(event)
                || "HIDE_ANIMATION_FINISHED".equals(event)
                || "HIDE_CANCELLED".equals(event);
    }

    private int currentUser() throws Exception {
        Object selected = FaceIslandReflect.optionalField(mediator, "mSelectedUserInteractor");
        if (selected == null) selected = FaceIslandReflect.optionalField(monitor, "mSelectedUserInteractor");
        return FaceIslandReflect.number(FaceIslandReflect.call(selected, "getSelectedUserId"), -1);
    }

    private String faceBlockReason(int user) throws Exception {
        if (monitor == null) return "MONITOR_UNBOUND";
        if (currentUser() != user || state.user != user) return "USER_MISMATCH";
        if (asleep) return "ASLEEP";
        if (FaceIslandReflect.bool(FaceIslandReflect.call(monitor, "isSimPinSecure"))) return "SIM_PIN_SECURE";
        Object tracker = FaceIslandReflect.field(monitor, "mStrongAuthTracker");
        int bits = FaceIslandReflect.number(FaceIslandReflect.call(tracker, "getStrongAuthForUser", user), -1);
        if (bits < 0) return "STRONG_AUTH_UNKNOWN";
        if ((bits & 4096) != 0) return "SECURE_LOCK_CONFIRMATION_REQUIRED";
        ClassLoader loader = monitor.getClass().getClassLoader();
        Class<?> biometricType = Class.forName("android.hardware.biometrics.BiometricSourceType", false, loader);
        Object face = biometricType.getField("FACE").get(null);
        return FaceIslandReflect.bool(FaceIslandReflect.call(monitor, "isUnlockingWithBiometricAllowed", face))
                ? null : "FACE_BIOMETRIC_DISALLOWED";
    }

    private static boolean readFlowBool(Object owner, String name) throws Exception {
        return owner != null && FaceIslandReflect.bool(FaceIslandReflect.flow(FaceIslandReflect.field(owner, name)));
    }

    private static String credentialKind(Object owner, int explicit) {
        if (explicit == 1) return "PIN";
        if (explicit == 2) return "PASSWORD";
        if (explicit == 3) return "PATTERN";
        Object mode = FaceIslandReflect.optionalField(owner, "mSecurityMode");
        if (mode == null) mode = FaceIslandReflect.optionalField(owner, "mCurrentSecurityMode");
        if (mode == null) {
            Object outer = FaceIslandReflect.optionalField(owner, "this$0");
            mode = FaceIslandReflect.optionalField(outer, "mCurrentSecurityMode");
        }
        String text = String.valueOf(mode);
        if ("PIN".equalsIgnoreCase(text)) return "PIN";
        if ("Password".equalsIgnoreCase(text)) return "PASSWORD";
        if ("Pattern".equalsIgnoreCase(text)) return "PATTERN";
        return null;
    }

    private void updatePresentation(long now) throws Exception {
        if (!debugPreview && state.active) {
            // 只接受明确的系统字段值，避免读取失败或锁屏被遮挡时误判退锁完成。
            boolean confirmedGone = !asleep
                    && appliedInvalidationSequence == invalidationSequence.get()
                    && Boolean.TRUE.equals(FaceIslandReflect.optionalField(mediator, "mDeviceInteractive"))
                    && Boolean.FALSE.equals(FaceIslandReflect.optionalField(mediator, "mShowing"))
                    && Boolean.FALSE.equals(FaceIslandReflect.optionalField(mediator, "mOccluded"))
                    && Boolean.FALSE.equals(FaceIslandReflect.optionalField(mediator, "mPendingLock"));
            if (isMiddleOnly()) {
                middleGoneObservedAt = confirmedGone
                        ? (middleGoneObservedAt < 0 ? now : middleGoneObservedAt) : -1;
            }
            if (state.observeKeyguardGone(confirmedGone, now)) {
                beginUnlockClose("KEYGUARD_EXIT_FALLBACK");
                FaceIslandRuntimeTrace.nativeFaceBridge("KEYGUARD_EXIT_FALLBACK", null, null, null,
                        "cycle=" + state.cycle + " closeAtMs=" + state.closeAtMs);
            }
        }
        if (!debugPreview && state.active && (!showing || state.goingAwayMs >= 0)) {
            beginUnlockClose("KEYGUARD_EXIT_OBSERVED");
        }
        if (isMiddleOnly()) {
            updateMiddleOnlyPresentation(now);
            return;
        }
        updateResultCollapse(now);
        if (!displaySelection.superIsland()) superVisibility.release();
        if (state.tick(now)) {
            holeRetryWindow.clear();
            closedUntilRelock = true;
            // 超级岛按期结束，本地中岛仅接续已经开始的独立回收。
            localFaceAuth.closeForUnlock(state.cycle, "NORMAL_CLOSE");
            localFaceHandoffReady = false;
            currentFaceRequest = null;
            displaySelection.end();
            animationCoordinator.end();
            removeNativeFace();
            removePublished();
        }
        if (!debugPreview && (displaySuppressed || asleep || fingerprintHiddenForCycle)) {
            holeRetryWindow.clear();
            if (displaySuppressed && "FINGERPRINT".equals(state.source)) state.pauseSuperVisual(now);
            removePublished();
            invalidateRenderers();
            return;
        }
        if (!debugPreview && state.active && !state.authRunning && !state.successLatched
                && !state.matchesProduced(state.user, state.authRequest, now) && localFaceAuth.isScanning()) {
            finishStoppedFace(FaceIslandAuthStopReason.STOPPED, now);
        }
        if (!debugPreview && state.active && showing && displaySelection.middle()) {
            holeRetryWindow.clear();
            state.pauseSuperVisual(now);
            if (!displaySelection.switching()) removePublished();
            invalidateRenderers();
            return;
        }
        if (!debugPreview && state.active && displaySelection.superIsland()) {
            if (displaySelection.superHidden()) state.pauseSuperVisual(now);
            else state.resumeSuperVisual(now);
            boolean hidden = displaySelection.superHidden();
            if (displaySelection.canShowSuper() && (!hidden || data != null)) ensurePublished(now);
            if (!superVisibility.update(publishedReal, data, hidden, null,
                    FaceIslandKeyguardStatusBar::onNativeHideFrame) && hidden) {
                // 原生视图无法收回时撤下自有条目，挖孔入口仍能恢复当前结果。
                removePublished();
            }
            if (hidden && (data == null || superVisibility.isFullyHidden())) state.resultCollapseCompleted();
            updateHoleEntry(now);
            invalidateRenderers();
            return;
        }
        holeRetryWindow.clear();
        // 周期创建后先等待真实 authenticate；避免锁屏刚亮时出现空的超级岛。
        boolean lockedAfterFailure = state.isWaitingForRetry() && showing;
        boolean faceVisualReady = debugPreview || state.authRunning
                || state.successLatched || state.hasFaceFailure();
        if (state.active && !debugPreview && !faceVisualReady) {
            if (nativeFaceActive && animationCoordinator.allowModuleDisplay(state.cycle, now)) {
                removeNativeFace();
            }
            if (data != null) removePublished();
            invalidateRenderers();
            return;
        }
        // 只有人脸过程等待中岛交接；其他成功来源直接进入已有超级岛。
        if (state.active && !debugPreview
                && FaceAnimationMode.MIDDLE_PLUS_SUPER.equals(animationCoordinator.mode())
                && (!state.successLatched || state.faceSuccess)
                && !lockedAfterFailure
                && !localFaceHandoffReady) {
            if (data != null) removePublished();
            invalidateRenderers();
            return;
        }
        boolean nativeFinished = debugPreview
                || (state.successLatched && !state.faceSuccess)
                || animationCoordinator.allowModuleDisplay(state.cycle, now);
        if (state.active && (!displaySuppressed || debugPreview) && nativeFinished) {
            if (!debugPreview) removeNativeFace();
            ensurePublished(now);
        }
        else if (data != null) removePublished();
        invalidateRenderers();
    }

    /** 结果末帧和中岛交接完成后再收回，认证周期仍等待真正的退锁或重试。 */
    private void updateResultCollapse(long now) {
        if (debugPreview || !state.active || asleep || displaySuppressed || fingerprintHiddenForCycle
                || displaySelection.middle() || displaySelection.switching() || localFaceAuth.isActive(state.cycle)) return;
        if (state.hasFaceFailure() && !state.isWaitingForRetry()
                && FaceAnimationMode.SUPER_ONLY.equals(animationCoordinator.mode())
                && state.frame(now).phase == FaceIslandMotion.PHASE_IDLE) {
            completeFailureHandoff(state.authRequest);
        }
        state.expectResultVisual(now);
        if (!state.resultCollapseHandled() && state.collapseAfterResult()
                && (state.successLatched || state.hasFaceFailure())) {
            if (state.isExitRequested() && !state.successLatched) {
                clearInitialResultObservation();
                return;
            }
            if (!state.resultVisualReadyOrTimedOut(now) || data == null) return;
            if (initialResultData != data || initialResultCycle != state.cycle
                    || initialResultRequest != state.authRequest || initialResultRound != state.round
                    || initialResultView != state.viewGen) {
                final Object expectedData = data;
                final long cycle = state.cycle;
                final long request = state.authRequest;
                final long round = state.round;
                final long view = state.viewGen;
                initialResultData = data;
                initialResultCycle = cycle;
                initialResultRequest = request;
                initialResultRound = round;
                initialResultView = view;
                initialResultReady = false;
                initialResultVisibility.observeInitial(publishedReal, expectedData, () -> {
                    if (data != expectedData || !isCurrent(cycle) || state.authRequest != request
                            || state.round != round || state.viewGen != view) return;
                    initialResultReady = true;
                    try { updatePresentation(SystemClock.elapsedRealtime()); }
                    catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }
                });
            }
            if (!initialResultReady) return;
        }
        if (state.consumeResultCollapse(now)) {
            if (state.hasFaceFailure()) completeFailureHandoff(state.authRequest);
            displaySelection.setSuperHidden(state.cycle, true);
            FaceIslandRuntimeTrace.nativeFaceBridge("RESULT_AUTO_COLLAPSE", null, null, null,
                    "cycle=" + state.cycle + " round=" + state.round + " source=" + state.source);
        }
    }

    /** 含超级岛模式由同一挖孔入口接收恢复和重试，避免两层透明窗口抢手势。 */
    private void updateHoleEntry(long now) {
        boolean available = canUseHole() && displaySelection.superHidden()
                && (data == null || superVisibility.isFullyHidden());
        long cycle = state.cycle, request = state.authRequest;
        boolean restore = available && canRestoreSuperFromHole(now);
        boolean retry = available && canRetryFromHole(now);
        boolean swipe = available && (state.authRunning || state.successLatched || state.hasFaceFailure());
        holeRetryWindow.update(context, restore || retry || swipe,
                restore || retry ? () -> onHoleClicked(cycle, request) : null,
                swipe ? () -> onHoleSwiped(cycle, request) : null,
                restore, KEY);
    }

    /** 仅中岛周期由结果视觉和真实退出共同收尾，不沿用超级岛关闭期限。 */
    private void updateMiddleOnlyPresentation(long now) throws Exception {
        if (data != null) removePublished();
        if (!state.active || asleep || displaySuppressed) {
            holeRetryWindow.clear();
            return;
        }
        if (!state.authRunning && !state.successLatched
                && !state.matchesProduced(state.user, state.authRequest, now) && localFaceAuth.isScanning()) {
            finishStoppedFace(FaceIslandAuthStopReason.STOPPED, now);
        }
        boolean exited = state.goingAwayMs >= 0 || (!state.successLatched && middleGoneObservedAt >= 0
                && now - middleGoneObservedAt >= 1000L);
        if (exited) {
            holeRetryWindow.clear();
            if (state.successLatched) {
                localFaceAuth.onSceneExited(this, state.cycle, state.goingAwayMs);
                if (middleSuccessFinished || localFaceAuth.isResultFinished(state.cycle) || middleVisualUnavailable) {
                    closedUntilRelock = true;
                    cleanup("MIDDLE_ONLY_SUCCESS_END");
                }
            } else {
                closedUntilRelock = true;
                cleanup("MIDDLE_ONLY_KEYGUARD_EXIT");
            }
            return;
        }
        long holeCycle = state.cycle, holeRequest = state.authRequest;
        boolean restore = canRestoreMiddleFromHole(now);
        holeRetryWindow.update(context, restore || canRetryFromHole(now),
                () -> onHoleClicked(holeCycle, holeRequest), restore);
    }

    /** 使用当前周期锁存的模式，避免设置中途变化改写已有认证。 */
    private boolean isMiddleOnly() {
        return animationCoordinator.hasCycle() && FaceAnimationMode.MIDDLE_ONLY.equals(animationCoordinator.mode());
    }

    /** 已确认的成功使用独立视觉身份，不能借用不存在的人脸请求。 */
    private void showMiddleAcceptedSuccess(String source, long originId) {
        middleResult = new FaceIslandMiddleResultRequest("LOCKSCREEN", state.user, state.cycle, originId, source);
        middleSuccessFinished = false;
        middleVisualUnavailable = false;
        if (!localFaceAuth.showAcceptedSuccess(this, middleResult)) middleWindowUnavailable();
    }

    private void middleWindowUnavailable() {
        middleVisualUnavailable = true;
        if (state.successLatched) middleSuccessFinished = true;
        FaceIslandHooks.restoreNativeFaceViewMasks();
        FaceIslandPluginFaceFilter.restoreAll();
    }

    /** 已隐藏的真实识别只恢复画面，不使用失败后的重试资格。 */
    private boolean canRestoreMiddleFromHole(long now) {
        if (!isMiddleOnly() || !state.active || !state.authRunning || state.successLatched
                || state.isExitRequested() || !showing || !interactive
                || asleep || displaySuppressed || debugPreview || retryPending
                || !RuntimeSettings.lockscreenEnabled()
                || appliedInvalidationSequence != invalidationSequence.get()
                || currentFaceRequest == null || currentFaceRequest.id != state.authRequest
                || currentFaceRequest.repository != repository
                || state.matchesProduced(state.user, state.authRequest, now)
                || !localFaceAuth.canRestoreHiddenScanning(state.cycle, state.authRequest)) return false;
        try {
            return readFlowBool(repository, "_isAuthRunning")
                    && !readFlowBool(repository, "cancellationInProgress");
        } catch (Throwable error) {
            FaceIslandErrorLog.probe("读取认证运行状态失败", error);
            return false;
        }
    }

    /** 所有挖孔操作都需要当前锁屏与可交互屏幕，真实退锁后撤销入口。 */
    private boolean canUseHole() {
        return state.active && showing && interactive && !state.isExitRequested()
                && !asleep && !displaySuppressed && !debugPreview && !fingerprintHiddenForCycle
                && RuntimeSettings.lockscreenEnabled()
                && appliedInvalidationSequence == invalidationSequence.get();
    }

    private boolean canRestoreSuperFromHole(long now) {
        if (!canUseHole() || isMiddleOnly() || !displaySelection.superHidden()
                || !state.authRunning || state.successLatched || retryPending
                || currentFaceRequest == null || !state.isCurrentAuth(currentFaceRequest.id)
                || currentFaceRequest.repository != repository
                || state.matchesProduced(state.user, state.authRequest, now)) return false;
        try {
            return readFlowBool(repository, "_isAuthRunning")
                    && !readFlowBool(repository, "cancellationInProgress");
        } catch (Throwable error) {
            FaceIslandErrorLog.probe("读取认证运行状态失败", error);
            return false;
        }
    }

    /** 横滑只恢复当前画面，不调用认证接口。 */
    private void onHoleSwiped(long expectedCycle, long expectedRequest) {
        try {
            long now = SystemClock.elapsedRealtime();
            syncSystem(now);
            if (!isCurrent(expectedCycle) || state.authRequest != expectedRequest || isMiddleOnly()
                    || !canUseHole() || !displaySelection.superHidden()
                    || !(state.authRunning || state.successLatched || state.hasFaceFailure())) return;
            if (!displaySelection.setSuperHidden(expectedCycle, false)) return;
            holeRetryWindow.clear();
            state.resumeSuperVisual(now);
            lastPublishMs = -10000L;
            updatePresentation(now);
            FaceIslandKeyguardStatusBar.refresh();
        } catch (Throwable error) {
            holeRetryWindow.clear();
            FaceIslandRuntimeTrace.nativeFaceBridge("HOLE_RESTORE_ERROR", null, null, null,
                    "error=" + error.getClass().getSimpleName());
        }
    }

    /** 同一挖孔入口按点击时的真实状态选择恢复扫描或请求失败重试。 */
    private void onHoleClicked(long expectedCycle, long expectedRequest) {
        if (!isCurrent(expectedCycle) || state.authRequest != expectedRequest) return;
        long now = SystemClock.elapsedRealtime();
        try {
            syncSystem(now);
            if (!isCurrent(expectedCycle) || state.authRequest != expectedRequest) return;
            if (canRestoreMiddleFromHole(now)) {
                holeRetryWindow.clear();
                if (localFaceAuth.restoreHiddenScanning(this, expectedCycle, expectedRequest)) {
                    middleSuccessFinished = middleVisualUnavailable = false;
                    FaceIslandRuntimeTrace.nativeFaceBridge("MIDDLE_RESTORE_FROM_HOLE", null, null, null,
                            "cycle=" + expectedCycle + " request=" + expectedRequest + " authRestarted=false");
                } else {
                    middleWindowUnavailable();
                }
                updatePresentation(now);
            } else if (canRestoreSuperFromHole(now)) {
                if (FaceAnimationMode.MIDDLE_PLUS_SUPER.equals(animationCoordinator.mode())) {
                    restoreMiddleFromSuper();
                    updatePresentation(now);
                } else {
                    onHoleSwiped(expectedCycle, expectedRequest);
                }
            } else if (canRetryFromHole(now)) {
                retry();
            } else {
                if (isMiddleOnly()) holeRetryWindow.clear();
                else updateHoleEntry(now);
            }
        } catch (Throwable error) {
            holeRetryWindow.clear();
            FaceIslandRuntimeTrace.nativeFaceBridge("MIDDLE_HOLE_CLICK_ERROR", null, null, null,
                    "error=" + error.getClass().getSimpleName());
        }
    }

    private boolean canRetryFromHole(long now) {
        if (!state.active || !state.hasFaceFailure() || !showing || !interactive
                || asleep || displaySuppressed || debugPreview || retryPending || cancellation
                || appliedInvalidationSequence != invalidationSequence.get() || !RuntimeSettings.lockscreenEnabled()) {
            return false;
        }
        try {
            return faceBlockReason(state.user) == null && !readFlowBool(repository, "_isAuthRunning")
                    && !readFlowBool(repository, "_isDetectRunning")
                    && !readFlowBool(repository, "cancellationInProgress");
        } catch (Throwable error) {
            FaceIslandErrorLog.probe("读取认证运行状态失败", error);
            return false;
        }
    }

    private Object content() throws Exception {
        if (islandOwner == null) return null;
        Object plugin = FaceIslandReflect.field(islandOwner, "dynamicIslandPluginController");
        for (java.lang.reflect.Method method : plugin.getClass().getDeclaredMethods()) {
            if (method.getName().startsWith("getContent$") && method.getParameterTypes().length == 0)
                return FaceIslandReflect.call(plugin, method.getName());
        }
        throw new NoSuchMethodException("DynamicIslandPluginController.getContent$");
    }

    /** 返回已绑定组件数据类型的类加载器。 */
    ClassLoader dynamicIslandDataLoader() {
        return islandOwner == null ? null : islandOwner.getClass().getClassLoader();
    }

    /** 锁屏认证优先，进入应用锁时完成已结束的桌面保留画面。 */
    boolean claimAppLockDisplay(int user) {
        try {
            if (context == null || mediator == null || debugPreview || currentUser() != user
                    || FaceIslandReflect.boolField(mediator, "mShowing")
                    || !FaceIslandReflect.boolField(mediator, "mDeviceInteractive")
                    || FaceIslandReflect.boolField(mediator, "mGoingToSleep")
                    || FaceIslandReflect.boolField(mediator, "mDozing")
                    || FaceIslandReflect.boolField(mediator, "mAodShowing")) return false;
            if (state.active) cleanup("APPLOCK_SCENE");
            return true;
        } catch (Exception error) {
            FaceIslandErrorLog.probe("读取当前用户失败", error);
            return false;
        }
    }

    /** 为原生人脸中岛诊断请求提供当前插件内容对象。 */
    Object currentPluginContent() {
        try {
            return content();
        } catch (Throwable error) {
            FaceIslandErrorLog.probe("读取插件内容失败", error);
            return null;
        }
    }

    /** 为重试入口保留插件查询异常，避免与尚未创建的窗口混淆。 */
    Object retryPluginContent() throws Exception {
        return content();
    }

    /** 返回当前 SystemUI 上下文，供模块自有预览窗口使用。 */
    public Context systemUiContext() {
        return context;
    }

    /** 返回当前用户，无法读取时回退到系统默认用户。 */
    int currentUserForNativePreview() {
        try {
            int user = currentUser();
            return user >= 0 ? user : 0;
        } catch (Throwable error) {
            FaceIslandErrorLog.probe("读取当前用户 ID 失败", error);
            return 0;
        }
    }

    /** 诊断条目只允许在没有真实认证周期时运行。 */
    boolean canStartNativeFacePreview() {
        return !debugPreview && !state.active && !asleep;
    }

    /** 设置预览直接读取屏幕状态，锁屏场景停用时也能正确判断。 */
    boolean canStartSettingsPreview() {
        return mediator != null && !debugPreview && !state.active && !nativeFacePreview.isActive()
                && !localFaceAuth.isActive(state.cycle)
                && FaceIslandReflect.boolField(mediator, "mDeviceInteractive")
                && !FaceIslandReflect.boolField(mediator, "mShowing")
                && !FaceIslandReflect.boolField(mediator, "mGoingToSleep")
                && !FaceIslandReflect.boolField(mediator, "mDozing")
                && !FaceIslandReflect.boolField(mediator, "mAodShowing");
    }

    /** 本地素材预览不能与认证或组件直连预览同时出现。 */
    boolean canStartLocalFacePreview() {
        return canStartNativeFacePreview()
                && !nativeFacePreview.isActive()
                && !localFaceAuth.isActive(state.cycle);
    }

    private void ensurePublished(long now) throws Exception {
        if (isMiddleOnly() || (debugPreview && !FaceAnimationMode.allowsSuper(RuntimeSettings.faceAnimationMode()))) {
            if (data != null) removePublished();
            return;
        }
        Object content = content();
        if (content == null || context == null) {
            if (publishedContent != null) {

                if (publishedHost != null) publishedHost.retire();
                data = publishedContent = publishedReal = null;
                publishedHost = null;
                publishedKey = null;
                entryState.clear();
            }
            return;
        }
        String activeKey = debugPreview ? DEBUG_KEY : KEY;
        Object real;
        try { real = FaceIslandReflect.call(content, "real"); }
        catch (NoSuchMethodException ignored) { real = content; }
        boolean registered = false, pending = false, registeredKey = false;
        boolean blocked = false;
        if (real != null) {
            Object rawMap = FaceIslandReflect.field(real, "islandData");
            if (!(rawMap instanceof Map)) throw new IllegalStateException("islandData 不是登记表");
            Map<?, ?> map = (Map<?, ?>) rawMap;
            registeredKey = map.containsKey(activeKey);
            registered = data != null && map.get(activeKey) == data;
            Object waiting = FaceIslandReflect.field(real, "pendingData");
            if (!(waiting instanceof Map)) throw new IllegalStateException("pendingData 不是等待表");
            pending = data != null && ((Map<?, ?>) waiting).containsKey(data);
            Object windowState = FaceIslandReflect.call(real, "getWindowState");
            blocked = FaceIslandReflect.bool(FaceIslandReflect.flow(FaceIslandReflect.call(windowState, "getMiPlayShow")));
        }
        boolean samePlugin = content == publishedContent && real == publishedReal;
        FaceIslandEntryState.Decision decision = entryState.decide(data != null, samePlugin,
                entryInvalidated, registered, pending, now);
        if (!decision.publish) return;
        if (blocked || now - lastPublishMs < 500) return;
        lastPublishMs = now;
        if (data != null) removePublished();
        Object next = FaceIslandDataFactory.create(context, islandOwner.getClass().getClassLoader(),
                activeKey, state.user, state.cycle, this, debugPreview);
        FaceIslandHostView nextHost = (FaceIslandHostView) FaceIslandReflect.call(next, "getView");
        data = next;
        publishedHost = nextHost;
        publishedKey = activeKey;
        entryInvalidated = false;
        publishedContent = content;
        publishedReal = real;
        entryState.published(now);
        FaceIslandReflect.call(content, "addDynamicIslandView", next, false);
        // 代理首次调用可能才创建窗口，保存新真实实例供后续恢复核对。
        try { publishedReal = FaceIslandReflect.call(content, "real"); }
        catch (NoSuchMethodException ignored) { publishedReal = content; }
        if (!debugPreview && state.collapseAfterResult()) {
            initialResultVisibility.trackInitial(publishedReal, data);
        }
    }

    private void clearInitialResultObservation() {
        initialResultVisibility.cancelInitialObservation();
        initialResultData = null;
        initialResultReady = false;
    }

    private void removePublished() {
        FaceIslandKeyguardStatusBar.restore();
        superVisibility.clear();
        clearInitialResultObservation();
        initialResultVisibility.clear();
        final Object old = publishedContent;
        final String oldKey = publishedKey == null ? KEY : publishedKey;
        final boolean oldDebugPreview = DEBUG_KEY.equals(oldKey);
        if (publishedHost != null) publishedHost.retire();
        publishedHost = null;
        data = publishedContent = publishedReal = null;
        publishedKey = null;
        entryState.clear();
        entryInvalidated = false;
        if (old == null) return;

        Runnable removal = new Runnable() {
            public void run() {
                removing = true;
                try { FaceIslandReflect.call(old, "removeDynamicIslandView", oldKey); }
                catch (Exception error) {
                    com.leon.superisland.module.RuntimeSettings.persistError("SuperIsland", "移除超级岛视图失败", error);
                }
                finally { removing = false; }
            }
        };
        if (!oldDebugPreview && exitBridge != null) {
            try {
                if (Boolean.TRUE.equals(exitBridge.getMethod("removeSourceWhenReady", long.class, Runnable.class)
                        .invoke(null, exitToken, removal))) {

                    return;
                }
            } catch (Exception error) {
                com.leon.superisland.module.RuntimeSettings.persistError("SuperIsland", "退场交接调用失败", error);
            }
        }
        removal.run();
    }

    private void cleanup(String reason) {
        holeRetryWindow.clear();
        middleResult = null;
        middleSuccessFinished = middleVisualUnavailable = false;
        middleGoneObservedAt = -1;
        displaySelection.end();
        nativeFacePreview.cancel(reason);
        localFacePreview.cancel(reason);
        boolean sleep = reason.startsWith("SCREEN_OFF_OR_AOD");
        if (sleep) localFaceAuth.closeForSleep();
        else localFaceAuth.cancel(reason);
        localFaceHandoffReady = false;
        fingerprintHiddenForCycle = false;
        currentFaceRequest = null;
        if (sleep) beginSleepExit();
        else cancelSleepExit();
        state.end(reason);
        animationCoordinator.end();
        wakeEvents.clear();
        pendingFingerprint = null;
        pendingFingerprintDirect = false;
        FaceIslandCredentialFlow.clear();
        retryPending = false;
        observedAuth = observedDetect = false;
        removeNativeFace();

        removePublished();
        invalidateRenderers();
    }

    /** 只保留本条目的视觉快照；认证与交互仍由下面的正常清理立即终结。 */
    private void beginSleepExit() {
        if (!state.active || publishedReal == null || data == null || context == null) return;
        cancelSleepExit();
        final long token = ++nextExitToken;
        try {
            Class<?> bridge = Class.forName("miui.systemui.dynamicisland.faceisland.FaceIslandExitBridge",
                    true, publishedReal.getClass().getClassLoader());
            boolean created = Boolean.TRUE.equals(bridge.getMethod("begin", Context.class, Object.class,
                    Object.class, long.class, long.class).invoke(null, context, publishedReal, data, token, 250L));
            if (!created) {

                return;
            }
            exitBridge = bridge;
            exitToken = token;

            main.postDelayed(new Runnable() {
                public void run() {
                    if (exitToken == token) cancelSleepExit();
                }
            }, 450);
        } catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }
    }

    /** 每次取消只针对已捕获的退出代次，旧定时回调不能清除新一轮收缩。 */
    private void cancelSleepExit() {
        Class<?> bridge = exitBridge;
        long token = exitToken;
        exitBridge = null;
        exitToken = 0;
        if (bridge == null) return;
        try { bridge.getMethod("cancel", long.class).invoke(null, token); }
        catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }

    }

    /** 移除当前记录的人脸插件条目，并释放组合模式的等待门控。 */
    private void removeNativeFace() {
        Object oldContent = nativeFaceContent;
        Object oldData = nativeFaceData;
        boolean oldOwned = nativeFaceOwned;
        boolean hadNativeFace = nativeFaceActive;
        clearNativeFaceState();
        if (oldOwned && oldContent != null) {
            FaceIslandNativeFaceBridge.remove(oldContent, oldData);
        }
        if (hadNativeFace) {
            animationCoordinator.nativeFaceIslandRemoved(SystemClock.elapsedRealtime());
        }
    }

    /** 清除原生条目引用，不调用插件移除流程。 */
    private void clearNativeFaceState() {
        nativeFaceKey = null;
        nativeFaceActive = false;
        nativeFaceContent = null;
        nativeFaceData = null;
        nativeFaceCycle = -1L;
        nativeFaceOwned = false;
    }

    public FaceIslandSnapshot snapshot() { return new FaceIslandSnapshot(state, SystemClock.elapsedRealtime()); }
    String animationMode() { return animationCoordinator.mode(); }

    /** 只有锁屏当前前台大岛确实是本周期条目时，才允许调整左侧避让。 */
    boolean ownsDisplayedLockscreenIsland() {
        if (!RuntimeSettings.lockscreenEnabled()) return statusBarOwnership(false, "disabled");
        if (!state.active) return statusBarOwnership(false, "inactive");
        if (!showing || !interactive || asleep || displaySuppressed) return statusBarOwnership(false, "not-visible-lockscreen");
        if (!canRestoreKeyguardLeftSide()) return statusBarOwnership(false, "bouncer-or-unknown");
        if (debugPreview || (displaySelection.superHidden() && !superVisibility.isHiding())) {
            return statusBarOwnership(false, "preview-or-hidden");
        }
        if (data == null || publishedReal == null || !KEY.equals(publishedKey)) return statusBarOwnership(false, "no-managed-entry");
        try {
            Object window = FaceIslandReflect.call(publishedReal, "getView");
            boolean requireVisible = !displaySelection.superHidden() && !superVisibility.isShowing();
            boolean owned = KeyguardIslandOwnership.ownsCurrent(window, data, requireVisible);
            return statusBarOwnership(owned, owned ? "current-managed-entry" : "other-or-hidden-entry");
        } catch (Exception error) {
            return statusBarOwnership(false, "lookup-" + error.getClass().getSimpleName());
        }
    }

    /** 收回后仍需识别本条目，避免系统保留旧岛矩形导致左侧内容消失。 */
    boolean ownsHiddenLockscreenIsland() {
        if (!RuntimeSettings.lockscreenEnabled() || !state.active || !showing || !interactive
                || asleep || displaySuppressed || debugPreview || !canRestoreKeyguardLeftSide() || !displaySelection.superHidden()
                || !superVisibility.isFullyHidden() || data == null || publishedReal == null
                || !KEY.equals(publishedKey)) return false;
        try {
            return KeyguardIslandOwnership.ownsCurrent(FaceIslandReflect.call(publishedReal, "getView"), data, false);
        } catch (Exception error) { FaceIslandErrorLog.probe("读取锁屏窗口归属失败", error); return false; }
    }

    /** 仅在用户重新展开超级岛时平滑收窄左侧。 */
    boolean isReopeningLockscreenIsland() { return superVisibility.isShowing(); }

    /** 仅在当前模块仍拥有锁屏岛时使用原生收回边界。 */
    boolean isHidingLockscreenIsland() {
        return superVisibility.isHiding() && ownsDisplayedLockscreenIsland();
    }

    /** 认证界面由系统控制；状态无法确认时不恢复外层容器。 */
    boolean canRestoreKeyguardLeftSide() {
        return Boolean.FALSE.equals(FaceIslandReflect.optionalField(monitor, "mPrimaryBouncerIsOrWillBeShowing"))
                && Boolean.FALSE.equals(FaceIslandReflect.optionalField(monitor, "mAlternateBouncerShowing"));
    }

    private boolean statusBarOwnership(boolean owned, String reason) {
        if (!reason.equals(statusBarOwnershipReason)) {
            statusBarOwnershipReason = reason;
            FaceIslandRuntimeTrace.nativeFaceBridge("KEYGUARD_LEFT_OWNER", null, null, null, reason);
        }
        return owned;
    }

    /** 同一锁屏周期的中岛、超级岛及恢复窗口共用此图案模式。 */
    public boolean isCheckGlyphMode() { return checkGlyphMode; }
    @Override public boolean isDynamicLoopGlyphMode() { return isDynamicLoopGlyphMode; }
    @Override public String lockStyle() { return lockStyle; }

    /** 视觉回调必须同时属于当前锁屏、请求和动画代次。 */
    private boolean isCurrentLocalCallback(FaceIslandVisualSession.Ticket ticket) {
        return ticket != null && state.active && state.cycle == ticket.cycle
                && (state.isCurrentAuth(ticket.request) || (middleResult != null
                && middleResult.cycle == ticket.cycle && middleResult.requestId == ticket.request))
                && localFaceAuth.matches(ticket)
                && !asleep && !displaySuppressed;
    }

    /** 只让仍在扫描的入口结束回调推进阶段。 */
    public void onLocalFaceEntryExpanded(FaceIslandVisualSession.Ticket ticket) {
        if (!isCurrentLocalCallback(ticket) || !state.authRunning || state.successLatched) return;
        animationCoordinator.localEntryExpanded();
        FaceIslandRuntimeTrace.nativeFaceBridge("LOCAL_AUTH_ENTRY_EXPANDED", null, null, null,
                "cycle=" + ticket.cycle + " request=" + ticket.request);
    }

    /** 成功和失败素材采用不同阶段，普通取消不经过这里。 */
    public void onLocalFaceResult(FaceIslandVisualSession.Ticket ticket, boolean success) {
        if (!isCurrentLocalCallback(ticket)) return;
        if (success) animationCoordinator.localSuccess();
        else animationCoordinator.localFailure();
    }

    /** 记录当前请求的收起阶段。 */
    public void onLocalFaceExitStarted(FaceIslandVisualSession.Ticket ticket) {
        if (isCurrentLocalCallback(ticket)) animationCoordinator.localExitStarted();
    }

    /** 人脸中岛收拢期间，允许上层超级岛提前准备并展开。 */
    public void onLocalFaceSuperReady(FaceIslandVisualSession.Ticket ticket) {
        if (!isCurrentLocalCallback(ticket)
                || !FaceAnimationMode.MIDDLE_PLUS_SUPER.equals(animationCoordinator.mode())) return;
        if (state.successLatched && state.faceSuccess) localFaceHandoffReady = true;
        else if (!completeFailureHandoff(ticket.request)) return;
        animationCoordinator.localSuperStarted();
        FaceIslandRuntimeTrace.nativeFaceBridge("LOCAL_SUPER_READY", null, null, null,
                "cycle=" + ticket.cycle + " request=" + ticket.request
                        + " success=" + state.successLatched + " overlap=true layer=ABOVE_LOCAL");
        try { updatePresentation(SystemClock.elapsedRealtime()); }
        catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }
    }

    /** 窗口移除后分别交接成功画面与失败后的稳定锁定画面。 */
    public void onLocalFaceAnimationFinished(FaceIslandVisualSession.Ticket ticket) {
        if (!isCurrentLocalCallback(ticket)) return;
        if (isMiddleOnly()) {
            middleSuccessFinished = state.successLatched;
            if (!state.successLatched) completeFailureHandoff(ticket.request);
            try { updatePresentation(SystemClock.elapsedRealtime()); }
            catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }
            return;
        }
        localFaceHandoffReady = state.successLatched && state.faceSuccess;
        if (localFaceHandoffReady || state.isWaitingForRetry()) {
            animationCoordinator.localFaceAnimationFinished(SystemClock.elapsedRealtime());
        } else if (!state.successLatched && !completeFailureHandoff(ticket.request)) {
            animationCoordinator.cancel("LOCAL_FACE_FINISHED");
        }
        try { updatePresentation(SystemClock.elapsedRealtime()); }
        catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }
    }

    /** 正式认证使用本地中岛时，不接管系统插件自己创建的同名条目。 */
    boolean isLocalFaceAuthActive() {
        return state.active
                && FaceAnimationMode.usesMiddle(animationCoordinator.mode())
                && localFaceAuth.isActive(state.cycle);
    }

    /** 组合模式点击恢复中岛，失败后同时向系统请求真实重试。 */
    public void onSuperIslandClicked(long expectedCycle) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> onSuperIslandClicked(expectedCycle));
            return;
        }
        if (!isCurrent(expectedCycle) || debugPreview) return;
        if (displaySelection.superHidden()) {
            onHoleClicked(expectedCycle, state.authRequest);
            return;
        }
        if (FaceAnimationMode.SUPER_ONLY.equals(animationCoordinator.mode())) {
            retry();
            return;
        }
        try {
            syncSystem(SystemClock.elapsedRealtime());
            if (isCurrent(expectedCycle) && data != null && canSwitchPresentation()
                    && !displaySelection.superHidden()) {
                boolean retryFailedFace = state.isWaitingForRetry();
                if (retryFailedFace) retry();
                else restoreMiddleFromSuper();
            }
        } catch (Throwable error) {
            FaceIslandRuntimeTrace.nativeFaceBridge("MANUAL_SWITCH_ERROR", null, null, null,
                    "error=" + error.getClass().getSimpleName());
        }
    }

    private boolean canSwitchPresentation() {
        return state.active && showing && interactive && !asleep && !displaySuppressed && !debugPreview
                && RuntimeSettings.lockscreenEnabled() && appliedInvalidationSequence == invalidationSequence.get()
                && state.authRequest >= 0 && state.goingAwayMs < 0 && !fingerprintHiddenForCycle
                && (!state.successLatched || state.faceSuccess)
                && FaceAnimationMode.MIDDLE_PLUS_SUPER.equals(animationCoordinator.mode());
    }

    private boolean restoreMiddleFromSuper() {
        if (!displaySelection.selectMiddle(state.cycle)) return false;
        state.pauseSuperVisual(SystemClock.elapsedRealtime());
        FaceIslandMiddleSnapshot stage = state.authRunning
                ? FaceIslandMiddleSnapshot.scanning(state.source)
                : FaceIslandMiddleSnapshot.result(state.faceSuccess, state.source);
        if (!localFaceAuth.restoreForMiddle(this, state.cycle, state.authRequest, stage)) {
            displaySelection.automatic();
            state.resumeSuperVisual(SystemClock.elapsedRealtime());
            return false;
        }
        return true;
    }

    /** 两种模式的有效超级岛都能横滑显隐，桌面保留期间仍受原关闭期限约束。 */
    public boolean canSwipeSuper(long cycle) {
        return !isMiddleOnly() && isCurrent(cycle) && data != null && !debugPreview && interactive && !asleep
                && !displaySuppressed && !fingerprintHiddenForCycle && RuntimeSettings.lockscreenEnabled()
                && appliedInvalidationSequence == invalidationSequence.get()
                && !displaySelection.middle() && !displaySelection.switching();
    }

    /** 当前胶囊保持登记及触摸区域，隐藏只影响它自己的画面。 */
    public void onSuperIslandSwipe(long cycle) {
        if (displaySelection.superHidden()) {
            onHoleSwiped(cycle, state.authRequest);
            return;
        }
        try {
            syncSystem(SystemClock.elapsedRealtime());
            if (!canSwipeSuper(cycle) || !displaySelection.toggleSuperHidden(cycle)) return;
            if (displaySelection.superHidden()) state.dismissResultHold();
            updatePresentation(SystemClock.elapsedRealtime());
            FaceIslandKeyguardStatusBar.refresh();
            FaceIslandRuntimeTrace.nativeFaceBridge("MANUAL_SUPER_VISIBILITY", null, null, null,
                    "cycle=" + cycle + " hidden=" + displaySelection.superHidden());
        } catch (Throwable error) {
            superVisibility.clear();
            displaySelection.automatic();
            state.resumeSuperVisual(SystemClock.elapsedRealtime());
            FaceIslandRuntimeTrace.nativeFaceBridge("MANUAL_SUPER_VISIBILITY_ERROR", null, null, null,
                    "error=" + error.getClass().getSimpleName());
        }
    }

    @Override
    public String authSource() {
        return state.source;
    }

    @Override
    public long scanStartMs() {
        return state.scanStartMs;
    }

    /** 仅中岛上滑只隐藏当前尝试，组合模式仍切换到超级岛。 */
    public void onMiddleSwipe(long cycle, long request) {        if (isMiddleOnly()) {
            if (!isCurrent(cycle) || debugPreview || asleep || !interactive || displaySuppressed
                    || !RuntimeSettings.lockscreenEnabled()
                    || appliedInvalidationSequence != invalidationSequence.get()
                    || !(state.isCurrentAuth(request) || (middleResult != null
                    && middleResult.cycle == cycle && middleResult.requestId == request))) return;
            if (localFaceAuth.hideMiddleOnly(this, cycle, request)) {
                try { updatePresentation(SystemClock.elapsedRealtime()); }
                catch (Throwable error) {
                    FaceIslandRuntimeTrace.nativeFaceBridge("MIDDLE_HOLE_ENTRY_ERROR", null, null, null,
                            "error=" + error.getClass().getSimpleName());
                }
            }
            return;
        }
        if (!isCurrent(cycle) || !state.isCurrentAuth(request) || !canSwitchPresentation()
                || !displaySelection.selectSuper(cycle)) return;
        state.resumeSuperVisual(SystemClock.elapsedRealtime());
        if (!localFaceAuth.hideForSuper(this, cycle, request)) displaySelection.automatic();
    }

    /** 与成功收起共用中段通知，让超级岛和中岛末段淡出重叠。 */
    public void onMiddleSuperReady(long cycle, long request) {
        if (!isCurrent(cycle) || !state.isCurrentAuth(request) || !displaySelection.handoffSuper(cycle)) return;
        completeFailureHandoff(request);
        lastPublishMs = -10000L;
        FaceIslandRuntimeTrace.nativeFaceBridge("MANUAL_SUPER_READY", null, null, null,
                "cycle=" + cycle + " request=" + request + " overlap=true");
        try { updatePresentation(SystemClock.elapsedRealtime()); }
        catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }
    }

    /** 手动收起已完成，解除重复操作拦截，并为缺失中段通知兜底。 */
    public void onMiddleHidden(long cycle, long request) {
        if (!isCurrent(cycle) || !state.isCurrentAuth(request) || !displaySelection.superIsland()
                || !displaySelection.complete(cycle)) return;
        completeFailureHandoff(request);
        lastPublishMs = -10000L;
        FaceIslandRuntimeTrace.nativeFaceBridge("MANUAL_MIDDLE_HIDDEN", null, null, null,
                "cycle=" + cycle + " request=" + request);
        try { updatePresentation(SystemClock.elapsedRealtime()); }
        catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }
    }

    /** 恢复窗口首帧就绪后撤下超级岛，重复点击不会重新开始动画。 */
    public void onMiddleRestored(long cycle, long request) {
        if (!isCurrent(cycle) || !state.isCurrentAuth(request) || !displaySelection.middle()
                || !displaySelection.complete(cycle)) return;
        FaceIslandRuntimeTrace.nativeFaceBridge("MANUAL_MIDDLE_READY", null, null, null,
                "cycle=" + cycle + " request=" + request);
        try { updatePresentation(SystemClock.elapsedRealtime()); }
        catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }
    }

    public boolean shouldHoldMiddle() { return displaySelection.middle() && canSwitchPresentation(); }

    /** 锁屏组合模式的失败结果在中岛接近挖孔时交接。 */
    @Override public boolean shouldHandoffFailedMiddle() {
        return FaceAnimationMode.MIDDLE_PLUS_SUPER.equals(animationCoordinator.mode()) && state.hasFaceFailure();
    }

    /** 锁屏结果交接与设置预览共用较早的展开时点。 */
    @Override public long middleSuperStartMs() { return FaceIslandAppLockMotion.LOCKSCREEN_SUPER_START_MS; }

    /** 组合模式隐藏小圆形 SystemUI 笑脸，超级岛模式也沿用原有隐藏行为。 */
    boolean shouldHideNativeFaceView() {
        if (!RuntimeSettings.lockscreenEnabled()) return false;
        if (isMiddleOnly() && middleVisualUnavailable) return false;
        if (animationCoordinator.hasCycle()) {
            return animationCoordinator.shouldHideNativeFaceView();
        }
        String mode = RuntimeSettings.faceAnimationMode();
        return FaceAnimationMode.SUPER_ONLY.equals(mode) || FaceAnimationMode.usesMiddle(mode);
    }

    /** 认证周期内隐藏旧插件人脸条目，避免与本地方形窗口叠加。 */
    boolean shouldHideNativeFaceIsland() {
        if (!RuntimeSettings.lockscreenEnabled()) return false;
        if (isMiddleOnly() && middleVisualUnavailable) return false;
        if (animationCoordinator.hasCycle()) return true;
        String mode = RuntimeSettings.faceAnimationMode();
        return FaceAnimationMode.SUPER_ONLY.equals(mode) || FaceAnimationMode.MIDDLE_ONLY.equals(mode);
    }

    /** 在插件登记前修正系统人脸条目的大岛数据契约。 */
    void prepareNativeFaceData(Object data, Object pluginOwner) {
        if (!RuntimeSettings.lockscreenEnabled()) return;
        if (FaceIslandNativeDataAdapter.adapt(data)) {
            FaceIslandRuntimeTrace.pluginData("ADAPT", data, pluginOwner);
        }
    }

    /** 判断插件条目是否是 ROM 自己的 face_recognition 业务。 */
    static boolean isNativeFaceData(Object data) {
        return FaceIslandNativeDataAdapter.isFaceRecognition(data);
    }

    /** 接收 PromptIconState 的只读快照，终态后释放组合模式的显示门控。 */
    void onPromptIconState(
            final boolean face,
            final boolean shouldLoop,
            final boolean showingError,
            final int asset,
            final long at) {
        Runnable task = new Runnable() {
            public void run() {
                animationCoordinator.promptIconState(face, shouldLoop, showingError, asset, at);
                try { updatePresentation(SystemClock.elapsedRealtime()); }
                catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) task.run(); else main.post(task);
    }

    /** 接收人脸 Lottie 正常结束事件，保持回调线程与状态机主线程一致。 */
    void onNativeLottieFinished(final Object view) {
        Runnable task = new Runnable() {
            public void run() {
                if (isLocalFaceAuthActive()) return;
                // 插件中岛的 Lottie 播放结束不等于 DynamicIsland 条目已经移除；
                // 组合模式等待插件自己的 removeDynamicIslandView 信号。
                if (FaceAnimationMode.MIDDLE_PLUS_SUPER.equals(animationCoordinator.mode())
                        && FaceIslandRuntimeTrace.isPluginFaceLottieView(view)) {
                    return;
                }
                animationCoordinator.nativeLottieFinished(SystemClock.elapsedRealtime());
                try { updatePresentation(SystemClock.elapsedRealtime()); }
                catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) task.run(); else main.post(task);
    }

    /** 接收锁屏原生人脸视图的真实可见性，作为终态的第二个门控条件。 */
    void onNativeFaceViewVisibility(final Object view, final boolean visible) {
        Runnable task = new Runnable() {
            public void run() {
                animationCoordinator.nativeFaceViewVisibility(visible, SystemClock.elapsedRealtime());
                try { updatePresentation(SystemClock.elapsedRealtime()); }
                catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) task.run(); else main.post(task);
    }

    /** 记录系统插件自己的 face_recognition 条目，禁止模块复制或替换其 View。 */
    void onNativeFaceIslandAdded(final String key, final Object data) {
        if (!isNativeFaceData(data)) return;
        if (FaceIslandNativeFaceBridge.isPreviewData(data)) return;
        if (isLocalFaceAuthActive()) return;
        Runnable task = new Runnable() {
            public void run() {
                Object currentContent = null;
                try { currentContent = content(); }
                catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }
                boolean sameOwnedData = nativeFaceOwned && nativeFaceData == data;
                nativeFaceKey = key;
                nativeFaceContent = currentContent;
                nativeFaceData = data;
                nativeFaceCycle = state.cycle;
                nativeFaceActive = true;
                nativeFaceOwned = sameOwnedData;
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) task.run(); else main.post(task);
    }

    /** 系统插件条目移除后，组合模式才允许展开模块超级岛。 */
    void onNativeFaceIslandRemoved(final String key) {
        Runnable task = new Runnable() {
            public void run() {
                if (key == null || nativeFaceKey == null || !key.equals(nativeFaceKey)) return;
                clearNativeFaceState();
                animationCoordinator.nativeFaceIslandRemoved(SystemClock.elapsedRealtime());
                try { updatePresentation(SystemClock.elapsedRealtime()); }
                catch (Throwable error) { FaceIslandErrorLog.error("呈现更新或回调读取失败", error); }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) task.run(); else main.post(task);
    }
    public boolean isCurrent(long cycle) { return state.active && state.cycle == cycle; }
    public long newViewGeneration(long cycle) { return isCurrent(cycle) ? state.newView() : -1; }
    public void registerRenderer(View renderer) { renderers.add(new WeakReference<View>(renderer)); }
    private void invalidateRenderers() {
        for (int i = renderers.size() - 1; i >= 0; i--) {
            View view = renderers.get(i).get();
            if (view == null) renderers.remove(i); else view.invalidate();
        }
    }
    public void onRendererVisible(long cycle, long generation) {
        if (!isCurrent(cycle) || generation != state.viewGen) return;
        long now = SystemClock.elapsedRealtime();
        state.visible(cycle, generation, now);
    }
    /** 记录解锁后图标的实际首帧，用于诊断成功图标是否已显示。 */
    public void onRendererFrame(long cycle, long generation, int sampledPhase) {
        if (!isCurrent(cycle) || generation != state.viewGen) return;
        if (sampledPhase == FaceIslandMotion.PHASE_SUCCESS_HOLD) {
            state.successGlyphVisible(cycle, generation, SystemClock.elapsedRealtime());
        }
    }

    /** 硬件提交的结果末帧通过身份检查后才允许自动收起。 */
    @Override
    public void onRendererCommitted(long cycle, long generation, long round, int phase) {
        if (debugPreview || isMiddleOnly()) return;
        long now = SystemClock.elapsedRealtime();
        if (state.resultAnimationFinished(cycle, generation, round, phase, now)) {
            try { updatePresentation(now); }
            catch (Throwable error) {
                FaceIslandRuntimeTrace.nativeFaceBridge("RESULT_COLLAPSE_ERROR", null, null, null,
                        "error=" + error.getClass().getSimpleName());
            }
        }
    }
    public void pluginRemoved(final long cycle) {
        if (removing || !isCurrent(cycle)) return;
        entryInvalidated = true;

        lastPublishMs = SystemClock.elapsedRealtime();
    }

    /** 去重后调用原版认证请求接口，不自行访问摄像头。 */
    public void retry() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(new Runnable() { public void run() { retry(); } }); return; }
        if (debugPreview) return;
        long now = SystemClock.elapsedRealtime();
        try {
            syncSystem(now);
            cancellation = readFlowBool(repository, "cancellationInProgress");
            boolean running = readFlowBool(repository, "_isAuthRunning") || readFlowBool(repository, "_isDetectRunning");
            if (isMiddleOnly() && !canRetryFromHole(now)) return;
            if (!state.active || state.successLatched || state.goingAwayMs >= 0 || !showing
                    || state.isExitRequested() || displaySuppressed || running || cancellation || retryPending || asleep
                    || faceBlockReason(state.user) != null) {

                return;
            }
            Object interactor = FaceIslandReflect.field(monitor, "mFaceAuthInteractor");
            Class<?> eventType = Class.forName("com.android.systemui.deviceentry.shared.FaceAuthUiEvent", true, monitor.getClass().getClassLoader());
            Object event = eventType.getField("FACE_AUTH_USER_CLICK_FACE_ICON").get(null);
            retryPending = true;
            retryAtMs = now;
            holeRetryWindow.clear();

            FaceIslandReflect.call(interactor, "runFaceAuth", event, false);
            FaceIslandRuntimeTrace.nativeFaceBridge("FACE_RETRY_REQUESTED", null, null, null,
                    "cycle=" + state.cycle + " request=" + state.authRequest);
        } catch (Throwable error) {
            retryPending = false;
            FaceIslandRuntimeTrace.nativeFaceBridge("FACE_RETRY_ERROR", null, null, null,
                    "error=" + error.getClass().getSimpleName());
        }
    }

    /** 在实际 finish 调用栈内消费候选，创建供原版退锁请求携带的凭据标记。 */
    Object prepareCredential(Object container, int user) throws Exception {
        if (Looper.myLooper() != Looper.getMainLooper()) return null;
        if (debugPreview) return null;
        long now = SystemClock.elapsedRealtime();
        syncSystem(now);
        String mode = credentialKind(container, 0);
        String source = state.credentialFinish(user, mode, now);
        FaceIslandCredentialFlow.Token token = source == null ? null
                : new FaceIslandCredentialFlow.Token(state.cycle, state.round, user, source);

        return token;
    }

}
