package com.android.systemui.faceisland;

import com.leon.superisland.module.RuntimeSettings;
import com.leon.superisland.settings.FaceAnimationMode;

/** 按认证周期协调原生中岛终态与模块超级岛的显示起点。 */
public final class FaceIslandAnimationCoordinator {
    public static final int LOCAL_IDLE = 0;
    public static final int LOCAL_ENTRY = 1;
    public static final int LOCAL_SCANNING = 2;
    public static final int LOCAL_SUCCESS = 3;
    public static final int LOCAL_EXIT = 4;
    public static final int LOCAL_SUPER_EXPANDING = 5;
    public static final int LOCAL_SUPER_HOLD = 6;
    public static final int LOCAL_CLEANUP = 7;
    public static final int LOCAL_FAILURE = 8;
    /** 原生人脸循环、成功态和插件清理合计可能超过一秒，回退仍需有界。 */
    private static final long NATIVE_TERMINAL_WATCHDOG_MS = 3500L;
    private long cycle = -1L;
    private long authStartedAt = -1L;
    private String mode = FaceAnimationMode.DEFAULT;
    private boolean waitingForNativeTerminal;
    private boolean nativeTerminal;
    private boolean nativeFaceViewObserved;
    private boolean nativeFaceViewHidden;
    private String terminalReason = "NONE";
    private int localState = LOCAL_IDLE;

    /** 开启新周期并锁存模式；周期内设置变化不影响当前值。 */
    public void begin(long nextCycle, long now) {
        cycle = nextCycle;
        authStartedAt = -1L;
        mode = RuntimeSettings.faceAnimationMode();
        waitingForNativeTerminal = false;
        nativeTerminal = false;
        nativeFaceViewObserved = false;
        nativeFaceViewHidden = false;
        terminalReason = "NONE";
        localState = LOCAL_IDLE;
    }

    /** 认证开始后，组合模式进入等待原生中岛终态阶段。 */
    public void authStarted(long currentCycle, long now) {
        if (currentCycle != cycle) return;
        authStartedAt = now;
        waitingForNativeTerminal = false;
        nativeTerminal = false;
        nativeFaceViewObserved = false;
        nativeFaceViewHidden = false;
        terminalReason = FaceAnimationMode.usesMiddle(mode)
                ? "LOCAL_ANIMATION" : "SUPER_ONLY";
        localState = FaceAnimationMode.usesMiddle(mode)
                ? LOCAL_ENTRY : LOCAL_IDLE;
    }

    /** 观察原生 PromptIconState，非循环状态视为终态候选。 */
    public void promptIconState(
            boolean face,
            boolean shouldLoop,
            boolean showingError,
            int asset,
            long now) {
        if (!face || !waitingForNativeTerminal) return;
        if (!shouldLoop || showingError) {
            nativeTerminal = true;
            waitingForNativeTerminal = false;
            terminalReason = showingError ? "PROMPT_ERROR" : "PROMPT_NON_LOOP";
        }
    }

    /** Lottie 播放正常结束时释放等待；取消由后续 PromptIcon 状态决定。 */
    public void nativeLottieFinished(long now) {
        if (!waitingForNativeTerminal) return;
        nativeTerminal = true;
        if (!nativeFaceViewObserved || nativeFaceViewHidden) {
            waitingForNativeTerminal = false;
            terminalReason = "LOTTIE_END";
        } else {
            terminalReason = "LOTTIE_END_WAITING_FACE_VIEW";
        }
    }

    /** 原生 face_recognition 条目被插件正常移除时，作为终态兜底信号。 */
    public void nativeFaceIslandRemoved(long now) {
        if (!waitingForNativeTerminal) return;
        nativeTerminal = true;
        if (!nativeFaceViewObserved || nativeFaceViewHidden) {
            waitingForNativeTerminal = false;
            terminalReason = "NATIVE_ISLAND_REMOVED";
        } else {
            terminalReason = "NATIVE_ISLAND_REMOVED_WAITING_FACE_VIEW";
        }
    }

    /** 模块本地人脸中岛动画结束后释放组合模式门控。 */
    public void localFaceAnimationFinished(long now) {
        if (FaceAnimationMode.MIDDLE_ONLY.equals(mode)) {
            localState = LOCAL_IDLE;
            terminalReason = "MIDDLE_ONLY_FINISHED";
            return;
        }
        if (FaceAnimationMode.MIDDLE_PLUS_SUPER.equals(mode)) {
            localState = LOCAL_SUPER_HOLD;
            terminalReason = "EXISTING_SUPER_ISLAND_START";
            return;
        }
        if (!waitingForNativeTerminal) return;
        nativeTerminal = true;
        waitingForNativeTerminal = false;
        terminalReason = "LOCAL_FACE_ANIMATION_END";
    }

