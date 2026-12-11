package com.android.systemui.faceisland;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/** 驱动真实锁屏人脸窗口，每个回调均绑定到请求及动画阶段。 */
public final class FaceIslandLockscreenVisualController {
    private static final long RESULT_WATCHDOG_MS = 3000L;
    private static final long ENTRY_WATCHDOG_MS = 1000L;
    private static final long SUCCESS_HOLD_MS = 360L;
    private static final long EXIT_DISPLAY_CHECK_MS = 16L;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final FaceIslandVisualSession session = new FaceIslandVisualSession();
    private FaceIslandAppLockStyleWindow window;
    private boolean exitHandsOff;
    private boolean sleepExit;
    private boolean unlockExit;
    private boolean entryReady;
    private Boolean pendingSuccess;
    private boolean resultHeld;
    private boolean manualHidden, manualHiding;
    private long savedCycle = -1, savedRequest = -1;
    private FaceIslandMiddleSnapshot savedVisual;
    private boolean middleOnly, autoCollapse = true, sceneExited, resultInProgress, heldSuspended, stoppedExit;
    private long sceneExitCycle = -1, completedCycle = -1, acceptedCycle = -1;
    private boolean lockscreenCollapse, entryExpanded, waitingResultExpansion;
    private long resultHoldMs, desktopHoldMs, sceneExitAtMs = -1, sceneExitGeneration;
    private String waitingResultReason;
    private String cycleSource = FaceIslandMiddleSnapshot.SOURCE_FACE;
    private FaceIslandVisualSession.Ticket entryTicket;

    /** 固定本次会话的中岛呈现策略，普通清理不会改写配置。 */
    public void configureMiddleOnly(boolean only, boolean autoCollapse) {
        this.middleOnly = only;
        this.autoCollapse = autoCollapse;
        lockscreenCollapse = false;
    }

    /** 为锁屏仅中岛设置结果或退锁后的保留时间。 */
    public void configureLockscreenCollapse(boolean afterResult, long resultHoldMs, long desktopHoldMs) {
        lockscreenCollapse = true;
        autoCollapse = afterResult;
        this.resultHoldMs = Math.max(0, Math.min(5000, resultHoldMs));
        this.desktopHoldMs = Math.max(0, Math.min(5000, desktopHoldMs));
    }

    /** 使用独立结果身份播放成功，扫描中的中岛沿用当前窗口。 */
    public boolean showAcceptedSuccess(FaceIslandMiddleOwner owner, FaceIslandMiddleResultRequest result) {
        if (!middleOnly || result == null || acceptedCycle == result.cycle) return false;
        if (isManuallyHidden(result.cycle)) return true;
        FaceIslandVisualSession.Phase phase = session.phase();
        boolean reuseScanning = "LOCKSCREEN".equals(result.scene) && "FINGERPRINT".equals(result.source)
                && isActive(result.cycle) && !sleepExit && !unlockExit
                && (phase == FaceIslandVisualSession.Phase.ENTRY
                    || phase == FaceIslandVisualSession.Phase.SCANNING
                    || phase == FaceIslandVisualSession.Phase.PAUSED
                    || (phase == FaceIslandVisualSession.Phase.EXIT && !resultInProgress));
        boolean resumeClose = reuseScanning && phase == FaceIslandVisualSession.Phase.EXIT;
        boolean alreadyExited = sceneExitCycle == result.cycle;
        long previousExitAt = sceneExitAtMs;
        if (reuseScanning) {
            main.removeCallbacksAndMessages(this);
            pendingSuccess = null;
            waitingResultExpansion = false;
            waitingResultReason = null;
            resultHeld = heldSuspended = stoppedExit = exitHandsOff = false;
        } else {
            cancel("ACCEPTED_SUCCESS_TAKEOVER");
        }
        sceneExited = alreadyExited;
        sceneExitAtMs = alreadyExited ? previousExitAt : -1;
        sceneExitCycle = alreadyExited ? result.cycle : -1;
        completedCycle = -1;
        acceptedCycle = result.cycle;
        resultInProgress = true;
        session.begin(result.cycle, result.requestId);
        FaceIslandVisualSession.Ticket ticket = reuseScanning ? session.ticket()
                : session.advance(FaceIslandVisualSession.Phase.SUCCESS);
        FaceIslandMiddleSnapshot snapshot = FaceIslandMiddleSnapshot.successStarting(result.source);
        cycleSource = snapshot.source;
        remember(result.cycle, result.requestId, snapshot);
        try {
            if (!reuseScanning) {
                entryTicket = ticket;
                window = FaceIslandAppLockStyleWindow.showRestored(owner.systemUiContext(), owner.isCheckGlyphMode(), snapshot,
                        () -> { if (matches(ticket)) entryReady = true; },
                        () -> onEntryExpanded(owner, ticket),
                        () -> resultFinished(owner, ticket, true, "ACCEPTED_SUCCESS"));
            } else if (resumeClose) {
                entryTicket = ticket;
                entryExpanded = false;
                window.resumeAfterClose(() -> onEntryExpanded(owner, ticket));
                entryReady = true;
            }
            bindFrameCommit(owner, result.cycle, result.requestId);
            window.setSwipeUpHandler(() -> owner.onMiddleSwipe(result.cycle, result.requestId));
            if (reuseScanning) {
                acceptResult(owner, true);
                trace("MIDDLE_SUCCESS_TAKEOVER", session.ticket(), "reusedWindow=true resumeClose=" + resumeClose);
            } else {
                owner.onLocalFaceResult(ticket, true);
                schedule(() -> resultFinished(owner, ticket, true, "ACCEPTED_SUCCESS_WATCHDOG"), RESULT_WATCHDOG_MS);
            }
            return true;
        } catch (Throwable error) {
            cancel("ACCEPTED_SUCCESS_ERROR");
            return false;
        }
    }

