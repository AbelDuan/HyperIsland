package miui.systemui.dynamicisland.faceisland;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewTreeObserver;

import java.util.ArrayList;

/** 原条目先显示冻结画面，退出窗口首帧就绪后再隐藏原树，避免交接空帧。 */
final class FaceIslandExitHandoff implements ViewTreeObserver.OnPreDrawListener {
    private final ArrayList<Target> targets = new ArrayList<>();
    private final Object data;
    private final View background, content;
    private final long token, cycle;
    private final Drawable originalDrawable;
    private final Drawable transparent = new ColorDrawable(0);
    private final FrozenDrawable frozen;
    private Object overlay;
    private ViewTreeObserver observer;
    private boolean installed, committed;

    FaceIslandExitHandoff(View background, View content, Object data, long token, long cycle,
            FaceIslandExitCapture capture) throws Exception {
        this.data = data;
        this.background = background;
        this.content = content;
        this.token = token;
        this.cycle = cycle;
        if (!FaceIslandExitCapture.contains(background, content)
                || FaceIslandExitCapture.call(content, "getCurrentIslandData") != data) {
            throw new IllegalStateException("handoff_identity_mismatch");
        }
        originalDrawable = (Drawable) FaceIslandExitCapture.call(background, "getDrawable");
        frozen = new FrozenDrawable(capture);
        targets.add(new Target(background, content));
        targets.add(new Target(content, content));
        Object fake = FaceIslandExitCapture.optional(content, "getFakeView");
        if (fake instanceof View && FaceIslandExitCapture.optional(fake, "getCurrentIslandData") == data) {
            targets.add(new Target((View) fake, fake));
        }
    }

    void install() throws Exception {
        overlay = FaceIslandExitCapture.call(background, "getOverlay");
        FaceIslandExitCapture.call(overlay, "add", new Class<?>[]{Drawable.class}, frozen);
        installed = true;
        observer = background.getViewTreeObserver();
        if (observer.isAlive()) observer.addOnPreDrawListener(this);
        enforce();

    }

    /** 新窗口的首帧提交后，原条目才交出视觉控制。 */
    void commit() {
        committed = true;
        enforce();
        removeOverlay();

    }

    @Override public boolean onPreDraw() { enforce(); return true; }

    private void enforce() {
        if (!installed) return;
        if (FaceIslandExitCapture.optional(content, "getCurrentIslandData") != data) {
            // 新 data 接管此树时立即移走旧覆盖层，不再写它的样式和可见性。
            removeOverlay();
            restoreOwnedDrawable();
            return;
        }
        try {
            if (!committed) {
                FaceIslandExitCapture.call(background, "setDrawable", new Class<?>[]{Drawable.class}, transparent);
            }
            for (Target target : targets) {
                if (FaceIslandExitCapture.optional(target.owner, "getCurrentIslandData") != data) continue;
                int visibility = target.view == background && !committed ? target.visibility : View.INVISIBLE;
                if (target.view.getVisibility() != visibility) target.view.setVisibility(visibility);
            }
        } catch (Exception error) {

        }
    }

    void release(boolean rollback) {
        if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
        ViewTreeObserver live = background.getViewTreeObserver();
        if (live != observer && live.isAlive()) live.removeOnPreDrawListener(this);
        observer = null;
        if (installed && !rollback) {
            committed = true;
            enforce();
        }
        removeOverlay();
        restoreOwnedDrawable();
        if (rollback && installed) {
            for (Target target : targets) {
                if (FaceIslandExitCapture.optional(target.owner, "getCurrentIslandData") == data
                        && target.view.getVisibility() == View.INVISIBLE) target.view.setVisibility(target.visibility);
            }
        }
        // 正常结束时认证已关闭，不能因超时或取消而复活旧画面。
        installed = false;
        targets.clear();
    }

    private void restoreOwnedDrawable() {
        try {
            // 即使 data 已更换，也应撤销本退出代次写入的透明占位；新 data 自己的样式绝不覆盖。
            if (FaceIslandExitCapture.optional(background, "getDrawable") == transparent) {
                FaceIslandExitCapture.call(background, "setDrawable", new Class<?>[]{Drawable.class}, originalDrawable);
            }
        } catch (Exception error) {
            com.leon.superisland.module.RuntimeSettings.persistError("SuperIsland", "退场背景还原失败", error);
        }
    }

    private void removeOverlay() {
        if (overlay == null) return;
        try { FaceIslandExitCapture.call(overlay, "remove", new Class<?>[]{Drawable.class}, frozen); }
        catch (Exception error) {
            com.leon.superisland.module.RuntimeSettings.persistError("SuperIsland", "退场遮罩移除失败", error);
        }
        overlay = null;
    }

    private static final class Target {
        final View view;
        final Object owner;
        final int visibility;
        Target(View view, Object owner) {
            this.view = view;
            this.owner = owner;
            visibility = view.getVisibility();
        }
    }

    private static final class FrozenDrawable extends Drawable {
        final FaceIslandExitCapture capture;
        final FaceIslandExitPainter painter;
        int alpha = 255;
        FrozenDrawable(FaceIslandExitCapture capture) {
            this.capture = capture;
            painter = new FaceIslandExitPainter(capture);
            setBounds(capture.localRect);
        }
        @Override public void draw(Canvas canvas) {
            painter.drawFrozen(canvas, alpha);
        }
        @Override public void setAlpha(int alpha) { this.alpha = alpha; }
        @Override public void setColorFilter(ColorFilter filter) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
