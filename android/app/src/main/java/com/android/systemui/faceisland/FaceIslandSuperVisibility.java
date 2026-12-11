package com.android.systemui.faceisland;

import android.animation.ValueAnimator;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewTreeObserver;
import java.util.function.Consumer;

import miui.systemui.dynamicisland.faceisland.FaceIslandExitGeometry;

/** 复用当前条目的原生收放动画，隐藏期间保留独立的原区域恢复手势。 */
final class FaceIslandSuperVisibility implements ViewTreeObserver.OnPreDrawListener {
    private final String islandKey;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Object data, animator;
    private View content;
    private View background;
    private Consumer<int[]> nativeHideFrame;
    private ViewTreeObserver observer;
    private FaceIslandSuperGestureWindow gestureWindow;
    private boolean targetHidden, inFlight;
    private long generation, startedAt, watchdogMs;
    private final Object initialToken = new Object();
    private long initialGeneration, initialStartedAt, initialFrameGeneration;
    private ViewTreeObserver initialObserver;
    private Runnable initialCommit;
    private int initialStableChecks;
    private final Object trackingToken = new Object();
    private Object trackedInitialData;
    private View trackedInitialView;
    private boolean initialSawAnimation;

    FaceIslandSuperVisibility() {
        this("face_island_unlock");
    }

    FaceIslandSuperVisibility(String islandKey) {
        this.islandKey = islandKey;
    }

    boolean update(Object windowController, Object expectedData, boolean hidden, Runnable onSwipe) {
        return update(windowController, expectedData, hidden, onSwipe, null);
    }

    /** 可将系统动画的实际边界提供给锁屏左侧布局，其他场景不参与。 */
    boolean update(Object windowController, Object expectedData, boolean hidden, Runnable onSwipe,
                   Consumer<int[]> onNativeHideFrame) {
        try {
            if (windowController == null || expectedData == null) { clear(); return !hidden; }
            if (!hidden && data == null) return true;
            if (data != expectedData || !ownsContent()) {
                clear();
                if (!hidden) return true;
                if (!bind(windowController, expectedData, onSwipe)) return false;
            }
            nativeHideFrame = onNativeHideFrame;
            if (targetHidden != hidden) animate(hidden);
            return true;
        } catch (Throwable error) {
            release();
            FaceIslandRuntimeTrace.nativeFaceBridge("SUPER_NATIVE_VISIBILITY_ERROR", null, null, null,
                    "error=" + error.getClass().getSimpleName());
            return false;
        }
    }

    /** 从登记时开始观察，避免结果末帧到来前错过原生动画。 */
    void trackInitial(Object windowController, Object expectedData) {
        main.removeCallbacksAndMessages(trackingToken);
        trackedInitialData = expectedData;
        trackedInitialView = null;
        initialSawAnimation = false;
        trackInitialAnimation(windowController, expectedData, SystemClock.uptimeMillis());
    }

    private void trackInitialAnimation(Object windowController, Object expectedData, long started) {
        if (trackedInitialData != expectedData || SystemClock.uptimeMillis() - started >= 3000L) return;
        try {
            Object window = FaceIslandReflect.call(windowController, "getView");
            Object found = window == null ? null : FaceIslandReflect.call(window, "getViewFromList", islandKey);
            if (found != null && currentData(found) != expectedData) found = FaceIslandReflect.call(found, "getRealView");
            if (found instanceof View && ((View) found).isAttachedToWindow() && currentData(found) == expectedData) {
                selectInitialView((View) found);
                Object delegate = FaceIslandReflect.call(found, "getAnimatorDelegate");
                if (Boolean.TRUE.equals(FaceIslandReflect.call(delegate, "isAnimating"))) initialSawAnimation = true;
            }
        } catch (Exception error) { FaceIslandErrorLog.probe("超级岛可见性同步失败", error); }
        main.postAtTime(() -> trackInitialAnimation(windowController, expectedData, started),
                trackingToken, SystemClock.uptimeMillis() + 16L);
    }

    /** 等待本条目首次展开稳定，并确认之后的画面已提交。 */
    void observeInitial(Object windowController, Object expectedData, Runnable onReady) {
        cancelInitial();
        long token = ++initialGeneration;
        initialStartedAt = SystemClock.uptimeMillis();
        pollInitial(windowController, expectedData, onReady, token);
    }

