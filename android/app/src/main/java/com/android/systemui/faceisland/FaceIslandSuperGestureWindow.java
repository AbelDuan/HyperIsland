package com.android.systemui.faceisland;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/** 原生胶囊隐藏后，只在原屏幕范围保留透明的左右滑动入口。 */
final class FaceIslandSuperGestureWindow {
    private static final int WINDOW_TYPE = 2009;
    private final WindowManager windows;
    private final View view;
    private boolean attached;

    private FaceIslandSuperGestureWindow(WindowManager windows, View view) {
        this.windows = windows;
        this.view = view;
    }

    static FaceIslandSuperGestureWindow show(Context context, int[] bounds, Runnable onSwipe) {
        if (Build.VERSION.SDK_INT >= 30) context = context.createWindowContext(WINDOW_TYPE, null);
        WindowManager windows = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (windows == null) throw new IllegalStateException("gesture_window_manager_missing");
        View view = new View(context);
        view.setOnTouchListener(new FaceIslandSuperTouch(view, () -> true, onSwipe));
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                bounds[2] - bounds[0], bounds[3] - bounds[1], WINDOW_TYPE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.x = bounds[0];
        params.y = bounds[1];
        if (Build.VERSION.SDK_INT >= 30) {
            params.setFitInsetsTypes(0);
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        }
        try {
            java.lang.reflect.Field flags = params.getClass().getField("privateFlags");
            flags.setInt(params, flags.getInt(params) | 0x20000000);
        } catch (ReflectiveOperationException ignored) { }
        params.setTitle("FaceIslandSuperGesture");
        FaceIslandSuperGestureWindow window = new FaceIslandSuperGestureWindow(windows, view);
        windows.addView(view, params);
        window.attached = true;
        return window;
    }

    void dismiss() {
        view.setOnTouchListener(null);
        if (!attached) return;
        attached = false;
        try { windows.removeViewImmediate(view); }
        catch (IllegalArgumentException ignored) { }
    }
}