    /** 标记真实退出；正在播放的结果必须先播完。 */
    public void onSceneExited(FaceIslandMiddleOwner owner, long cycle) {
        onSceneExitedInternal(owner, cycle, SystemClock.elapsedRealtime(), false);
    }

    /** 记录实际退锁时刻，桌面保留从该时刻开始。 */
    public void onSceneExited(FaceIslandMiddleOwner owner, long cycle, long sceneExitAtMs) {
        onSceneExitedInternal(owner, cycle, sceneExitAtMs, true);
    }

    private void onSceneExitedInternal(FaceIslandMiddleOwner owner, long cycle, long exitAtMs, boolean timed) {
        if (!middleOnly) return;
        if ((window != null && !isActive(cycle))
                || (heldSuspended && session.ticket().cycle != cycle)) return;
        if (sceneExited && sceneExitCycle == cycle) return;
        sceneExitCycle = cycle;
        sceneExitGeneration++;
        sceneExited = true;
        sceneExitAtMs = exitAtMs;
        if (timed && lockscreenCollapse) {
            if (!autoCollapse && isActive(cycle) && resultHeld) scheduleDesktopExit(owner, session.ticket());
            else if (heldSuspended && session.ticket().cycle == cycle) {
                heldSuspended = resultHeld = false;
                completedCycle = cycle;
                FaceIslandVisualSession.Ticket finished = session.advance(FaceIslandVisualSession.Phase.FINISHED);
                owner.onLocalFaceAnimationFinished(finished);
                if (matches(finished)) session.end();
            }
            return;
        }
        if (isActive(cycle) && resultHeld) {
            resultHeld = false;
            startExit(owner, false, "SCENE_EXITED");
        } else if (heldSuspended && session.ticket().cycle == cycle) {
            heldSuspended = resultHeld = false;
            completedCycle = cycle;
            FaceIslandVisualSession.Ticket finished = session.advance(FaceIslandVisualSession.Phase.FINISHED);
            owner.onLocalFaceAnimationFinished(finished);
            if (matches(finished)) session.end();
        }
    }

    /** 仅撤销当前周期的退出条件，已经开始的收缩继续完成。 */
    public void onSceneExitCancelled(long cycle) {
        if (!middleOnly || sceneExitCycle != cycle) return;
        sceneExited = false;
        sceneExitGeneration++;
        sceneExitCycle = -1;
        sceneExitAtMs = -1;
    }

    /** 遮挡时暂存已播放完的末帧并立即让出窗口，不保存未完成的结果。 */
    public boolean suspendHeldResult(long cycle) {
        if (isManuallyHidden(cycle)) {
            main.removeCallbacksAndMessages(this);
            if (window != null) window.dismiss();
            window = null;
            entryReady = manualHiding = resultHeld = resultInProgress = false;
            manualHidden = true;
            completedCycle = cycle;
            session.advance(FaceIslandVisualSession.Phase.HIDDEN);
            return true;
        }
        if (!middleOnly || autoCollapse || !isActive(cycle) || !resultHeld || sceneExited
                || savedVisual == null || savedCycle != cycle) return false;
        session.advance(FaceIslandVisualSession.Phase.HIDDEN);
        main.removeCallbacksAndMessages(this);
        FaceIslandAppLockStyleWindow old = window;
        window = null;
        entryReady = false;
        heldSuspended = true;
        old.dismiss();
        return true;
    }

    /** 遮挡解除后恢复原结果的静止末帧，不重新播放或重复通知结果。 */
    public boolean restoreHeldResult(FaceIslandMiddleOwner owner, long cycle) {
        if (!middleOnly || autoCollapse || !heldSuspended || sceneExited || window != null
                || savedCycle != cycle || savedVisual == null || session.ticket().cycle != cycle) return false;
        FaceIslandMiddleSnapshot snapshot = savedVisual;
        long request = savedRequest;
        FaceIslandVisualSession.Ticket ticket = session.advance(snapshot.successStage()
                ? FaceIslandVisualSession.Phase.SUCCESS : FaceIslandVisualSession.Phase.FAILURE);
        try {
            window = FaceIslandAppLockStyleWindow.showRestored(owner.systemUiContext(), owner.isCheckGlyphMode(),
                    snapshot, () -> { if (matches(ticket)) entryReady = true; }, null, null);
            bindFrameCommit(owner, cycle, request);
            window.setSwipeUpHandler(() -> owner.onMiddleSwipe(cycle, request));
            heldSuspended = false;
            return true;
        } catch (Throwable error) {
            cancel("RESTORE_HELD_ERROR");
            return false;
        }
    }

