package com.android.systemui.faceisland;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import java.util.Arrays;

/** 在当前挖孔周围提供扫描恢复或失败重试入口，不登记任何岛条目。 */
final class FaceIslandHoleRetryWindow {
    private static final int WINDOW_TYPE = 2017;
    private WindowManager windows;
    private View view;
    private int[] bounds;
    private Runnable action;
    private Runnable swipeAction;
    private Runnable downAction;
    private Runnable downSwipeAction;
    private String ownedKey;
    private WindowManager.LayoutParams layoutParams;
    private int slipperyFlag;
    private FaceIslandHoleRetryGesture gesture;
    private boolean claimed;
    private String lastStatus = "";

    /** 资格或可靠位置缺失时撤下入口，其他系统岛优先接收操作。 */
    boolean update(Context context, boolean enabled, Runnable onAction) {
        return update(context, enabled, onAction, false);
    }

    /** 恢复与重试共用位置和轻点规则，仅根据当前动作更新无障碍说明。 */
    boolean update(Context context, boolean enabled, Runnable onAction, boolean restoreScanning) {
        return update(context, enabled, onAction, null, restoreScanning, null);
    }

    /** 锁屏入口显式声明横滑动作和自身条目标识。 */
    boolean update(Context context, boolean enabled, Runnable onAction, Runnable onSwipe,
                   boolean restoreScanning, String ownerKey) {
        if (!enabled || context == null || (onAction == null && onSwipe == null) || Build.VERSION.SDK_INT < 30) {
            clear();
            status("DISABLED");
            return false;
        }
        try {
            DisplayManager displays = context.getSystemService(DisplayManager.class);
            Display display = displays == null ? null : displays.getDisplay(Display.DEFAULT_DISPLAY);
            if (display == null || display.getState() != Display.STATE_ON) {
                clear();
                status("DISPLAY_UNAVAILABLE");
                return false;
            }
            String islandBlock = islandBlockReason(ownerKey);
            if (islandBlock != null) {
                clear();
                status(islandBlock);
                return false;
            }
            DisplayCutout cutout = display.getCutout();
            if (cutout == null) { clear(); status("NO_DISPLAY_CUTOUT"); return false; }
            DisplayMetrics metrics = new DisplayMetrics();
            display.getRealMetrics(metrics);
            int[] next = null;
            for (Rect rect : cutout.getBoundingRects()) {
                next = FaceIslandHoleTouchBounds.resolve(metrics.widthPixels, metrics.heightPixels,
                        rect.left, rect.top, rect.right, rect.bottom,
                        Math.round(40 * metrics.density), Math.round(6 * metrics.density));
                if (next != null) break;
            }
            if (next == null) { clear(); status("NO_SAFE_TOUCH_BOUNDS"); return false; }
            if (isActive() && Arrays.equals(bounds, next) && (swipeAction == null) == (onSwipe == null)
                    && java.util.Objects.equals(ownedKey, ownerKey)) {
                action = onAction;
                swipeAction = onSwipe;
                ownedKey = ownerKey;
                view.setContentDescription(description(onAction, onSwipe, restoreScanning));
                status("ACTIVE");
                return true;
            }
            clear();
            Context windowContext = context.createWindowContext(display, WINDOW_TYPE, null);
            windows = windowContext.getSystemService(WindowManager.class);
            if (windows == null) { status("WINDOW_MANAGER_UNAVAILABLE"); return false; }
            View nextView = new View(windowContext);
            gesture = new FaceIslandHoleRetryGesture(ViewConfiguration.get(windowContext).getScaledTouchSlop(),
                    ViewConfiguration.getLongPressTimeout(), onSwipe != null);
            nextView.setContentDescription(description(onAction, onSwipe, restoreScanning));
            nextView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            nextView.setOnClickListener(clicked -> {
                Runnable current = claimed ? downAction : action;
                if (current == null || !isActive()) return;
                String block = islandBlockReason(ownedKey);
                if (block == null) current.run();
                else { clear(); status(block); }
            });
            nextView.setOnTouchListener(this::touch);
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(next[2] - next[0], next[3] - next[1],
                    WINDOW_TYPE, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                    | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.LEFT;
            params.x = next[0];
            params.y = next[1];
            params.setFitInsetsTypes(0);
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            params.setTitle("FaceIslandHoleRetry");
            // 运行环境存在此标志时，滑出小区域可让系统继续接收手势；不猜测隐藏常量值。
            try { slipperyFlag = WindowManager.LayoutParams.class.getField("FLAG_SLIPPERY").getInt(null); }
            catch (ReflectiveOperationException ignored) { slipperyFlag = 0; }
            if (onSwipe == null) params.flags |= slipperyFlag;
            try {
                java.lang.reflect.Field flags = WindowManager.LayoutParams.class.getField("privateFlags");
                flags.setInt(params, flags.getInt(params) | 0x20000000);
            } catch (ReflectiveOperationException ignored) { }
            action = onAction;
            swipeAction = onSwipe;
            ownedKey = ownerKey;
            layoutParams = params;
            bounds = next;
            view = nextView;
            windows.addView(nextView, params);
            boolean attached = isActive();
            status(attached ? "ACTIVE" : "WAITING_FOR_ATTACH");
            return attached;
        } catch (Throwable error) {
            clear();
            status("UNAVAILABLE_" + error.getClass().getSimpleName());
            return false;
        }
    }

    private static String description(Runnable tap, Runnable swipe, boolean restoreScanning) {
        if (swipe == null) return restoreScanning ? "展开识别中岛" : "重新识别人脸";
        if (tap == null) return "左右滑动展开超级岛";
        return restoreScanning ? "展开识别动画" : "点击重新识别人脸，左右滑动展开超级岛";
    }

    boolean isActive() { return view != null && view.isAttachedToWindow(); }

    private void status(String value) {
        if (value.equals(lastStatus)) return;
        lastStatus = value;
        FaceIslandRuntimeTrace.nativeFaceBridge("HOLE_RETRY_WINDOW", null, null, null, "state=" + value);
    }

    /** 立即作废回调，不能在认证或来源失效后遗留透明点击区域。 */
    void clear() {
        action = null;
        swipeAction = null;
        downAction = null;
        downSwipeAction = null;
        ownedKey = null;
        layoutParams = null;
        slipperyFlag = 0;
        claimed = false;
        if (gesture != null) gesture.cancel();
        View old = view;
        view = null;
        bounds = null;
        if (old != null) {
            old.setOnTouchListener(null);
            old.setOnClickListener(null);
            try { windows.removeViewImmediate(old); }
            catch (RuntimeException ignored) { }
        }
        windows = null;
    }

    private boolean touch(View touched, MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            claimed = (action != null || swipeAction != null) && isActive();
            downAction = claimed ? action : null;
            downSwipeAction = claimed ? swipeAction : null;
        }
        if (!claimed || gesture == null) return false;
        if (event.getPointerCount() != 1) gesture.cancel();
        else switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                gesture.down(event.getX(), event.getY(), event.getEventTime());
                break;
            case MotionEvent.ACTION_MOVE:
                gesture.move(event.getX(), event.getY(), event.getEventTime(), touched.getWidth(), touched.getHeight());
                if (gesture.isVertical()) enableSlippery();
                break;
            case MotionEvent.ACTION_UP:
                int result = gesture.finish(event.getX(), event.getY(), event.getEventTime(), touched.getWidth(), touched.getHeight());
                if (result == FaceIslandHoleRetryGesture.TAP && downAction != null) touched.performClick();
                Runnable selected = result == FaceIslandHoleRetryGesture.SWIPE ? downSwipeAction : null;
                if (selected != null && isActive()) {
                    String block = islandBlockReason(ownedKey);
                    if (block == null) selected.run();
                    else { clear(); status(block); }
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                gesture.cancel();
                break;
            default:
                break;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            claimed = false;
            downAction = null;
            downSwipeAction = null;
            resetSlippery();
        }
        return true;
    }

