package com.android.systemui.faceisland;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/** 共享画面最上层的固定挖孔及预览内手势入口。 */
final class FaceIslandSettingsPreviewCutoutView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float left, top, right, bottom, touchMargin, gestureSlop;
    private float targetLeft, targetTop, targetRight, targetBottom;
    private float drawTop, drawBottom;
    private FaceIslandHoleRetryGesture gesture;
    private boolean valid, tracking, fallback, illustrativeCircle;
    private long activeDownTime, lastEventTime;
    private Runnable tap, swipe;
    FaceIslandSettingsPreviewCutoutView(Context context, Bundle data, int width) {
        super(context); configure(data, width);
    }
    void configure(Bundle data, int width) {
        int screenWidth = data.getInt("screenWidth", 0);
        float scale = width / (float) (screenWidth > 0 ? screenWidth : getResources().getDisplayMetrics().widthPixels);
        touchMargin = 24f * getResources().getDisplayMetrics().density * scale;
        gestureSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop() * scale;
        float[] bounds = rawBounds(data, width, getResources().getDisplayMetrics().density, getResources().getDisplayMetrics().widthPixels);
        left = bounds[0]; top = bounds[1]; right = bounds[2]; bottom = bounds[3];
        fallback = !hasValidCutout(data);
        illustrativeCircle = !fallback && data.getInt("cutoutTop") == 0 && bottom - top > right - left;
        valid = true;
        float[] drawing = drawingBounds(getContext(), data, width);
        drawTop = drawing[1]; drawBottom = drawing[3];
        useCutoutTarget();
        invalidate();
    }
    private static boolean hasValidCutout(Bundle data) {
        return data.getBoolean("hasCutout", false)
                && data.getInt("cutoutRight") > data.getInt("cutoutLeft")
                && data.getInt("cutoutBottom") > data.getInt("cutoutTop");
    }
    private static float[] rawBounds(Bundle data, int width, float density, int displayWidth) {
        int screenWidth = data.getInt("screenWidth", 0);
        float scale = width / (float) (screenWidth > 0 ? screenWidth :
                displayWidth);
        if (hasValidCutout(data)) return new float[] { data.getInt("cutoutLeft") * scale,
                data.getInt("cutoutTop") * scale, data.getInt("cutoutRight") * scale,
                data.getInt("cutoutBottom") * scale };
        float size = 20f * density * scale;
        float left = (width - size) / 2f;
        float center = data.getInt("cameraCenterY", 0) > 0 ? data.getInt("cameraCenterY") * scale : 22f * density * scale;
        float top = Math.max(0f, center - size / 2f);
        return new float[] { left, top, left + size, top + size };
    }
    /** 返回实际绘制边界，与独立触摸范围分开计算。 */
    static float[] drawingBounds(Context context, Bundle data, int width) {
        float[] bounds = rawBounds(data, width, context.getResources().getDisplayMetrics().density, context.getResources().getDisplayMetrics().widthPixels);
        if (hasValidCutout(data) && data.getInt("cutoutTop") == 0
                && bounds[3] - bounds[1] > bounds[2] - bounds[0]) {
            float center = (bounds[1] + bounds[3]) / 2f;
            float radius = (bounds[2] - bounds[0]) / 2f;
            bounds[1] = center - radius; bounds[3] = center + radius;
        }
        return bounds;
    }
    /** 切换交互范围，不改变挖孔的绘制几何。 */
    void useCutoutTarget() { setTouchTarget(left - touchMargin, top - touchMargin, right + touchMargin, bottom + touchMargin); }
    void setTouchTarget(float targetLeft, float targetTop, float targetRight, float targetBottom) {
        if (this.targetLeft != targetLeft || this.targetTop != targetTop
                || this.targetRight != targetRight || this.targetBottom != targetBottom) {
            if (gesture != null) gesture.cancel();
            tracking = false;
        }
        this.targetLeft = targetLeft;
        this.targetTop = targetTop;
        this.targetRight = targetRight;
        this.targetBottom = targetBottom;
    }
    void cancelTracking() {
        if (gesture != null) gesture.cancel();
        tracking = false;
    }
    void setActions(Runnable tap, Runnable swipe) {
        cancelTracking();
        this.tap = tap;
        this.swipe = swipe;
    }
    boolean isFallback() { return fallback || illustrativeCircle; }
    float centerX() { return (left + right) / 2f; }
    float centerY() { return (top + bottom) / 2f; }
    @Override protected void onDraw(Canvas canvas) {
        if (!valid) return;
        paint.setColor(Color.BLACK);
        canvas.drawRoundRect(left, drawTop, right, drawBottom,
                (drawBottom-drawTop)/2f, (drawBottom-drawTop)/2f, paint);
    }
    boolean touchEnabled() { return valid && (tap != null || swipe != null); }
    float touchLeft() { return targetLeft; }
    float touchTop() { return targetTop; }
    float touchRight() { return targetRight; }
    float touchBottom() { return targetBottom; }

    /** 只接收通过会话校验的应用侧输入，嵌入视图自身不处理触摸。 */
    boolean forwardTouch(int eventAction, float x, float y, int pointers, long downTime, long eventTime) {
        if (!touchEnabled() || !Float.isFinite(x) || !Float.isFinite(y) || downTime < 0 || eventTime < downTime) {
            if (gesture != null) gesture.cancel(); tracking = false; return false;
        }
        if (pointers != 1 && eventAction != MotionEvent.ACTION_CANCEL) {
            if (gesture != null) gesture.cancel(); tracking = false; return false;
        }
        switch (eventAction) {
            case MotionEvent.ACTION_DOWN:
                tracking = x >= targetLeft && x <= targetRight && y >= targetTop && y <= targetBottom;
                if (tracking) {
                    activeDownTime = downTime; lastEventTime = eventTime;
                    gesture = new FaceIslandHoleRetryGesture(gestureSlop,
                            ViewConfiguration.getLongPressTimeout(), swipe != null);
                    gesture.down(x, y, eventTime);
                }
                return tracking;
            case MotionEvent.ACTION_MOVE:
                if (downTime != activeDownTime || eventTime < lastEventTime) { if (gesture != null) gesture.cancel(); tracking = false; return false; }
                lastEventTime = eventTime;
                if (tracking && gesture != null) gesture.move(x, y, eventTime, getWidth(), getHeight());
                return tracking;
            case MotionEvent.ACTION_UP:
                if (!tracking || gesture == null || downTime != activeDownTime || eventTime < lastEventTime) {
                    if (gesture != null) gesture.cancel(); tracking = false; return false;
                }
                tracking = false;
                int action = gesture.finish(x, y, eventTime, getWidth(), getHeight());
                if (action == FaceIslandHoleRetryGesture.TAP && tap != null) tap.run();
                else if (action == FaceIslandHoleRetryGesture.SWIPE && swipe != null) swipe.run();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                if (gesture != null) gesture.cancel();
                tracking = false;
                return true;
            default:
                if (gesture != null) gesture.cancel(); tracking = false; return false;
        }
    }
}