    private void pollInitial(Object windowController, Object expectedData, Runnable onReady, long token) {
        if (token != initialGeneration) return;
        long elapsed = SystemClock.uptimeMillis() - initialStartedAt;
        float scale = ValueAnimator.getDurationScale();
        long timeout = Math.round(3000 * (Float.isFinite(scale) ? Math.max(1, scale) : 1));
        if (elapsed >= timeout) {
            FaceIslandRuntimeTrace.nativeFaceBridge("SUPER_INITIAL_WAIT_TIMEOUT", null, null, null,
                    "elapsedMs=" + elapsed);
            cancelInitial();
            onReady.run();
            return;
        }
        try {
            Object window = FaceIslandReflect.call(windowController, "getView");
            Object found = window == null ? null : FaceIslandReflect.call(window, "getViewFromList", islandKey);
            if (found != null && currentData(found) != expectedData) found = FaceIslandReflect.call(found, "getRealView");
            if (found instanceof View && ((View) found).isAttachedToWindow() && currentData(found) == expectedData) {
                View view = (View) found;
                selectInitialView(view);
                Object delegate = FaceIslandReflect.call(found, "getAnimatorDelegate");
                boolean running = Boolean.TRUE.equals(FaceIslandReflect.call(delegate, "isAnimating"));
                if (running) initialSawAnimation = true;
                boolean animationObserved = initialSawAnimation || scale == 0f;
                if (animationObserved && !running && ++initialStableChecks >= 2 && initialCommit == null) {
                    initialObserver = view.getViewTreeObserver();
                    long frameGeneration = ++initialFrameGeneration;
                    initialCommit = () -> main.post(() -> {
                        if (token != initialGeneration || frameGeneration != initialFrameGeneration) return;
                        initialCommit = null;
                        initialObserver = null;
                        try {
                            Object currentWindow = FaceIslandReflect.call(windowController, "getView");
                            Object current = FaceIslandReflect.call(currentWindow, "getViewFromList", islandKey);
                            if (current != view) current = FaceIslandReflect.call(current, "getRealView");
                            if (current == view && view.isAttachedToWindow() && currentData(view) == expectedData
                                    && !Boolean.TRUE.equals(FaceIslandReflect.call(delegate, "isAnimating"))) {
                                cancelInitial();
                                onReady.run();
                                return;
                            }
                        } catch (Exception error) { FaceIslandErrorLog.probe("超级岛可见性同步失败", error); }
                        initialStableChecks = 0;
                    });
                    initialObserver.registerFrameCommitCallback(initialCommit);
                    view.invalidate();
                } else if (running) initialStableChecks = 0;
            } else initialStableChecks = 0;
        } catch (Exception error) {
            FaceIslandErrorLog.probe("超级岛初始动画探测失败", error);
            initialStableChecks = 0;
        }
        main.postAtTime(() -> pollInitial(windowController, expectedData, onReady, token),
                initialToken, SystemClock.uptimeMillis() + 16L);
    }

    private void selectInitialView(View view) {
        if (trackedInitialView == view) return;
        trackedInitialView = view;
        initialFrameGeneration++;
        if (initialObserver != null && initialObserver.isAlive() && initialCommit != null)
            initialObserver.unregisterFrameCommitCallback(initialCommit);
        initialObserver = null;
        initialCommit = null;
        initialSawAnimation = false;
        initialStableChecks = 0;
    }

    /** 结果切换只撤销本轮等待，同一条目继续使用已观察到的展开过程。 */
    void cancelInitialObservation() { cancelInitial(); }

    private void cancelInitial() {
        initialGeneration++;
        initialFrameGeneration++;
        main.removeCallbacksAndMessages(initialToken);
        if (initialObserver != null && initialObserver.isAlive() && initialCommit != null)
            initialObserver.unregisterFrameCommitCallback(initialCommit);
        initialObserver = null;
        initialCommit = null;
        initialStableChecks = 0;
    }

    /** 标记原生收回阶段，供锁屏布局跟随实际可见边缘。 */
    boolean isHiding() { return targetHidden && inFlight && ownsContent(); }

    /** 恢复动画开始时先留出空间，避免第一帧覆盖运营商。 */
    boolean isShowing() { return !targetHidden && inFlight && ownsContent(); }

    /** 隐藏画面仍由本条目持有，供锁屏左侧恢复判断使用。 */
    boolean isFullyHidden() { return targetHidden && !inFlight && ownsContent(); }

    private boolean bind(Object windowController, Object expectedData, Runnable onSwipe) throws Exception {
        Object window = FaceIslandReflect.call(windowController, "getView");
        if (window == null) return false;
        Object found = FaceIslandReflect.call(window, "getViewFromList", islandKey);
        if (found != null && currentData(found) != expectedData) found = FaceIslandReflect.call(found, "getRealView");
        if (!(found instanceof View) || currentData(found) != expectedData) return false;
        Object delegate = FaceIslandReflect.call(found, "getAnimatorDelegate");
        Object backdrop = FaceIslandReflect.call(found, "getBackgroundView");
        if (delegate == null || !(backdrop instanceof View) || backdrop == window) return false;
        View foundBackground = (View) backdrop;
        int[] bounds = drawableBounds(foundBackground);
        if (bounds.length != 4) return false;
        data = expectedData;
        content = (View) found;
        background = foundBackground;
        animator = delegate;
        // 锁屏由挖孔窗口负责恢复，其他场景可以继续使用原胶囊手势区。
        if (onSwipe != null) gestureWindow = FaceIslandSuperGestureWindow.show(background.getContext(), bounds, onSwipe);
        observer = content.getViewTreeObserver();
        observer.addOnPreDrawListener(this);
        return true;
    }

