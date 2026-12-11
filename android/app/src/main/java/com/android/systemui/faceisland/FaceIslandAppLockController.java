package com.android.systemui.faceisland;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import com.leon.superisland.applock.AppLockEventProtocol;
import com.leon.superisland.applock.AppLockEventTransport;
import com.leon.superisland.applock.AppLockRuntimeTrace;
import com.leon.superisland.module.RuntimeSettings;
import com.leon.superisland.settings.FaceAnimationMode;
import com.leon.superisland.settings.LockStyle;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;

/** 在 SystemUI 独立管理应用锁画面，原生认证通过消息提供事实。 */
public final class FaceIslandAppLockController implements FaceIslandRenderOwner, FaceIslandMiddleOwner {
    private static final String KEY = "face_island_applock";
    private static final FaceIslandAppLockController INSTANCE = new FaceIslandAppLockController();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final String rendererEpoch = UUID.randomUUID().toString();
    private final FaceIslandAppLockState state = new FaceIslandAppLockState();
    private final FaceIslandDisplaySelection selection = new FaceIslandDisplaySelection();
    private final FaceIslandLockscreenVisualController middle = new FaceIslandLockscreenVisualController();
    private final FaceIslandHoleRetryWindow retryWindow = new FaceIslandHoleRetryWindow();
    private final FaceIslandSuperVisibility visibility = new FaceIslandSuperVisibility(KEY);
    private final FaceIslandEntryState entry = new FaceIslandEntryState();
    private final ArrayList<WeakReference<View>> renderers = new ArrayList<>();
    private Context context;
    private AppLockEventTransport transport;
    private AppLockEventProtocol.Event latest;
    private Object data, publishedContent, publishedReal;
    private FaceIslandHostView host;
    private boolean started, combined, middleOnly, middleAutoCollapse, middleFailure, checkGlyph, dynamicLoopGlyph, hideFingerprint, hideSuccessSuper, middleFinished, removing, acceptedStarted;
    private long holdMs, commandSequence, committedAttempt = -1L, lastPublishAt = -10000L;
    private long retryPendingUntil;
    private FaceIslandMiddleResultRequest acceptedResult;
    private boolean successBlocked, visualSupportedInSession;
    private String lockStyle = LockStyle.DEFAULT;
    private String blockedEpoch = "";
    private long blockedSession, blockedAttempt = -1L;
    private final Runnable heartbeat = new Runnable() {
        @Override public void run() {
            try { update(); }
            catch (Throwable error) {
                AppLockRuntimeTrace.error("PRESENTATION_FAILED", error);
                finish("PRESENTATION_FAILED");
            }
            main.postDelayed(this, state.active && !state.credential ? 80L : 500L);
        }
    };

    private FaceIslandAppLockController() { }
    static FaceIslandAppLockController get() { return INSTANCE; }

    /** SystemUI 上下文出现后注册一次接收器，组件对象由现有控制器提供。 */
    void bind(Context value) {
        if (transport != null || android.os.Build.VERSION.SDK_INT < 34) return;
        try {
            context = value;
            transport = new AppLockEventTransport(value, false, this::received, null);
            if (!started) {
                started = true;
                main.post(heartbeat);
            }
        } catch (Throwable error) {
            AppLockRuntimeTrace.error("RECEIVER_UNAVAILABLE", error);
        }
    }

    void screenBoundary() {
        main.post(() -> {
            if (latest != null && state.active) {
                state.clearFingerprint();
                blockedEpoch = latest.sourceEpoch;
                blockedSession = latest.sessionId;
                blockedAttempt = latest.attemptId;
                if (middleOnly) finish("SCREEN_BOUNDARY");
                else suspend();
            }
        });
    }

    /** 设置预览据此让出正式认证画面。 */
    boolean isActive() { return state.active; }

