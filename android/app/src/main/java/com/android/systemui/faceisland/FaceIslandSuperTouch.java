package com.android.systemui.faceisland;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.function.BooleanSupplier;

/** 复用当前胶囊的触摸区域，左右滑动和轻点分别交给显隐与认证入口。 */
final class FaceIslandSuperTouch implements View.OnTouchListener {
    private final FaceIslandHorizontalSwipeGesture gesture;
    private final BooleanSupplier enabled;
    private final Runnable onSwipe;
    private boolean claimed;

    FaceIslandSuperTouch(View root, BooleanSupplier enabled, Runnable onSwipe) {
        this.enabled = enabled;
        this.onSwipe = onSwipe;
        int slop = ViewConfiguration.get(root.getContext()).getScaledTouchSlop();
        float density = root.getResources().getDisplayMetrics().density;
        gesture = new FaceIslandHorizontalSwipeGesture(Math.max(24 * density, slop * 2), slop);
    }

    @Override public boolean onTouch(View view, MotionEvent event) {
        int action = event.getActionMasked();
        boolean available = enabled.getAsBoolean();
        if (action == MotionEvent.ACTION_DOWN) claimed = available;
        if (!claimed) { gesture.cancel(); return false; }
        // 已接管的序列即使中途失效也消费到结束，避免抬起落入原生展开或点击重试。
        if (!available || event.getPointerCount() != 1) {
            gesture.cancel();
        } else switch (action) {
            case MotionEvent.ACTION_DOWN:
                gesture.down(event.getRawX(), event.getRawY());
                if (view.getParent() != null) view.getParent().requestDisallowInterceptTouchEvent(true);
                break;
            case MotionEvent.ACTION_MOVE:
                gesture.move(event.getRawX(), event.getRawY());
                break;
            case MotionEvent.ACTION_UP:
                FaceIslandHorizontalSwipeGesture.Result result = gesture.up(event.getRawX(), event.getRawY());
                if (result == FaceIslandHorizontalSwipeGesture.Result.SWIPE) onSwipe.run();
                else if (result == FaceIslandHorizontalSwipeGesture.Result.TAP) view.performClick();
                break;
            case MotionEvent.ACTION_CANCEL:
                gesture.cancel();
                break;
            default:
                break;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            claimed = false;
            if (view.getParent() != null) view.getParent().requestDisallowInterceptTouchEvent(false);
        }
        return true;
    }
}
