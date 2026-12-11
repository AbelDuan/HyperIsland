package miui.systemui.dynamicisland.faceisland;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/** 协调本条目的冻结画面、独立收缩窗口及有界回收，不延长认证生命周期。 */
public final class FaceIslandExitBridge {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Session current;

    private FaceIslandExitBridge() { }

    /** 主显示屏仍为 ON 时捕获当前条目，成功创建退出窗口后接管原画面。 */
    public static boolean begin(Context context, Object windowController, Object expectedData,
            long token, long durationMs) {
        if (Looper.myLooper() != Looper.getMainLooper()) {

            return false;
        }
        Session candidate = null;
        Bitmap unowned = null;
        try {
            if (context == null || windowController == null || expectedData == null) return false;
            Object manager = context.getSystemService("display");
            Object display = manager == null ? null : FaceIslandExitCapture.call(manager, "getDisplay",
                    new Class<?>[]{int.class}, 0);
            if (displayState(display) != 2) {

                return false;
            }
            Object window = FaceIslandExitCapture.call(windowController, "getView");
            Object key = FaceIslandExitCapture.call(expectedData, "getKey");
            Object found = FaceIslandExitCapture.call(window, "getViewFromList",
                    new Class<?>[]{String.class}, String.valueOf(key));
            if (found == null) return false;
            Object content = found;
            if (FaceIslandExitCapture.optional(content, "getCurrentIslandData") != expectedData) {
                content = FaceIslandExitCapture.optional(content, "getRealView");
            }
            if (!(content instanceof View)
                    || FaceIslandExitCapture.optional(content, "getCurrentIslandData") != expectedData) {

                return false;
            }
            Object background = FaceIslandExitCapture.call(content, "getBackgroundView");
            Object big = FaceIslandExitCapture.call(content, "getBigIslandView");
            if (!(background instanceof View) || !(big instanceof View) || background == window) return false;
            FaceIslandExitCapture capture = FaceIslandExitCapture.take((View) background, (View) content, (View) big);
            unowned = capture.bitmap;
            Object extras = FaceIslandExitCapture.optional(expectedData, "getExtras");
            long cycle = extras instanceof Bundle ? ((Bundle) extras).getLong("face_island_cycle", -1L) : -1L;
            WindowManager windows = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (windows == null) throw new IllegalStateException("window_manager_missing");
            ExitView view = new ExitView(context, capture);
            FaceIslandExitHandoff handoff = new FaceIslandExitHandoff((View) background, (View) content,
                    expectedData, token, cycle, capture);
            candidate = new Session(token, cycle, display, windows, view, handoff,
                    Math.max(1L, Math.min(300L, durationMs > 0L ? durationMs : 250L)));
            unowned = null;
            final Session session = candidate;
            view.firstDraw = () -> { if (!session.commitRegistered) firstDraw(session); };
            view.hardwareDraw = () -> registerFrameCommit(session);
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    capture.screenRect.width(), capture.screenRect.height(), 2017,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    android.graphics.PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.LEFT;
            params.x = capture.screenRect.left;
            params.y = capture.screenRect.top;
            configureScreenCoordinates(params);
            params.setTitle("FaceIslandExit");
            windows.addView(view, params);
            Session previous = current;
            current = session;
            if (previous != null) finish(previous, "REPLACED", !previous.firstFrameReady);
            handoff.install();

            session.deadline = () -> {
                if (current == session) finish(session, "WATCHDOG", !session.firstFrameReady);
            };
            // 独立于 Animator 的墙钟兜底，首帧未到或系统停止发帧也能回收。
            MAIN.postDelayed(session.deadline, session.durationMs + 150L);
            return true;
        } catch (Throwable error) {
            if (candidate != null) finish(candidate, "BEGIN_ERROR", true);

            return false;
        } finally {
            if (unowned != null && !unowned.isRecycled()) unowned.recycle();
        }
    }