    private void received(AppLockEventProtocol.Event event) {
        if (!RuntimeSettings.moduleEnabled() || !RuntimeSettings.appLockEnabled()
                || event.userId != 0 || event.displayId != 0) {
            finish("DISABLED_OR_UNSUPPORTED_SCENE");
            return;
        }
        if (event.sourceEpoch.equals(blockedEpoch) && event.sessionId == blockedSession
                && event.attemptId <= blockedAttempt) return;
        long previousCycle = state.cycle;
        long previousAttempt = state.attemptId;
        String previousStatus = state.status;
        if (!state.accept(event, SystemClock.elapsedRealtime())) return;
        latest = event;
        if (state.cycle != previousCycle) {
            visualSupportedInSession = false;
            clearWindows();
            String mode = RuntimeSettings.faceAnimationMode();
            middleOnly = FaceAnimationMode.MIDDLE_ONLY.equals(mode);
            combined = FaceAnimationMode.MIDDLE_PLUS_SUPER.equals(mode);
            middleAutoCollapse = RuntimeSettings.middleOnlyAutoCollapseEnabled();
            middle.configureMiddleOnly(middleOnly, middleAutoCollapse);
            acceptedResult = null;
            acceptedStarted = false;
            successBlocked = false;
            middleFailure = false;
            retryPendingUntil = 0;
            checkGlyph = RuntimeSettings.isCheckGlyphMode();
            dynamicLoopGlyph = RuntimeSettings.isDynamicLoopGlyphMode();
            lockStyle = RuntimeSettings.lockStyle();
            hideFingerprint = RuntimeSettings.hideAfterFingerprintUnlock();
            holdMs = RuntimeSettings.appLockExitHoldMs();
            hideSuccessSuper = RuntimeSettings.appLockHideAfterSuccess() || holdMs == 0;
            selection.begin(state.cycle, combined);
            middleFinished = false;
            committedAttempt = -1L;
            AppLockRuntimeTrace.event("DISPLAY_MODE", state.sessionId, state.attemptId,
                    "mode=" + mode
                            + " glyph=" + (checkGlyph ? "CHECK" : "SMILE")
                            + " hideSuccess=" + hideSuccessSuper);
        }
        visualSupportedInSession |= event.visualSupported;
        if (previousAttempt != state.attemptId) {
            if (middleOnly && state.cycle == previousCycle && middle.isManuallyHidden(state.cycle)) {
                middle.cancel("APPLOCK_NEW_ATTEMPT");
            }
            retryPendingUntil = 0;
            middleFailure = false;
            selection.complete(state.cycle);
            middleFinished = false;
            committedAttempt = -1L;
        }
        if ("FAILED".equals(state.status) && !"FAILED".equals(previousStatus) && !selection.superIsland()) {
            selection.finishMiddle();
            if (middleOnly) {
                middleFailure = true;
                middleFinished = false;
            }
        }
        try {
            update();
            acknowledge();
        } catch (Throwable error) {
            AppLockRuntimeTrace.error("EVENT_FAILED", error);
            finish("EVENT_FAILED");
        }
    }