    /** 记录锁屏原生人脸视图的真实可见性，避免动画回调早于视图收起。 */
    public void nativeFaceViewVisibility(boolean visible, long now) {
        if (!FaceAnimationMode.usesMiddle(mode)) return;
        if (visible) {
            nativeFaceViewObserved = true;
            nativeFaceViewHidden = false;
            return;
        }
        if (!nativeFaceViewObserved) return;
        nativeFaceViewHidden = true;
        if (nativeTerminal && waitingForNativeTerminal) {
            waitingForNativeTerminal = false;
            terminalReason = "NATIVE_FACE_VIEW_HIDDEN";
        }
    }

    /** 认证失败、取消或熄屏时取消等待，避免旧周期影响下一轮。 */
    public void cancel(String reason) {
        waitingForNativeTerminal = false;
        nativeTerminal = false;
        nativeFaceViewObserved = false;
        nativeFaceViewHidden = false;
        terminalReason = reason == null ? "CANCEL" : reason;
        authStartedAt = -1L;
        localState = LOCAL_CLEANUP;
    }

    /** 认证周期结束后清除所有协调状态。 */
    public void end() {
        cycle = -1L;
        authStartedAt = -1L;
        mode = FaceAnimationMode.DEFAULT;
        waitingForNativeTerminal = false;
        nativeTerminal = false;
        nativeFaceViewObserved = false;
        nativeFaceViewHidden = false;
        terminalReason = "END";
        localState = LOCAL_IDLE;
    }

    /** 返回当前周期是否允许创建模块条目；超时后使用受控兼容回退。 */
    public boolean allowModuleDisplay(long currentCycle, long now) {
        if (!FaceAnimationMode.allowsSuper(mode)) return false;
        if (currentCycle != cycle || !waitingForNativeTerminal) return true;
        if (nativeTerminal && (!nativeFaceViewObserved || nativeFaceViewHidden)) {
            waitingForNativeTerminal = false;
            return true;
        }
        if (authStartedAt >= 0 && now - authStartedAt >= NATIVE_TERMINAL_WATCHDOG_MS) {
            waitingForNativeTerminal = false;
            finishNative("WATCHDOG");
            return true;
        }
        return nativeTerminal;
    }

    public String mode() {
        return mode;
    }

    public boolean hasCycle() {
        return cycle >= 0L;
    }

    public String terminalReason() {
        return terminalReason;
    }

    /** 记录模块本地人脸与超级岛的动画阶段。 */
    public void localEntryExpanded() {
        if (FaceAnimationMode.usesMiddle(mode)) localState = LOCAL_SCANNING;
    }

    public void localSuccess() {
        if (FaceAnimationMode.usesMiddle(mode)) localState = LOCAL_SUCCESS;
    }

    /** 明确失败与普通清理采用独立阶段。 */
    public void localFailure() {
        if (FaceAnimationMode.usesMiddle(mode)) localState = LOCAL_FAILURE;
    }

    /** 非人脸成功直接使用已有超级岛，不再等待人脸视觉终态。 */
    public void nonFaceSuccess(String source) {
        cancel(source + "_TAKEOVER");
        localState = FaceAnimationMode.MIDDLE_ONLY.equals(mode) ? LOCAL_SUCCESS : LOCAL_SUPER_HOLD;
    }

    public void localExitStarted() {
        if (FaceAnimationMode.usesMiddle(mode)) localState = LOCAL_EXIT;
    }

    public void localSuperStarted() {
        if (FaceAnimationMode.MIDDLE_PLUS_SUPER.equals(mode)) localState = LOCAL_SUPER_EXPANDING;
    }

    public void localSuperExpanded() {
        if (FaceAnimationMode.MIDDLE_PLUS_SUPER.equals(mode)) localState = LOCAL_SUPER_HOLD;
    }

    public int localState() {
        return localState;
    }

    /** 自有认证视觉显示时隐藏原生小圆形人脸提示，避免重复图案。 */
    public boolean shouldHideNativeFaceView() {
        return FaceAnimationMode.SUPER_ONLY.equals(mode)
                || FaceAnimationMode.usesMiddle(mode);
    }

    /** 记录旧插件条目的可见性门控；正式组合模式由本地方形窗口承载人脸视觉。 */
    public boolean shouldHideNativeFaceIsland() {
        return FaceAnimationMode.SUPER_ONLY.equals(mode) || FaceAnimationMode.MIDDLE_ONLY.equals(mode);
    }

    private void finishNative(String reason) {
        nativeTerminal = true;
        terminalReason = reason;
    }
}