    /** 只有真实 onDraw 收到硬件画布后才登记提交回调，避免 addView 时误判。 */
    private static void registerFrameCommit(final Session session) {
        if (current != session || session.finished || session.commitRegistered) return;
        session.hardwareDraw = true;
        session.frameCommit = () -> MAIN.post(() -> {
            if (current != session || session.finished || session.firstDrawStarted) return;
            Runnable fallback = session.frameReadyFallback;
            if (fallback != null) {
                MAIN.removeCallbacks(fallback);
                session.frameReadyFallback = null;
            }
            firstDraw(session);
        });
        try {
            FaceIslandExitCapture.call(session.view.getViewTreeObserver(), "registerFrameCommitCallback",
                    new Class<?>[]{Runnable.class}, session.frameCommit);
            session.commitRegistered = true;

            // 某些真实 SystemUI 窗口能绘制硬件帧，但不会返回提交回调；不能让退出动画停在 0 进度。
            scheduleHardwareFallback(session, 48L);
        } catch (Throwable error) {

            scheduleHardwareFallback(session, 0L);
        }
    }

    /** 硬件提交回调缺失时的短延迟首帧兜底；与真实回调只能有一个生效。 */
    private static void scheduleHardwareFallback(final Session session, long delayMs) {
        if (current != session || session.finished || session.firstDrawStarted) return;
        Runnable fallback = () -> {
            session.frameReadyFallback = null;
            if (current != session || session.finished || session.firstDrawStarted) return;
            session.fallbackUsed = true;

            firstDraw(session);
        };
        session.frameReadyFallback = fallback;
        MAIN.postDelayed(fallback, Math.max(0L, delayMs));
    }