    // 方向明确后请求系统接管；是否完成转交取决于系统输入分发实现。
    private void enableSlippery() {
        if (swipeAction == null || slipperyFlag == 0 || layoutParams == null
                || (layoutParams.flags & slipperyFlag) != 0) return;
        layoutParams.flags |= slipperyFlag;
        try { windows.updateViewLayout(view, layoutParams); } catch (RuntimeException ignored) { }
    }

    private void resetSlippery() {
        if (swipeAction == null || slipperyFlag == 0 || layoutParams == null
                || (layoutParams.flags & slipperyFlag) == 0) return;
        layoutParams.flags &= ~slipperyFlag;
        try { windows.updateViewLayout(view, layoutParams); } catch (RuntimeException ignored) { }
    }

    /** 空闲容器不占位；无法判断真实业务时保守拒绝并记录具体阶段。 */
    private static String islandBlockReason(String ownedKey) {
        Object content;
        try {
            content = FaceIslandController.get().retryPluginContent();
        } catch (Throwable error) {
            return islandError("CONTENT", error);
        }
        if (content == null) return null;
        try {
            try { content = FaceIslandReflect.call(content, "real"); }
            catch (NoSuchMethodException ignored) { }
        } catch (Throwable error) {
            return islandError("REAL", error);
        }
        if (content == null) return null;
        Object window;
        try {
            window = FaceIslandReflect.call(content, "getView");
        } catch (Throwable error) {
            return islandError("GET_VIEW", error);
        }
        if (window == null) return null;
        for (String method : new String[]{"getCurrentTempShowBigIslandState", "getCurrentBigIslandState"}) {
            Object current;
            try {
                current = FaceIslandReflect.call(window, method);
            } catch (Throwable error) {
                return islandError(method, error);
            }
            if (current == null) continue;
            if (!(current instanceof View)) return "ISLAND_CHECK_ERROR_" + method + "_UnexpectedType";
            View island = (View) current;
            if (!island.isShown() || island.getAlpha() <= 0.01f) continue;
            Object data;
            try {
                data = FaceIslandReflect.call(current, "getCurrentIslandData");
            } catch (Throwable error) {
                return islandError(method + "_DATA", error);
            }
            if (data != null && !FaceIslandController.isNativeFaceData(data)) {
                if (ownedKey == null || ownedKey.isEmpty()) return "ISLAND_OCCUPIED";
                Object key;
                try { key = FaceIslandReflect.call(data, "getKey"); }
                catch (Throwable error) { return islandError(method + "_KEY", error); }
                if (!ownedKey.equals(key)) return "ISLAND_OCCUPIED";
            }
        }
        return null;
    }

    private static String islandError(String stage, Throwable error) {
        return "ISLAND_CHECK_ERROR_" + stage + "_" + error.getClass().getSimpleName();
    }
}