    private void update() throws Exception {
        if (!state.active) {
            clearWindows();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (state.sourceEpoch.equals(blockedEpoch) && state.sessionId == blockedSession
                && state.attemptId <= blockedAttempt) {
            if ((state.releasedAtMs < 0 && now - state.lastMessageAtMs > AppLockEventProtocol.LEASE_MS)
                    || state.finished(now, holdMs)) finish("SCREEN_BOUNDARY_EXPIRED");
            return;
        }
        if (middleOnly) {
            updateMiddleOnly(now);
            return;
        }
        if (hidesSuccessSuper()) removePublished();
        if (state.successLatched && (selection.superHidden()
                || (hidesSuccessSuper() && !middle.isActive(state.cycle)))) state.visualFinished(now);
        if (!RuntimeSettings.moduleEnabled() || !RuntimeSettings.appLockEnabled()) {
            finish("MODULE_DISABLED");
            return;
        }
        if (state.releasedAtMs < 0 && now - state.lastMessageAtMs > AppLockEventProtocol.LEASE_MS) {
            finish("SOURCE_LEASE_TIMEOUT");
            return;
        }
        if (state.finished(now, hidesSuccessSuper() ? 0 : holdMs)) {
            finish("SUCCESS_END");
            return;
        }
        if (latest == null || !visualSupportedForDisplay() || state.credential
                || (!latest.foreground && state.releasedAtMs < 0)
                || (hideFingerprint && state.successLatched && "FINGERPRINT".equals(state.source))
                || !FaceIslandController.get().claimAppLockDisplay(latest.userId)) {
            suspend();
            return;
        }
        if (state.attemptId == 0 && !state.successLatched) return;
        if (state.successLatched && !state.faceSuccess) {
            middle.closeForUnlock(state.cycle, "APPLOCK_NON_FACE_SUCCESS");
            middleFinished = true;
            selection.finishMiddle();
        }
        if (state.releasedAtMs >= 0) middle.releaseHeldResult(this);
        if (hidesSuccessSuper()) {
            if (state.faceSuccess && middle.isActive(state.cycle, state.attemptId)) {
                middle.showSuccess(this, state.cycle, state.attemptId);
            }
            return;
        }
        boolean showMiddle = combined && !selection.superIsland()
                && (!state.successLatched || state.faceSuccess) && !middleFinished;
        if (selection.middle()) showMiddle = true;
        if (showMiddle) {
            state.pause(now);
            if (!middle.isActive(state.cycle, state.attemptId)
                    && !middle.continueScanning(this, state.cycle, state.attemptId)) {
                throw new IllegalStateException("应用锁中岛创建失败");
            }
            if (state.successLatched) middle.showSuccess(this, state.cycle, state.attemptId);
            else if ("FAILED".equals(state.status)) middle.showFailure(this, state.cycle, state.attemptId);
            else if ("STOPPED".equals(state.status)) middle.holdScanning(state.cycle, state.attemptId);
            if (!selection.switching()) removePublished();
        } else {
            state.resume(now);
            if (!selection.superIsland() || selection.canShowSuper()) ensurePublished(now);
            if (selection.superIsland()) {
                if (!visibility.update(publishedReal, data, selection.superHidden(),
                        () -> onSuperIslandSwipe(state.cycle))) {
                    selection.automatic();
                    visibility.clear();
                }
                if (selection.superHidden()) state.pause(now);
            } else {
                visibility.release();
            }
        }
        invalidateRenderers();
    }

    private void updateMiddleOnly(long now) {
        removePublished();
        if (!RuntimeSettings.moduleEnabled() || !RuntimeSettings.appLockEnabled()) {
            finish("MODULE_DISABLED");
            return;
        }
        if (state.releasedAtMs < 0 && now - state.lastMessageAtMs > AppLockEventProtocol.LEASE_MS) {
            finish("SOURCE_LEASE_TIMEOUT");
            return;
        }
        // 已放行后若退出快照丢失，沿用旧模式的一秒退出兜底。
        boolean sceneExited = state.hiddenAtMs >= 0 || (state.releasedAtMs >= 0
                && (latest != null && !latest.foreground || now - state.releasedAtMs >= 1000L));
        if (sceneExited) middle.onSceneExited(this, state.cycle);
        if (state.successLatched && middle.isManuallyHidden(state.cycle)) acceptedStarted = true;
        if (state.successLatched && !acceptedStarted && successBlocked && sceneExited) {
            finish("SUCCESS_DISPLAY_UNAVAILABLE");
            return;
        }
        if (state.successLatched && acceptedStarted && sceneExited
                && middle.isResultFinished(state.cycle)) {
            finish("SUCCESS_END");
            return;
        }
        boolean eligible = latest != null && (latest.foreground || state.releasedAtMs >= 0)
                && FaceIslandController.get().claimAppLockDisplay(latest.userId);
        if (!eligible) {
            retryWindow.clear();
            if (!state.successLatched) suspend();
            else if (!acceptedStarted) {
                successBlocked = true;
                if (sceneExited) finish("SUCCESS_DISPLAY_UNAVAILABLE");
            }
            return;
        }
        boolean retry = !state.successLatched && !state.authRunning && !state.credential
                && latest.foreground && latest.retryAllowed && rendererEpoch.equals(latest.rendererEpoch)
                && now >= retryPendingUntil;
        boolean restore = canRestoreScanning(now);
        long cycle = state.cycle, attempt = state.attemptId;
        retryWindow.update(context, retry || restore, () -> onHoleClicked(cycle, attempt), restore);
        if (middle.isManuallyHidden(state.cycle)) return;
        if (state.successLatched) {
            retryWindow.clear();
            if (!acceptedStarted) {
                if (state.faceSuccess && !middleFailure && !middleFinished
                        && middle.isActive(state.cycle, state.attemptId)) {
                    middle.showSuccess(this, state.cycle, state.attemptId);
                } else {
                    acceptedResult = new FaceIslandMiddleResultRequest("APP_LOCK", latest.userId,
                            state.cycle, state.attemptId, state.source);
                    if (!middle.showAcceptedSuccess(this, acceptedResult)) {
                        throw new IllegalStateException("应用锁成功中岛创建失败");
                    }
                }
                acceptedStarted = true;
            }
            return;
        }
        if (state.credential) {
            if (!(middleFailure && !middleAutoCollapse)) {
                middle.close(this, state.cycle, "APPLOCK_CREDENTIAL");
                middleFinished = true;
            }
            return;
        }
        if (!latest.visualSupported || state.attemptId == 0) {
            middle.cancel("APPLOCK_NO_SCAN");
            return;
        }
        if ("STOPPED".equals(state.status)) {
            middle.close(this, state.cycle, "APPLOCK_STOPPED");
            middleFinished = true;
            return;
        }
        if (!middleFinished && !middle.isActive(state.cycle, state.attemptId)
                && !middle.continueScanning(this, state.cycle, state.attemptId)) {
            throw new IllegalStateException("应用锁中岛创建失败");
        }
        if ("FAILED".equals(state.status)) middle.showFailure(this, state.cycle, state.attemptId);
    }

    private boolean canRestoreScanning(long now) {
        return middleOnly && state.active && latest != null && latest.foreground && latest.visualSupported
                && rendererEpoch.equals(latest.rendererEpoch) && state.authRunning && !state.successLatched
                && !state.credential && state.releasedAtMs < 0 && state.hiddenAtMs < 0 && state.attemptId > 0
                && now - state.lastMessageAtMs <= AppLockEventProtocol.LEASE_MS
                && RuntimeSettings.moduleEnabled() && RuntimeSettings.appLockEnabled()
                && FaceIslandController.get().claimAppLockDisplay(latest.userId)
                && middle.canRestoreHiddenScanning(state.cycle, state.attemptId);
    }

    private void onHoleClicked(long cycle, long attempt) {
        try {
            long now = SystemClock.elapsedRealtime();
            if (!retryWindow.isActive() || !isCurrent(cycle) || state.attemptId != attempt) return;
            if (canRestoreScanning(now)) {
                retryWindow.clear();
                committedAttempt = -1L;
                if (middle.restoreHiddenScanning(this, state.cycle, state.attemptId)) {
                    middleFinished = false;
                } else {
                    AppLockRuntimeTrace.event("SCAN_RESTORE_FAILED", state.sessionId, state.attemptId, "keptHidden=true");
                    updateMiddleOnly(now);
                }
                return;
            }
            retryFromHole();
        } catch (Throwable error) {
            retryWindow.clear();
            AppLockRuntimeTrace.error("HOLE_CLICK_FAILED", error);
        }
    }

    private void retryFromHole() {
        long now = SystemClock.elapsedRealtime();
        if (!middleOnly || !retryWindow.isActive() || latest == null || !latest.foreground
                || !latest.retryAllowed || state.successLatched || state.authRunning || state.credential
                || !state.active || state.releasedAtMs >= 0 || state.hiddenAtMs >= 0
                || !rendererEpoch.equals(latest.rendererEpoch)
                || now - state.lastMessageAtMs > AppLockEventProtocol.LEASE_MS
                || !RuntimeSettings.moduleEnabled() || !RuntimeSettings.appLockEnabled()
                || !FaceIslandController.get().claimAppLockDisplay(latest.userId)
                || now < retryPendingUntil) return;
        retryPendingUntil = now + AppLockEventProtocol.LEASE_MS;
        command("RETRY_READY");
        command("RETRY");
        retryWindow.clear();
    }

    private void acknowledge() {
        if (latest == null || !state.active || transport == null) return;
        if (!rendererEpoch.equals(latest.rendererEpoch)) {
            command("HELLO");
        } else if (middleOnly && retryWindow.isActive() && latest.retryAllowed
                && !state.successLatched && !state.authRunning && !state.credential) {
            command("RETRY_READY");
        } else if (committedAttempt == state.attemptId && (latest.foreground || state.releasedAtMs >= 0)
                && latest.visualSupported
                && !state.credential && RuntimeSettings.moduleEnabled() && RuntimeSettings.appLockEnabled()
                && FaceIslandController.get().claimAppLockDisplay(latest.userId)) {
            command("READY");
        }
    }

    private void command(String action) {
        if (latest == null || transport == null) return;
        AppLockEventProtocol.Command command = new AppLockEventProtocol.Command();
        command.sourceEpoch = latest.sourceEpoch;
        command.rendererEpoch = rendererEpoch;
        command.sessionId = latest.sessionId;
        command.attemptId = latest.attemptId;
        command.sequence = ++commandSequence;
        command.occurredAtMs = SystemClock.elapsedRealtime();
        command.leaseId = latest.leaseId;
        command.action = action;
        transport.sendCommand(command);
    }

    private void ensurePublished(long now) throws Exception {
        if (middleOnly || hidesSuccessSuper()) return;
        FaceIslandController lockscreen = FaceIslandController.get();
        Object content = lockscreen.currentPluginContent();
        ClassLoader loader = lockscreen.dynamicIslandDataLoader();
        if (content == null || loader == null || context == null) return;
        Object real;
        try { real = FaceIslandReflect.call(content, "real"); }
        catch (NoSuchMethodException ignored) { real = content; }
        boolean current = false, pending = false;
        if (real != null) {
            Object registered = FaceIslandReflect.field(real, "islandData");
            Object waiting = FaceIslandReflect.field(real, "pendingData");
            if (!(registered instanceof Map) || !(waiting instanceof Map)) return;
            current = data != null && ((Map<?, ?>) registered).get(KEY) == data;
            pending = data != null && ((Map<?, ?>) waiting).containsKey(data);
        }
        FaceIslandEntryState.Decision decision = entry.decide(data != null,
                content == publishedContent && real == publishedReal, false, current, pending, now);
        if (!decision.publish || now - lastPublishAt < 500L) return;
        if (real != null) {
            Object windowState = FaceIslandReflect.call(real, "getWindowState");
            if (FaceIslandReflect.bool(FaceIslandReflect.flow(FaceIslandReflect.call(windowState, "getMiPlayShow")))) return;
        }
        removePublished();
        lastPublishAt = now;
        Object next = FaceIslandDataFactory.create(context, loader, KEY, latest.userId, state.cycle, this, false);
        data = next;
        host = (FaceIslandHostView) FaceIslandReflect.call(next, "getView");
        publishedContent = content;
        publishedReal = real;
        entry.published(now);
        try {
            // 真实窗口可能在代理收到首次发布时才创建，发布后再保存其身份。
            FaceIslandReflect.call(content, "addDynamicIslandView", next, false);
            try { publishedReal = FaceIslandReflect.call(content, "real"); }
            catch (NoSuchMethodException ignored) { }
        } catch (Exception error) {
            removePublished();
            throw error;
        }
        AppLockRuntimeTrace.event("SUPER_PUBLISH", state.sessionId, state.attemptId, "cycle=" + state.cycle);
    }

    private void removePublished() {
        visibility.clear();
        Object oldContent = publishedContent;
        Object oldData = data;
        if (host != null) host.retire();
        host = null;
        data = publishedContent = publishedReal = null;
        entry.clear();
        if (oldContent == null || oldData == null) return;
        removing = true;
        try { FaceIslandReflect.call(oldContent, "removeDynamicIslandView", KEY); }
        catch (Exception error) { AppLockRuntimeTrace.error("SUPER_REMOVE_FAILED", error); }
        finally { removing = false; }
    }

    private void clearWindows() {
        retryWindow.clear();
        middle.cancel("APPLOCK_CLEAR");
        removePublished();
        committedAttempt = -1L;
    }

    private void suspend() {
        state.pause(SystemClock.elapsedRealtime());
        if (middleOnly && middle.isManuallyHidden(state.cycle)) {
            retryWindow.clear();
            middle.suspendHeldResult(state.cycle);
            removePublished();
            committedAttempt = -1L;
        } else {
            clearWindows();
        }
        command("RELEASE");
    }

    private void finish(String reason) {
        if (state.active) AppLockRuntimeTrace.event(reason, state.sessionId, state.attemptId, "");
        command("RELEASE");
        state.end();
        selection.end();
        clearWindows();
    }

    @Override public Context systemUiContext() { return context; }
    @Override public boolean isCheckGlyphMode() { return checkGlyph; }
    @Override public boolean isDynamicLoopGlyphMode() { return dynamicLoopGlyph; }
    @Override public String lockStyle() { return lockStyle; }
    @Override public FaceIslandSnapshot snapshot() { return state.snapshot(SystemClock.elapsedRealtime(), holdMs); }
    @Override public boolean isCurrent(long cycle) { return state.active && state.cycle == cycle; }
    @Override public long newViewGeneration(long cycle) { return isCurrent(cycle) ? ++state.viewGen : -1L; }
    @Override public void registerRenderer(View renderer) { renderers.add(new WeakReference<>(renderer)); }

    private void invalidateRenderers() {
        for (int index = renderers.size() - 1; index >= 0; index--) {
            View renderer = renderers.get(index).get();
            if (renderer == null) renderers.remove(index);
            else renderer.invalidate();
        }
    }

    @Override public void onRendererVisible(long cycle, long generation) {
        if (isCurrent(cycle) && generation == state.viewGen) state.visible(SystemClock.elapsedRealtime(), holdMs);
    }
    @Override public void onRendererFrame(long cycle, long generation, int phase) { }
    @Override public void onRendererCommitted(long cycle, long generation, long round, int phase) {
        if (!isCurrent(cycle) || generation != state.viewGen || round != state.attemptId || data == null) return;
        committedAttempt = round;
        if (phase == FaceIslandMotion.PHASE_SUCCESS_HOLD) {
            state.visualFinished(SystemClock.elapsedRealtime());
        }
        acknowledge();
    }
    @Override public void onLocalFaceFrameCommitted(FaceIslandVisualSession.Ticket ticket) {
        if (!currentMiddle(ticket)) return;
        committedAttempt = state.attemptId;
        acknowledge();
    }

    @Override public void pluginRemoved(long cycle) {
        if (!removing && isCurrent(cycle)) {
            if (host != null) host.retire();
            host = null;
            data = publishedContent = publishedReal = null;
            entry.clear();
            committedAttempt = -1L;
        }
    }

    private boolean canSwitch() {
        return combined && canUseSuper() && latest.foreground && state.releasedAtMs < 0
                && (!state.successLatched || state.faceSuccess);
    }

    /** 成功放行后保留同一会话曾获确认的视觉资格。 */
    private boolean visualSupportedForDisplay() {
        return latest != null && (latest.visualSupported
                || (state.successLatched && state.releasedAtMs >= 0 && visualSupportedInSession));
    }

    private boolean canUseSuper() {
        return !middleOnly && state.active && !hidesSuccessSuper() && latest != null && visualSupportedForDisplay()
                && (latest.foreground || state.releasedAtMs >= 0) && !state.credential
                && RuntimeSettings.moduleEnabled() && RuntimeSettings.appLockEnabled()
                && !(hideFingerprint && state.successLatched && "FINGERPRINT".equals(state.source))
                && FaceIslandController.get().claimAppLockDisplay(latest.userId);
    }

    @Override public void onSuperIslandClicked(long cycle) {
        if (middleOnly || !isCurrent(cycle) || state.releasedAtMs >= 0 || latest == null) return;
        if (!state.authRunning && !state.successLatched && !latest.retryAllowed) return;
        if (combined && canSwitch() && !selection.superHidden() && selection.selectMiddle(cycle)) {
            state.pause(SystemClock.elapsedRealtime());
            FaceIslandMiddleSnapshot current = state.authRunning
                    ? FaceIslandMiddleSnapshot.scanning(state.source)
                    : FaceIslandMiddleSnapshot.result(state.successLatched && state.faceSuccess, state.source);
            if (!middle.restoreForMiddle(this, cycle, state.attemptId, current)) {
                selection.automatic();
                state.resume(SystemClock.elapsedRealtime());
            }
        }
        if (!state.authRunning && !state.successLatched && latest.retryAllowed) command("RETRY");
    }

    @Override public boolean canSwipeSuper(long cycle) {
        return isCurrent(cycle) && canUseSuper() && data != null
                && !selection.middle() && !selection.switching();
    }
    @Override public void onSuperIslandSwipe(long cycle) {
        if (!canSwipeSuper(cycle) || !selection.toggleSuperHidden(cycle)) return;
        try {
            update();
        } catch (Throwable error) {
            AppLockRuntimeTrace.error("SUPER_VISIBILITY_FAILED", error);
            finish("SUPER_VISIBILITY_FAILED");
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

    @Override public void onMiddleSwipe(long cycle, long request) {
        if (middleOnly) {
            try {
                if (isCurrent(cycle) && (request == state.attemptId
                        || (acceptedResult != null && request == acceptedResult.requestId))) {
                    if (middle.hideMiddleOnly(this, cycle, request)) {
                        committedAttempt = -1L;
                        updateMiddleOnly(SystemClock.elapsedRealtime());
                    }
                }
            } catch (Throwable error) {
                retryWindow.clear();
                AppLockRuntimeTrace.error("HOLE_ENTRY_UPDATE_FAILED", error);
            }
            return;
        }
        if (!isCurrent(cycle) || request != state.attemptId || !canSwitch() || !selection.selectSuper(cycle)) return;
        state.resume(SystemClock.elapsedRealtime());
        if (!middle.hideForSuper(this, cycle, request)) selection.automatic();
    }
    @Override public void onMiddleSuperReady(long cycle, long request) {
        if (!middleOnly && isCurrent(cycle) && request == state.attemptId) selection.handoffSuper(cycle);
    }
    @Override public void onMiddleHidden(long cycle, long request) {
        if (isCurrent(cycle) && request == state.attemptId) selection.complete(cycle);
    }
    @Override public void onMiddleRestored(long cycle, long request) {
        if (isCurrent(cycle) && request == state.attemptId) selection.complete(cycle);
    }
    @Override public boolean shouldHoldMiddle() { return selection.middle() && canSwitch(); }
    @Override public void onLocalFaceEntryExpanded(FaceIslandVisualSession.Ticket ticket) { }
    @Override public void onLocalFaceResult(FaceIslandVisualSession.Ticket ticket, boolean success) { }
    @Override public void onLocalFaceExitStarted(FaceIslandVisualSession.Ticket ticket) { }
    @Override public void onLocalFaceSuperReady(FaceIslandVisualSession.Ticket ticket) {
        if (!middleOnly && !hidesSuccessSuper() && currentMiddle(ticket) && state.successLatched && state.faceSuccess) {
            middleFinished = true;
            selection.finishMiddle();
            state.visual.completeSuccess();
            state.resume(SystemClock.elapsedRealtime());
        }
    }
    @Override public void onLocalFaceAnimationFinished(FaceIslandVisualSession.Ticket ticket) {
        if (currentMiddle(ticket) && (!state.successLatched || state.faceSuccess)) {
            middleFinished = true;
            if (hidesSuccessSuper()) state.visualFinished(SystemClock.elapsedRealtime());
            if (!selection.middle()) state.resume(SystemClock.elapsedRealtime());
        }
    }
    private boolean currentMiddle(FaceIslandVisualSession.Ticket ticket) {
        return isCurrent(ticket.cycle) && (ticket.request == state.attemptId
                || (middleOnly && acceptedResult != null && ticket.request == acceptedResult.requestId))
                && middle.matches(ticket);
    }

    private boolean hidesSuccessSuper() { return hideSuccessSuper && state.successLatched; }
}