    /** 结果动画及收缩结束、窗口已经移除。 */
    public boolean isResultFinished(long cycle) { return completedCycle == cycle; }

    /** 当前尝试被用户上滑收起后，迟到结果和刷新不能重新显示。 */
    public boolean isManuallyHidden(long cycle) {
        return middleOnly && savedCycle == cycle && session.ticket().cycle == cycle
                && (manualHidden || manualHiding);
    }

    /** 真实的新认证请求不继承上一次尝试的手动隐藏。 */
    public boolean isManuallyHidden(long cycle, long request) {
        return isManuallyHidden(cycle) && savedRequest == request;
    }

    /** 只恢复当前尝试隐藏的扫描，不把已经到达的结果重新画成扫描。 */
    public boolean canRestoreHiddenScanning(long cycle, long request) {
        return isManuallyHidden(cycle, request) && session.isFor(cycle, request)
                && !sceneExited && savedVisual != null && savedVisual.scanningStage();
    }

    /** 点击挖孔时从保存进度恢复同一次扫描，并作废此前的收缩回调。 */
    public boolean restoreHiddenScanning(FaceIslandMiddleOwner owner, long cycle, long request) {
        if (!canRestoreHiddenScanning(cycle, request)) return false;
        FaceIslandMiddleSnapshot snapshot = savedVisual;
        if (restoreForMiddle(owner, cycle, request,
                FaceIslandMiddleSnapshot.scanning(owner.authSource()))) return true;
        // 窗口暂不可用时保留用户原来的隐藏选择，后续点击仍可恢复同次扫描。
        session.begin(cycle, request);
        session.advance(FaceIslandVisualSession.Phase.HIDDEN);
        remember(cycle, request, snapshot);
        manualHidden = true;
        completedCycle = cycle;
        trace("MIDDLE_RESTORE_FAILED", session.ticket(), "keptHidden=true authRestarted=false");
        return false;
    }

    /** 同一锁屏周期的新认证请求也必须替换旧窗口和旧任务。 */
    public boolean startScanning(FaceIslandMiddleOwner owner, long cycle, long request) {
        if (isManuallyHidden(cycle, request)) return true;
        if (isActive(cycle, request)) return true;
        cancel("NEW_REQUEST");
        FaceIslandVisualSession.Ticket entry = session.begin(cycle, request);
        entryTicket = entry;
        remember(cycle, request, FaceIslandMiddleSnapshot.scanning(owner.authSource()));
        try {
            window = FaceIslandAppLockStyleWindow.showScanning(owner.systemUiContext(), owner.isCheckGlyphMode(),
                    () -> onEntryReady(owner, entry), () -> onEntryExpanded(owner, entry));
            window.setLoopOrigin(owner.scanStartMs());
            bindFrameCommit(owner, cycle, request);
            window.setSwipeUpHandler(() -> owner.onMiddleSwipe(cycle, request));
            trace("LOCAL_AUTH_ENTRY_START", entry, "");
            trace("LOCAL_AUTH_PUBLISH", entry, "renderer=" + (owner.isCheckGlyphMode() ? "LOTTIE" : "SHARED_FACE"));
            return true;
        } catch (Throwable error) {
            trace("LOCAL_AUTH_BLOCKED", entry, "error=" + error.getClass().getSimpleName());
            cancel("WINDOW_ERROR");
            return false;
        }
    }

    /** 应用锁在同一页面重试时复用已显示窗口，只替换图案与本轮回调。 */
    boolean continueScanning(FaceIslandMiddleOwner owner, long cycle, long request) {
        if (isManuallyHidden(cycle, request)) return true;
        if (isActive(cycle, request)) return true;
        if (!isActive(cycle) || !entryReady || manualHidden || manualHiding
                || session.phase() == FaceIslandVisualSession.Phase.EXIT) {
            return startScanning(owner, cycle, request);
        }
        main.removeCallbacksAndMessages(this);
        session.begin(cycle, request);
        waitingResultExpansion = false;
        completedCycle = acceptedCycle = sceneExitCycle = -1;
        sceneExited = false;
        resultInProgress = heldSuspended = false;
        FaceIslandVisualSession.Ticket scanning = session.advance(FaceIslandVisualSession.Phase.SCANNING);
        pendingSuccess = null;
        resultHeld = false;
        remember(cycle, request, FaceIslandMiddleSnapshot.scanning(owner.authSource()));
        try {
            window.restartScanning();
            bindFrameCommit(owner, cycle, request);
            window.setSwipeUpHandler(() -> owner.onMiddleSwipe(cycle, request));
            trace("LOCAL_AUTH_RETRY_IN_PLACE", scanning, "");
            return true;
        } catch (Throwable error) {
            trace("LOCAL_AUTH_RETRY_FAILED", scanning, "error=" + error.getClass().getSimpleName());
            cancel("RETRY_WINDOW_ERROR");
            return false;
        }
    }