    private void animate(boolean hidden) throws Exception {
        main.removeCallbacksAndMessages(this);
        targetHidden = hidden;
        inFlight = true;
        startedAt = SystemClock.uptimeMillis();
        float scale = ValueAnimator.getDurationScale();
        watchdogMs = Math.round(3000 * (Float.isFinite(scale) ? Math.max(1, scale) : 1));
        long token = ++generation;
        String method = hidden ? "bigIslandToHiddenAnimation" : "hiddenToBigIslandAnimation";
        FaceIslandReflect.call(animator, method, content);
        FaceIslandRuntimeTrace.nativeFaceBridge("SUPER_NATIVE_VISIBILITY_START", null, null, null,
                "hidden=" + hidden + " method=" + method + " token=" + token);
        main.postAtTime(() -> checkAnimation(token), this, SystemClock.uptimeMillis() + 32L);
    }

    private void checkAnimation(long token) {
        if (token != generation) return;
        if (!ownsContent()) { clear(); return; }
        try {
            long elapsed = SystemClock.uptimeMillis() - startedAt;
            boolean running = Boolean.TRUE.equals(FaceIslandReflect.call(animator, "isAnimating"));
            if (running && elapsed < watchdogMs) {
                main.postAtTime(() -> checkAnimation(token), this, SystemClock.uptimeMillis() + 16L);
                return;
            }
            if (running) {
                cancelNativeAnimation();
                FaceIslandReflect.call(animator,
                        targetHidden ? "bigIslandToHiddenNoAnimation" : "bigIslandChangedNoAnimation", content);
            }
            inFlight = false;
            FaceIslandRuntimeTrace.nativeFaceBridge("SUPER_NATIVE_VISIBILITY_END", null, null, null,
                    "hidden=" + targetHidden + " elapsedMs=" + elapsed + " watchdog=" + running + " token=" + token);
            if (!targetHidden) clear();
        } catch (Throwable error) {
            release();
        }
    }

    @Override public boolean onPreDraw() {
        if (!ownsContent()) clear();
        else if (targetHidden && inFlight && nativeHideFrame != null && background != null) {
            try {
                int[] bounds = drawableBounds(background);
                if (bounds.length == 4) nativeHideFrame.accept(bounds);
            } catch (Exception ignored) {
                // 缺少可见边界时沿用收回完成后的恢复路径。
                nativeHideFrame = null;
            }
        }
        return true;
    }

    /** 系统接管且条目继续显示时恢复原生大岛姿态，再释放手势窗口。 */
    void release() {
        View oldContent = content;
        Object oldData = data, oldAnimator = animator;
        boolean owned = ownsContent();
        clear();
        if (owned && currentData(oldContent) == oldData) {
            try { FaceIslandReflect.call(oldAnimator, "bigIslandChangedNoAnimation", oldContent); }
            catch (Exception error) { FaceIslandErrorLog.probe("超级岛可见性同步失败", error); }
        }
    }

    /** 周期终结或条目移除时只取消自己的任务，不恢复已经作废的画面。 */
    void clear() {
        cancelInitial();
        main.removeCallbacksAndMessages(trackingToken);
        trackedInitialData = null;
        trackedInitialView = null;
        initialSawAnimation = false;
        generation++;
        main.removeCallbacksAndMessages(this);
        if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
        observer = null;
        if (inFlight && ownsContent()) {
            try { cancelNativeAnimation(); }
            catch (Exception error) { FaceIslandErrorLog.probe("超级岛可见性同步失败", error); }
        }
        if (gestureWindow != null) gestureWindow.dismiss();
        gestureWindow = null;
        data = animator = null;
        content = null;
        background = null;
        nativeHideFrame = null;
        targetHidden = inFlight = false;
    }

    private void cancelNativeAnimation() throws Exception {
        Object executor = FaceIslandReflect.call(animator, "getTransitionExecutor$miui_dynamicisland_release");
        FaceIslandReflect.call(executor, "cancel");
    }

    private boolean ownsContent() {
        return content != null && content.isAttachedToWindow() && currentData(content) == data;
    }

    private static Object currentData(Object view) {
        if (view == null) return null;
        try { return FaceIslandReflect.call(view, "getCurrentIslandData"); }
        catch (Exception error) { FaceIslandErrorLog.probe("读取超级岛当前数据失败", error); return null; }
    }

    private static int number(View view, String method) throws Exception {
        return ((Number) FaceIslandReflect.call(view, method)).intValue();
    }

    private static int[] drawableBounds(View background) throws Exception {
        int[] bounds = FaceIslandExitGeometry.drawableBounds(number(background, "getActualLeft"),
                number(background, "getActualTop"), number(background, "getActualWidth"),
                number(background, "getActualHeight"), number(background, "getStokeWidth"),
                background.getWidth(), background.getHeight());
        if (bounds.length != 4) return bounds;
        int[] location = new int[2];
        background.getLocationOnScreen(location);
        bounds[0] += location[0]; bounds[2] += location[0];
        bounds[1] += location[1]; bounds[3] += location[1];
        return bounds;
    }
}
