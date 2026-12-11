package com.android.systemui.faceisland;

import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Region;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.reflect.Field;

/** 仅让中岛当前圆角主体接收单指上滑，窗口空白及阴影区域继续交给锁屏。 */
final class FaceIslandMiddleTouch {
    private final View root, island;
    private final FaceIslandSwipeGesture gesture;
    private final Rect bounds = new Rect();
    private final RectF roundedBounds = new RectF();
    private final Path outline = new Path();
    private final Region clip = new Region();
    private ViewTreeObserver observer;
    private Object listener;
    private Method removeListener;
    private Method setTouchableInsets;
    private Field touchableRegion;
    private Runnable onSwipe;
    private float radius;

    FaceIslandMiddleTouch(View root, View island) {
        this.root = root;
        this.island = island;
        float density = root.getResources().getDisplayMetrics().density;
        gesture = new FaceIslandSwipeGesture(Math.max(24 * density,
                ViewConfiguration.get(root.getContext()).getScaledTouchSlop() * 2));
    }

    boolean enable(Runnable callback) {
        disable();
        try {
            Class<?> type = Class.forName("android.view.ViewTreeObserver$OnComputeInternalInsetsListener");
            Class<?> info = Class.forName("android.view.ViewTreeObserver$InternalInsetsInfo");
            setTouchableInsets = info.getMethod("setTouchableInsets", int.class);
            touchableRegion = info.getField("touchableRegion");
            observer = root.getViewTreeObserver();
            removeListener = ViewTreeObserver.class.getMethod("removeOnComputeInternalInsetsListener", type);
            listener = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
                if ("onComputeInternalInsets".equals(method.getName())) {
                    try { updateRegion(args[0]); }
                    catch (Throwable error) {
                        FaceIslandRuntimeTrace.nativeFaceBridge("MIDDLE_TOUCH_REGION_ERROR", null, root, null,
                                "error=" + error.getClass().getSimpleName());
                    }
                    return null;
                }
                if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                if ("equals".equals(method.getName())) return args != null && args.length == 1 && args[0] == proxy;
                if ("toString".equals(method.getName())) return "FaceIslandMiddleTouch";
                return null;
            });
            ViewTreeObserver.class.getMethod("addOnComputeInternalInsetsListener", type).invoke(observer, listener);
            onSwipe = callback;
            root.setClickable(true);
            root.setOnTouchListener((view, event) -> handleTouch(event));
            root.requestLayout();
            return true;
        } catch (Throwable error) {
            FaceIslandRuntimeTrace.nativeFaceBridge("MIDDLE_TOUCH_UNAVAILABLE", null, root, null,
                    "error=" + error.getClass().getSimpleName());
            disable();
            return false;
        }
    }

    void setRadius(float value) { radius = value; }

    void disable() {
        onSwipe = null;
        gesture.cancel();
        root.setOnTouchListener(null);
        root.setClickable(false);
        if (observer != null && observer.isAlive() && listener != null && removeListener != null) {
            try { removeListener.invoke(observer, listener); }
            catch (Throwable error) { FaceIslandErrorLog.error("触摸监听注销失败", error); }
        }
        observer = null;
        listener = null;
        removeListener = null;
    }

    private boolean handleTouch(MotionEvent event) {
        if (onSwipe == null) return false;
        if (event.getPointerCount() != 1) {
            gesture.cancel();
            return true;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                gesture.down(event.getX(), event.getY());
                break;
            case MotionEvent.ACTION_UP:
                if (gesture.up(event.getX(), event.getY())) {
                    Runnable callback = onSwipe;
                    if (callback != null) callback.run();
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                gesture.cancel();
                break;
            default:
                break;
        }
        return true;
    }

    private void updateRegion(Object info) throws Exception {
        setTouchableInsets.invoke(info, 3);
        Region region = (Region) touchableRegion.get(info);
        region.setEmpty();
        if (onSwipe == null || !island.isShown()) return;
        island.getHitRect(bounds);
        roundedBounds.set(bounds);
        outline.reset();
        outline.addRoundRect(roundedBounds, radius, radius, Path.Direction.CW);
        clip.set(bounds);
        region.setPath(outline, clip);
    }
}