    /** 应用锁的停止通知可能早于失败，只暂停图案等待下一条明确事实。 */
    void holdScanning(long cycle, long request) {
        if (!isActive(cycle, request) || !entryReady
                || session.phase() != FaceIslandVisualSession.Phase.SCANNING) return;
        FaceIslandVisualSession.Ticket paused = session.advance(FaceIslandVisualSession.Phase.PAUSED);
        window.pauseScanning();
        trace("LOCAL_AUTH_SCAN_PAUSED", paused, "");
    }

    private void onEntryReady(FaceIslandMiddleOwner owner, FaceIslandVisualSession.Ticket entry) {
        // 展开属于同一个窗口，指纹接管可先更新认证身份，再等待这个窗口的首帧。
        if (entryTicket != entry || entryReady || window == null || session.ticket().cycle != entry.cycle
                || manualHidden || manualHiding || sleepExit || unlockExit
                || session.phase() == FaceIslandVisualSession.Phase.EXIT) return;
        entryReady = true;
        Boolean result = pendingSuccess;
        pendingSuccess = null;
        if (result != null) showResult(owner, result);
        FaceIslandVisualSession.Ticket current = session.ticket();
        owner.onMiddleRestored(current.cycle, current.request);
    }

    private void onEntryExpanded(FaceIslandMiddleOwner owner, FaceIslandVisualSession.Ticket entry) {
        if (entryTicket != entry || window == null || session.ticket().cycle != entry.cycle
                || manualHiding || manualHidden || sleepExit || unlockExit
                || session.phase() == FaceIslandVisualSession.Phase.EXIT) return;
        entryExpanded = true;
        if (waitingResultExpansion) {
            waitingResultExpansion = false;
            finishLockscreenResult(owner, session.ticket(), waitingResultReason);
            return;
        }
        if (!matches(entry) || !entryReady || session.phase() != FaceIslandVisualSession.Phase.ENTRY) return;
        FaceIslandVisualSession.Ticket scanning = session.advance(FaceIslandVisualSession.Phase.SCANNING);
        owner.onLocalFaceEntryExpanded(scanning);
    }

    /** 人脸成功只允许消费当前请求一次。 */
    public void showSuccess(FaceIslandMiddleOwner owner, long cycle, long request) {
        if (updateHiddenResult(cycle, request, true)) return;
        if (!isActive(cycle, request)) return;
        FaceIslandVisualSession.Phase phase = session.phase();
        if (phase != FaceIslandVisualSession.Phase.ENTRY && phase != FaceIslandVisualSession.Phase.SCANNING
                && phase != FaceIslandVisualSession.Phase.PAUSED) return;
        cycleSource = FaceIslandMiddleSnapshot.SOURCE_FACE;
        acceptResult(owner, true);
    }

    /** 只有明确失败或错误才播放失败素材。 */
    public void showFailure(FaceIslandMiddleOwner owner, long cycle, long request) {
        if (updateHiddenResult(cycle, request, false)) return;
        if (!isActive(cycle, request)) return;
        FaceIslandVisualSession.Phase phase = session.phase();
        if (middleOnly && phase == FaceIslandVisualSession.Phase.EXIT && stoppedExit
                && !sleepExit && !unlockExit && !resultInProgress) {
            startLateFailure(owner, cycle, request);
            return;
        }
        if (phase != FaceIslandVisualSession.Phase.ENTRY && phase != FaceIslandVisualSession.Phase.SCANNING
                && phase != FaceIslandVisualSession.Phase.PAUSED) return;
        acceptResult(owner, false);
    }

    /** 接管及普通停止直接从当前画面收起，取消剩余成功交接。 */
    public void close(FaceIslandMiddleOwner owner, long cycle, String reason) {
        if (isManuallyHidden(cycle)) return;
        if (manualHidden) { cancel(reason); return; }
        if (!isActive(cycle)) return;
        if (session.phase() == FaceIslandVisualSession.Phase.EXIT && !exitHandsOff) return;
        stoppedExit = middleOnly && "STOPPED".equals(reason) && !resultInProgress;
        startExit(owner, false, reason);
    }

    /** 退锁只留下独立的普通回收，认证及超级岛到期后仍能完成本次收缩。 */
    public void closeForUnlock(long cycle, String reason) {
        if (window == null) {
            if (savedCycle == cycle || session.ticket().cycle == cycle) cancel(reason);
            return;
        }
        if (!isActive(cycle) || sleepExit || unlockExit) return;
        if (!window.isDisplayOn()) { cancel("UNLOCK_DISPLAY_OFF"); return; }
        unlockExit = true;
        pendingSuccess = null;
        resultHeld = false;
        manualHidden = manualHiding = false;
        startExit(null, false, reason);
    }