    /** 仅取消相同退出代次；旧亮屏或定时回调不会移除新窗口。 */
    public static void cancel(long token) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(() -> cancel(token));
            return;
        }
        if (token < 0L) {

            return;
        }
        Session session = current;
        if (session != null && session.token == token) finish(session, "HOST_CANCEL", !session.firstFrameReady);
    }

    /** 原条目的逻辑立即结束，仅把实际摘除排到首帧接管后；取消和超时也保证执行一次。 */
    public static boolean removeSourceWhenReady(long token, Runnable removal) {
        Session session = current;
        if (Looper.myLooper() != Looper.getMainLooper() || session == null || session.token != token
                || session.sourceRemoval != null || removal == null) return false;
        session.sourceRemoval = removal;
        if (session.animationAt >= 0) removeSource(session);
        return true;
    }

    private static boolean removeSource(Session session) {
        Runnable removal = session.sourceRemoval;
        session.sourceRemoval = null;
        if (removal == null) return false;
        try {
            removal.run();
            session.sourceRemovalDispatched = true;

            return true;
        } catch (Throwable error) {

            return false;
        }
    }

    private static void firstDraw(final Session session) {
        if (current != session || session.finished || session.firstDrawStarted) return;
        session.firstDrawStarted = true;
        Runnable fallback = session.frameReadyFallback;
        if (fallback != null) {
            MAIN.removeCallbacks(fallback);
            session.frameReadyFallback = null;
        }
        int state = displayState(session.display);

        session.firstFrameReady = true;
        if (state != 2) {
            finish(session, "DISPLAY_STATE_" + state, true);
            return;
        }
        session.handoff.commit();
        session.animationAt = SystemClock.uptimeMillis();
        removeSource(session);
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        session.animator = animator;
        animator.setDuration(session.durationMs);
        animator.addUpdateListener(animation -> {
            if (current != session) return;
            int currentState = displayState(session.display);
            if (currentState != 2) {
                finish(session, "DISPLAY_STATE_" + currentState, false);
                return;
            }
            session.view.setProgress((Float) animation.getAnimatedValue());
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (current == session) finish(session, "COMPLETE", false);
            }
        });
        animator.start();
    }

    private static void finish(Session session, String reason, boolean rollback) {
        if (session.finished) return;
        session.finished = true;
        if (current == session) current = null;
        if (session.deadline != null) MAIN.removeCallbacks(session.deadline);
        if (session.frameReadyFallback != null) {
            MAIN.removeCallbacks(session.frameReadyFallback);
            session.frameReadyFallback = null;
        }
        session.view.firstDraw = null;
        if (session.commitRegistered) {
            try { FaceIslandExitCapture.call(session.view.getViewTreeObserver(), "unregisterFrameCommitCallback",
                    new Class<?>[]{Runnable.class}, session.frameCommit); }
            catch (Exception error) {
                com.leon.superisland.module.RuntimeSettings.persistError("SuperIsland", "退场动画取消注册失败", error);
            }
        }
        if (session.animator != null) {
            session.animator.removeAllUpdateListeners();
            session.animator.removeAllListeners();
            if (session.animator.isStarted()) session.animator.cancel();
            session.animator = null;
        }
        session.handoff.release(rollback);
        boolean sourceRemovalPending = session.sourceRemoval != null;
        // 首帧失败时宿主 Renderer 已经被 retire；必须继续执行原条目移除，否则只会留下黑色外壳。
        boolean sourceRemovalDispatched = removeSource(session);
        if (rollback) {

        }
        try {
            if (session.view.getParent() != null) session.windows.removeViewImmediate(session.view);
        } catch (Throwable error) {
            com.leon.superisland.module.RuntimeSettings.persistError("SuperIsland", "退场视图移除失败", error);
        }
        float progress = session.view.progress;
        session.view.release();
        long now = SystemClock.uptimeMillis();

    }

    private static int displayState(Object display) {
        Object value = FaceIslandExitCapture.optional(display, "getState");
        return value instanceof Number ? ((Number) value).intValue() : -1;
    }

    private static void configureScreenCoordinates(WindowManager.LayoutParams params) throws Exception {
        WindowManager.LayoutParams.class.getField("layoutInDisplayCutoutMode").setInt(params, 3);
        FaceIslandExitCapture.call(params, "setFitInsetsTypes", new Class<?>[]{int.class}, 0);
    }

    private static final class Session {
        final long token, cycle, durationMs;
        final long createdAt = SystemClock.uptimeMillis();
        final Object display;
        final WindowManager windows;
        final ExitView view;
        final FaceIslandExitHandoff handoff;
        long animationAt = -1L;
        boolean finished, commitRegistered, hardwareDraw, firstDrawStarted, firstFrameReady, fallbackUsed,
                sourceRemovalDispatched;
        Runnable deadline, frameCommit, frameReadyFallback, sourceRemoval;
        ValueAnimator animator;

        Session(long token, long cycle, Object display, WindowManager windows,
                ExitView view, FaceIslandExitHandoff handoff, long durationMs) {
            this.token = token;
            this.cycle = cycle;
            this.display = display;
            this.windows = windows;
            this.view = view;
            this.handoff = handoff;
            this.durationMs = durationMs;
        }
    }

    /** 从当前冻结画面向中心收圆，再淡出，图标本身不缩放。 */
    private static final class ExitView extends View {
        private final FaceIslandExitPainter painter;
        private float progress;
        private final float sourceAlpha;
        private Runnable firstDraw;
        private Runnable hardwareDraw;

        ExitView(Context context, FaceIslandExitCapture capture) {
            super(context);
            painter = new FaceIslandExitPainter(capture);
            sourceAlpha = capture.alpha;
            setFocusable(false);
            setClickable(false);
            setLongClickable(false);
            setBackgroundColor(Color.TRANSPARENT);
        }

        void setProgress(float value) {
            progress = Math.max(0f, Math.min(1f, value));
            invalidate();
        }

        void release() {
            // 渲染线程可能仍引用上一帧，只解除持有引用，不主动 recycle 已提交位图。
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int alpha = Math.round(255f * sourceAlpha
                    * (1f - Math.max(0f, (progress - 0.72f) / 0.28f)));
            painter.drawWindow(canvas, progress, alpha);
            if (canvas.isHardwareAccelerated()) {
                Runnable callback = hardwareDraw;
                if (callback != null) {
                    hardwareDraw = null;
                    callback.run();
                }
            } else {
                Runnable callback = firstDraw;
                if (callback != null) {
                    firstDraw = null;
                    MAIN.post(callback);
                }
            }
        }
    }
}
