package com.android.systemui.faceisland;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.os.Bundle;
import android.widget.FrameLayout;
import android.widget.ImageView;
import java.util.function.Consumer;

/** 承载壁纸与预览前景，连续调节尺寸时复用当前场景。 */
final class FaceIslandSettingsPreviewContent extends FrameLayout {
    private final Context previewContext;
    private final int width;
    private final int height;
    private final ImageView backdrop;
    private final FaceIslandSettingsPreviewCutoutView cutout;
    private final FaceIslandSettingsPreviewGestureHintView hint;
    interface PhaseCallback { void accept(long revision, String phase, String label); }
    private PhaseCallback phaseCallback;
    private long sceneRevision;
    private FaceIslandSettingsPreviewScene scene;
    private long sceneGeneration;
    private Consumer<String> statusCallback;
    private boolean disposed;
    private boolean lastResultFailure;

    FaceIslandSettingsPreviewContent(Context context, Bundle data, int width, int height,
            long revision, Consumer<String> status) throws Exception {
        super(context);
        previewContext = context;
        this.width = width;
        this.height = height;
        byte[] bytes = data.getByteArray("wallpaper");
        if (bytes == null || bytes.length > 500_000) throw new IllegalArgumentException("壁纸数据不可用");
        Bitmap wallpaper = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (wallpaper == null) throw new IllegalArgumentException("壁纸解码失败");
        backdrop = new ImageView(context);
        backdrop.setImageBitmap(wallpaper);
        if ("middle_size".equals(data.getString("focus"))) {
            // 尺寸面板展示屏幕顶部视域，壁纸沿宽度等比绘制。
            Matrix transform = new Matrix();
            float scale = width / (float) wallpaper.getWidth();
            transform.setScale(scale, scale);
            backdrop.setScaleType(ImageView.ScaleType.MATRIX);
            backdrop.setImageMatrix(transform);
        } else {
            backdrop.setScaleType(ImageView.ScaleType.FIT_XY);
        }
        addView(backdrop, new LayoutParams(width, height));
        update(data, revision, status);
        hint = new FaceIslandSettingsPreviewGestureHintView(context, data.getBoolean("reduceMotion"));
        hint.setElevation(999f);
        addView(hint, new LayoutParams(width, height));
        cutout = new FaceIslandSettingsPreviewCutoutView(context, data, width);
        cutout.setElevation(1000f);
        addView(cutout, new LayoutParams(width, height));
        configureActions(data);
    }