    /** 认证已作废后，仅保留仍亮屏窗口的短暂收缩，完成回调不再通知认证周期。 */
    public void closeForSleep() {
        if (window == null) { cancel("SLEEP_NO_VISIBLE_MIDDLE"); return; }
        if (sleepExit) return;
        if (!window.isDisplayOn()) {
            cancel("SLEEP_DISPLAY_OFF");
            return;
        }
        main.removeCallbacksAndMessages(this);
        FaceIslandVisualSession.Ticket exit = session.advance(FaceIslandVisualSession.Phase.EXIT);
        sleepExit = true;
        unlockExit = false;
        exitHandsOff = false;
        trace("LOCAL_AUTH_SLEEP_EXIT_START", exit, "");
        try {
            window.startSleepClose(() -> finishWindow(null, exit, "SLEEP_EXIT_END"));
            schedule(() -> finishWindow(null, exit, "SLEEP_EXIT_WATCHDOG"),
                    FaceIslandAppLockStyleWindow.exitWatchdogMs());
            schedule(() -> checkExitDisplay(exit), EXIT_DISPLAY_CHECK_MS);
        } catch (Throwable error) {
            finishWindow(null, exit, "SLEEP_EXIT_ERROR");
        }
    }

    /** 唤醒和新周期只取消此前独立回收，不影响正常认证窗口。 */
    public void cancelDetachedExit(String reason) {
        if (sleepExit || unlockExit) cancel(reason);
    }

    private void checkExitDisplay(FaceIslandVisualSession.Ticket exit) {
        if (!matches(exit) || window == null || (!sleepExit && !unlockExit)) return;
        if (!window.isDisplayOn()) {
            finishWindow(null, exit, unlockExit ? "UNLOCK_DISPLAY_OFF" : "SLEEP_DISPLAY_OFF");
            return;
        }
        schedule(() -> checkExitDisplay(exit), EXIT_DISPLAY_CHECK_MS);
    }

    /** 判断指定锁屏周期是否仍持有窗口。 */
    public boolean isActive(long cycle) {
        return window != null && session.ticket().cycle == cycle;
    }

    /** 判断窗口是否属于指定的真实认证请求。 */
    public boolean isActive(long cycle, long request) {
        return window != null && session.isFor(cycle, request);
    }

    boolean isScanning() {
        return window != null && pendingSuccess == null && (session.phase() == FaceIslandVisualSession.Phase.ENTRY
                || session.phase() == FaceIslandVisualSession.Phase.SCANNING);
    }

    boolean matches(FaceIslandVisualSession.Ticket ticket) { return session.matches(ticket); }

    /** 用户已选择超级岛时，新认证只更新可恢复状态。 */
    void prepareHiddenScanning(long cycle, long request) {
        if (manualHidden && savedCycle == cycle && savedRequest == request) return;
        cancel("NEW_HIDDEN_REQUEST");
        session.begin(cycle, request);
        session.advance(FaceIslandVisualSession.Phase.HIDDEN);
        remember(cycle, request, FaceIslandMiddleSnapshot.scanning());
        manualHidden = true;
    }

    /** 仅中岛上滑只收缩画面，认证事实及后续真实重试由宿主管理。 */
    public boolean hideMiddleOnly(FaceIslandMiddleOwner owner, long cycle, long request) {
        if (!middleOnly || !isActive(cycle, request) || manualHiding || manualHidden
                || sleepExit || unlockExit || session.phase() == FaceIslandVisualSession.Phase.EXIT) return false;
        remember(cycle, request, pendingSuccess == null ? window.captureVisual()
                : FaceIslandMiddleSnapshot.result(pendingSuccess));
        pendingSuccess = null;
        resultHeld = heldSuspended = resultInProgress = stoppedExit = false;
        main.removeCallbacksAndMessages(this);
        FaceIslandVisualSession.Ticket hidden = session.advance(FaceIslandVisualSession.Phase.HIDDEN);
        manualHiding = true;
        owner.onLocalFaceExitStarted(hidden);
        trace("MIDDLE_ONLY_MANUAL_HIDE_START", hidden, "");
        try {
            window.startClose(() -> finishManualHide(owner, hidden));
            schedule(() -> finishManualHide(owner, hidden), FaceIslandAppLockStyleWindow.exitWatchdogMs());
        } catch (Throwable error) {
            finishManualHide(owner, hidden);
        }
        return true;
    }

    /** 手动切换保存图案播放进度，收起结束只完成显示切换。 */
    boolean hideForSuper(FaceIslandMiddleOwner owner, long cycle, long request) {
        if (middleOnly || !isActive(cycle, request) || manualHiding || sleepExit) return false;
        remember(cycle, request, pendingSuccess == null ? window.captureVisual()
                : FaceIslandMiddleSnapshot.result(pendingSuccess));
        pendingSuccess = null;
        main.removeCallbacksAndMessages(this);
        FaceIslandVisualSession.Ticket hidden = session.advance(FaceIslandVisualSession.Phase.HIDDEN);
        manualHiding = true;
        try {
            window.startExit(() -> {
                if (matches(hidden) && manualHiding) owner.onMiddleSuperReady(cycle, request);
            }, () -> finishManualHide(owner, hidden));
            schedule(() -> finishManualHide(owner, hidden), FaceIslandAppLockStyleWindow.exitWatchdogMs());
        } catch (Throwable error) {
            finishManualHide(owner, hidden);
        }
        return true;
    }

    private void finishManualHide(FaceIslandMiddleOwner owner, FaceIslandVisualSession.Ticket hidden) {
        if (!matches(hidden) || !manualHiding || window == null) return;
        FaceIslandAppLockStyleWindow old = window;
        window = null;
        manualHiding = false;
        manualHidden = true;
        main.removeCallbacksAndMessages(this);
        old.dismiss();
        trace("MIDDLE_MANUAL_HIDE", hidden, "progress=" + savedVisual.progress);
        if (middleOnly) {
            completedCycle = hidden.cycle;
            entryReady = false;
            owner.onLocalFaceAnimationFinished(hidden);
        } else {
            owner.onMiddleHidden(hidden.cycle, hidden.request);
        }
    }

    /** 从同一请求保存的进度恢复，隐藏期间的新结果优先决定素材。 */
    boolean restoreForMiddle(FaceIslandMiddleOwner owner, long cycle, long request,
                             FaceIslandMiddleSnapshot currentStage) {
        FaceIslandMiddleSnapshot snapshot = savedCycle == cycle && savedRequest == request
                && savedVisual != null && savedVisual.scanningStage() == currentStage.scanningStage()
                && savedVisual.successStage() == currentStage.successStage() ? savedVisual : currentStage;
        cancel("RESTORE_MIDDLE");
        remember(cycle, request, snapshot);
        session.begin(cycle, request);
        FaceIslandVisualSession.Ticket ticket = snapshot.scanningStage() ? session.ticket()
                : session.advance(snapshot.successStage() ? FaceIslandVisualSession.Phase.SUCCESS
                : FaceIslandVisualSession.Phase.FAILURE);
        entryTicket = ticket;
        try {
            window = FaceIslandAppLockStyleWindow.showRestored(owner.systemUiContext(), owner.isCheckGlyphMode(), snapshot,
                    () -> onEntryReady(owner, ticket),
                    () -> onEntryExpanded(owner, ticket),
                    () -> resultFinished(owner, ticket, snapshot.successStage(), "RESTORED_RESULT"));
            bindFrameCommit(owner, cycle, request);
            window.setSwipeUpHandler(() -> owner.onMiddleSwipe(cycle, request));
            trace("MIDDLE_MANUAL_RESTORE", ticket, "resource=" + snapshot.resource
                    + " progress=" + snapshot.progress + " playing=" + snapshot.playing);
            return true;
        } catch (Throwable error) {
            cancel("RESTORE_ERROR");
            return false;
        }
    }

    private boolean updateHiddenResult(long cycle, long request, boolean success) {
        if ((!manualHidden && !manualHiding) || savedCycle != cycle || savedRequest != request) return false;
        remember(cycle, request, FaceIslandMiddleSnapshot.result(success));
        trace("MIDDLE_HIDDEN_RESULT", session.ticket(), "success=" + success);
        return true;
    }

    private void remember(long cycle, long request, FaceIslandMiddleSnapshot snapshot) {
        savedCycle = cycle;
        savedRequest = request;
        savedVisual = snapshot;
    }

    /** 换用户、新锁屏或主动撤销时直接清理，令所有在途回调失效。 */
    public void cancel(String reason) {
        FaceIslandVisualSession.Ticket previous = session.ticket();
        session.end();
        main.removeCallbacksAndMessages(this);
        FaceIslandAppLockStyleWindow old = window;
        window = null;
        exitHandsOff = false;
        sleepExit = false;
        unlockExit = false;
        entryReady = false;
        pendingSuccess = null;
        resultHeld = false;
        manualHidden = manualHiding = false;
        savedVisual = null;
        savedCycle = savedRequest = -1;
        completedCycle = acceptedCycle = sceneExitCycle = -1;
        sceneExited = false;
        resultInProgress = heldSuspended = stoppedExit = false;
        entryExpanded = waitingResultExpansion = false;
        waitingResultReason = null;
        entryTicket = null;
        sceneExitAtMs = -1;
        if (old != null) {
            old.dismiss();
            trace("LOCAL_AUTH_REMOVE", previous, "reason=" + reason);
        }
    }

    /** 同一真实请求的迟到失败可接管普通停止，不允许接管其他退出。 */
    private void startLateFailure(FaceIslandMiddleOwner owner, long cycle, long request) {
        cancel("LATE_FAILURE_TAKEOVER");
        resultInProgress = true;
        session.begin(cycle, request);
        FaceIslandVisualSession.Ticket ticket = session.advance(FaceIslandVisualSession.Phase.FAILURE);
        entryTicket = ticket;
        FaceIslandMiddleSnapshot snapshot = FaceIslandMiddleSnapshot.failureStarting();
        remember(cycle, request, snapshot);
        try {
            window = FaceIslandAppLockStyleWindow.showRestored(owner.systemUiContext(), owner.isCheckGlyphMode(),
                    snapshot, () -> { if (matches(ticket)) entryReady = true; },
                    () -> onEntryExpanded(owner, ticket),
                    () -> resultFinished(owner, ticket, false, "LATE_FAILURE"));
            bindFrameCommit(owner, cycle, request);
            window.setSwipeUpHandler(() -> owner.onMiddleSwipe(cycle, request));
            owner.onLocalFaceResult(ticket, false);
            schedule(() -> resultFinished(owner, ticket, false, "LATE_FAILURE_WATCHDOG"), RESULT_WATCHDOG_MS);
        } catch (Throwable error) {
            cancel("LATE_FAILURE_WINDOW_ERROR");
        }
    }