    /** 更新当前尺寸或完整替换前景，成功后绑定本次请求的状态回调。 */
    void update(Bundle data, long nextRevision, Consumer<String> status) throws Exception {
        if (disposed) throw new IllegalStateException("预览已结束");
        if (scene != null && scene.canUpdateMiddleSize(data)) {
            scene.updateMiddleSize(data.getInt("middleScalePercent", 100));
            if (cutout != null) cutout.cancelTracking();
            statusCallback = status;
            sceneRevision = nextRevision;
            scene.publishStatus();
            return;
        }
        long nextGeneration = sceneGeneration + 1;
        FaceIslandSettingsPreviewScene next = new FaceIslandSettingsPreviewScene(
                previewContext, data, width, height,
                text -> {
                    if (!disposed && sceneGeneration == nextGeneration && statusCallback != null) {
                        statusCallback.accept(text + (cutout != null && cutout.isFallback() ? " · 示意挖孔" : ""));
                    }
                });
        try {
            addView(next, 1, new LayoutParams(width, height));
        } catch (RuntimeException | Error error) {
            next.dispose();
            throw error;
        }
        FaceIslandSettingsPreviewScene previous = scene;
        scene = next;
        sceneGeneration = nextGeneration;
        sceneRevision = nextRevision;
        lastResultFailure = false;
        next.setPhaseCallback((phase, label) -> {
            if (!disposed && sceneGeneration == nextGeneration) {
                if (hint != null) {
                    if ("failure".equals(phase)) lastResultFailure = true;
                    else if ("success".equals(phase)) lastResultFailure = false;
                    boolean allowsSwipe = !"middle_only".equals(data.getString("mode"));
                    boolean canTap = "waiting_retry".equals(phase) || "failure_wait".equals(phase)
                            || ("manual_open".equals(phase) && lastResultFailure);
                    boolean canSwipe = allowsSwipe && ("waiting_retry".equals(phase)
                            || "collapsed".equals(phase) || "manual_open".equals(phase));
                    boolean superTarget = allowsSwipe && ("failure_wait".equals(phase)
                            || "manual_open".equals(phase));
                    float hintX = cutout.centerX(), hintY = cutout.centerY();
                    if (superTarget) {
                        float[] bounds = new float[4];
                        next.getSuperTouchBounds(bounds);
                        if (bounds[2] > bounds[0] && bounds[3] > bounds[1]) {
                            cutout.setTouchTarget(bounds[0], bounds[1], bounds[2], bounds[3]);
                            hintX = (bounds[0] + bounds[2]) / 2f;
                            hintY = bounds[3] + 12f * getResources().getDisplayMetrics().density;
                        } else {
                            superTarget = false;
                            cutout.useCutoutTarget();
                        }
                    } else cutout.useCutoutTarget();
                    if (canTap || canSwipe) {
                        hint.show(hintX, hintY, canTap, canSwipe, superTarget,
                                "manual_open".equals(phase));
                    } else hint.hide();
                    setTouchActions(canTap, canSwipe);
                    if ("failure_wait".equals(phase)) {
                        label = superTarget ? "点击超级岛重新识别" : "点击挖孔重新识别";
                    } else if ("manual_open".equals(phase)) {
                        label = canTap ? "点击超级岛重试或横滑收起" : "左右滑动收起";
                    }
                }
                if (phaseCallback != null) phaseCallback.accept(sceneRevision, phase, label);
            }
        });
        statusCallback = status;
        if (cutout != null) { cutout.configure(data, width); configureActions(data); }
        if (previous != null) {
            previous.dispose();
            removeView(previous);
        }
    }

    private void configureActions(Bundle data) { setTouchActions(false, false); }

    private void setTouchActions(boolean canTap, boolean canSwipe) {
        cutout.setActions(canTap ? () -> { if (scene != null) scene.previewTap(); } : null,
                canSwipe ? () -> { if (scene != null) scene.previewSwipe(); } : null);
    }

    /** 返回当前已应用修订对应的热区，过期修订不接受输入。 */
    void putTouchState(Bundle out, long revision) {
        boolean enabled = !disposed && sceneRevision == revision && cutout.touchEnabled();
        out.putBoolean("touchEnabled", enabled);
        if (enabled) {
            out.putFloat("touchLeft", cutout.touchLeft()); out.putFloat("touchTop", cutout.touchTop());
            out.putFloat("touchRight", cutout.touchRight()); out.putFloat("touchBottom", cutout.touchBottom());
        }
    }

    void forwardTouch(Bundle data, long revision) {
        if (disposed || sceneRevision != revision) return;
        cutout.forwardTouch(data.getInt("touchAction", -1), data.getFloat("touchX", Float.NaN),
                data.getFloat("touchY", Float.NaN), data.getInt("touchPointerCount", 0),
                data.getLong("touchDownTime", -1L), data.getLong("touchEventTime", -1L));
    }

    void setPhaseCallback(PhaseCallback callback) { phaseCallback = callback; }

    void dispose() {
        if (disposed) return;
        disposed = true;
        if (scene != null) scene.dispose();
        scene = null;
        statusCallback = null;
        phaseCallback = null;
        cutout.setActions(null, null);
        hint.hide();
        // 由渲染线程自然释放位图，避免回收仍被使用的画面。
        backdrop.setImageDrawable(null);
    }
}