    /** 首帧尚未就绪时只登记第一个结果，不等待整个展开结束。 */
    private void acceptResult(FaceIslandMiddleOwner owner, boolean success) {
        if (pendingSuccess != null) return;
        if (!entryReady) {
            pendingSuccess = success;
            FaceIslandVisualSession.Ticket entry = session.ticket();
            schedule(() -> recoverPendingEntry(owner, entry), ENTRY_WATCHDOG_MS);
            trace("LOCAL_AUTH_RESULT_PENDING", entry, "success=" + success);
            return;
        }
        showResult(owner, success);
    }

    private void recoverPendingEntry(FaceIslandMiddleOwner owner, FaceIslandVisualSession.Ticket entry) {
        if (!matches(entry) || window == null || pendingSuccess == null || entryReady) return;
        try {
            if (window.forceEntry()) {
                onEntryReady(owner, entryTicket);
                return;
            }
        } catch (Throwable error) {
            trace("LOCAL_AUTH_ENTRY_RECOVERY_ERROR", entry, "error=" + error.getClass().getSimpleName());
        }
        pendingSuccess = null;
        resultInProgress = true;
        startExit(owner, false, "ENTRY_UNAVAILABLE");
    }

    private void showResult(FaceIslandMiddleOwner owner, boolean success) {
        resultInProgress = true;
        main.removeCallbacksAndMessages(this);
        FaceIslandVisualSession.Ticket result = session.advance(success
                ? FaceIslandVisualSession.Phase.SUCCESS : FaceIslandVisualSession.Phase.FAILURE);
        owner.onLocalFaceResult(result, success);
        String stage = success ? "LOCAL_AUTH_SUCCESS" : "LOCAL_AUTH_FAILURE";
        try {
            window.showResult(success
                            ? FaceIslandMiddleSnapshot.successResource(cycleSource)
                            : FaceIslandMiddleSnapshot.FAILURE,
                    () -> resultFinished(owner, result, success, stage));
            schedule(() -> resultFinished(owner, result, success, stage + "_WATCHDOG"), RESULT_WATCHDOG_MS);
            trace(stage, result, "");
        } catch (Throwable error) {
            trace(stage + "_EXCEPTION", result, "error=" + error.getClass().getSimpleName());
            resultFinished(owner, result, success, stage + "_ERROR");
        }
    }

    private void resultFinished(FaceIslandMiddleOwner owner, FaceIslandVisualSession.Ticket result,
                                boolean success, String reason) {
        if (!matches(result) || window == null) return;
        main.removeCallbacksAndMessages(this);
        if (middleOnly && reason.endsWith("_WATCHDOG") && !window.setStaticResult(success)) {
            startExit(owner, false, "RESULT_STATIC_ERROR");
            return;
        }
        FaceIslandVisualSession.Ticket hold = session.advance(success
                ? FaceIslandVisualSession.Phase.SUCCESS : FaceIslandVisualSession.Phase.FAILURE);
        remember(result.cycle, result.request, FaceIslandMiddleSnapshot.result(success));
        if (middleOnly) {
            if (lockscreenCollapse) {
                if (!entryExpanded) {
                    waitingResultExpansion = true;
                    waitingResultReason = reason;
                    schedule(() -> recoverResultExpansion(owner, hold), ENTRY_WATCHDOG_MS);
                } else {
                    finishLockscreenResult(owner, hold, reason);
                }
                return;
            }
            if (!autoCollapse && !sceneExited) {
                resultHeld = true;
                trace("MIDDLE_ONLY_RESULT_HOLD", hold, "success=" + success);
            } else {
                startExit(owner, false, reason);
            }
            return;
        }
        if (owner.shouldHoldMiddle()) {
            resultHeld = true;
            trace("MIDDLE_MANUAL_RESULT_HOLD", hold, "success=" + success);
            return;
        }
        if (success) {
            trace("LOCAL_AUTH_SUCCESS_HOLD", hold, "reason=" + reason);
            schedule(() -> {
                if (matches(hold)) startExit(owner, true, reason);
            }, SUCCESS_HOLD_MS);
        } else {
            startExit(owner, owner.shouldHandoffFailedMiddle(), reason);
        }
    }

    /** 展开结束回调丢失时固定结果末帧，避免永久等待。 */
    private void recoverResultExpansion(FaceIslandMiddleOwner owner, FaceIslandVisualSession.Ticket hold) {
        if (!matches(hold) || window == null || !waitingResultExpansion) return;
        waitingResultExpansion = false;
        if (!window.setStaticResult(session.phase() == FaceIslandVisualSession.Phase.SUCCESS)) {
            startExit(owner, false, "EXPANSION_STATIC_ERROR");
            return;
        }
        trace("MIDDLE_ENTRY_EXPANSION_WATCHDOG", hold, "resultStatic=true");
        finishLockscreenResult(owner, hold, waitingResultReason);
    }

    private void finishLockscreenResult(FaceIslandMiddleOwner owner, FaceIslandVisualSession.Ticket hold,
                                        String reason) {
        if (!matches(hold) || window == null) return;
        if (autoCollapse) {
            if (resultHoldMs == 0) {
                startExit(owner, false, reason);
            } else {
                schedule(() -> { if (matches(hold)) startExit(owner, false, reason); }, resultHoldMs);
            }
        } else {
            resultHeld = true;
            if (sceneExited) scheduleDesktopExit(owner, hold);
        }
    }

    private void scheduleDesktopExit(FaceIslandMiddleOwner owner, FaceIslandVisualSession.Ticket hold) {
        long generation = sceneExitGeneration;
        long delay = Math.max(0, desktopHoldMs - Math.max(0, SystemClock.elapsedRealtime() - sceneExitAtMs));
        if (delay == 0) {
            if (matches(hold) && sceneExited && resultHeld) {
                resultHeld = false;
                startExit(owner, false, "SCENE_EXITED");
            }
            return;
        }
        schedule(() -> {
            if (matches(hold) && sceneExited && resultHeld && generation == sceneExitGeneration) {
                resultHeld = false;
                startExit(owner, false, "SCENE_EXITED");
            }
        }, delay);
    }

    /** 原生页面已放行时，继续完成此前由用户固定的结果画面交接。 */
    void releaseHeldResult(FaceIslandMiddleOwner owner) {
        if (!resultHeld || window == null) return;
        resultHeld = false;
        startExit(owner, !middleOnly && session.phase() == FaceIslandVisualSession.Phase.SUCCESS, "APPLOCK_RELEASED");
    }

    private void startExit(FaceIslandMiddleOwner owner, boolean handoff, String reason) {
        if (window == null) return;
        main.removeCallbacksAndMessages(this);
        FaceIslandVisualSession.Ticket exit = session.advance(FaceIslandVisualSession.Phase.EXIT);
        exitHandsOff = handoff;
        if (owner != null) owner.onLocalFaceExitStarted(exit);
        trace(owner == null ? "LOCAL_AUTH_UNLOCK_EXIT_START" : "LOCAL_AUTH_EXIT_START", exit,
                "handoff=" + handoff + " reason=" + reason);
        Runnable finished = () -> finishWindow(owner, exit, owner == null ? "UNLOCK_EXIT_END" : "EXIT_END");
        try {
            if (handoff) {
                window.startExit(() -> {
                    if (matches(exit)) owner.onLocalFaceSuperReady(exit);
                }, finished, owner.middleSuperStartMs());
            } else {
                window.startClose(finished);
            }
            schedule(() -> finishWindow(owner, exit, owner == null ? "UNLOCK_EXIT_WATCHDOG" : "EXIT_WATCHDOG"),
                    FaceIslandAppLockStyleWindow.exitWatchdogMs());
            if (owner == null) schedule(() -> checkExitDisplay(exit), EXIT_DISPLAY_CHECK_MS);
        } catch (Throwable error) {
            finishWindow(owner, exit, owner == null ? "UNLOCK_EXIT_ERROR" : "EXIT_ERROR");
        }
    }

    private void finishWindow(FaceIslandMiddleOwner owner, FaceIslandVisualSession.Ticket exit, String reason) {
        if (!matches(exit) || window == null) return;
        FaceIslandAppLockStyleWindow old = window;
        if (owner != null) remember(exit.cycle, exit.request, old.captureVisual());
        else {
            savedVisual = null;
            savedCycle = savedRequest = -1;
        }
        window = null;
        sleepExit = false;
        unlockExit = false;
        main.removeCallbacksAndMessages(this);
        FaceIslandVisualSession.Ticket finished = session.advance(FaceIslandVisualSession.Phase.FINISHED);
        if (middleOnly && owner != null && resultInProgress) completedCycle = exit.cycle;
        old.dismiss();
        trace("LOCAL_AUTH_REMOVE", finished, "reason=" + reason);
        if (owner != null) owner.onLocalFaceAnimationFinished(finished);
        if (matches(finished)) session.end();
    }

    private void bindFrameCommit(FaceIslandMiddleOwner owner, long cycle, long request) {
        FaceIslandAppLockStyleWindow currentWindow = window;
        currentWindow.setFrameCommitHandler(() -> {
            if (window == currentWindow && isActive(cycle, request) && !manualHiding && !manualHidden
                    && session.phase() != FaceIslandVisualSession.Phase.HIDDEN
                    && session.phase() != FaceIslandVisualSession.Phase.EXIT) {
                owner.onLocalFaceFrameCommitted(session.ticket());
            }
        });
    }

    private void schedule(Runnable action, long delay) {
        main.postAtTime(action, this, SystemClock.uptimeMillis() + delay);
    }

    private static void trace(String stage, FaceIslandVisualSession.Ticket ticket, String detail) {
        FaceIslandRuntimeTrace.nativeFaceBridge(stage, null, null, null,
                "cycle=" + ticket.cycle + " request=" + ticket.request
                        + " generation=" + ticket.generation + " " + detail);
    }
}
