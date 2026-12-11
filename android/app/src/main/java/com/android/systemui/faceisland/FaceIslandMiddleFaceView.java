package com.android.systemui.faceisland;

import android.content.Context;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.view.View;

/** 在中岛内容图层中播放独立的笑脸时间线，并向窗口提供一次性结果通知。 */
final class FaceIslandMiddleFaceView extends View {
    // 对齐应用锁素材约42%的主体外径，几何收放只缩放画布，不逐帧创建缓存。
    private static final float GLYPH_RADIUS_FRACTION = 0.20f;
    private static final float SCANNING_GLOW_STRENGTH = 0.40f;
    private static final float HISTORY_TRAIL_OPACITY = 0.85f;
    private final int expandedSize;
    private final boolean checkGlyphMode;
    private final FaceIslandFacePainter painter;
    private FaceIslandMiddleFaceTimeline timeline;
    private boolean playOnEntry;
    private boolean started;
    private long resultGeneration;
    private Runnable resultEnd;
    private Runnable completionTask;

    FaceIslandMiddleFaceView(Context context, int expandedSize, FaceIslandMiddleSnapshot snapshot) {
        this(context, expandedSize, snapshot, false);
    }

    /** checkGlyphMode 用于安全中心素材缺失时的纯代码对勾兜底。 */
    FaceIslandMiddleFaceView(Context context, int expandedSize, FaceIslandMiddleSnapshot snapshot,
            boolean checkGlyphMode) {
        super(context);
        this.expandedSize = Math.max(1, expandedSize);
        this.checkGlyphMode = checkGlyphMode;
        painter = new FaceIslandFacePainter(this.expandedSize * GLYPH_RADIUS_FRACTION,
                SCANNING_GLOW_STRENGTH, HISTORY_TRAIL_OPACITY, true);
        FaceIslandMiddleFaceTimeline.Snapshot saved = snapshot.face;
        if (saved == null) {
            saved = snapshot.scanningStage() ? FaceIslandMiddleFaceTimeline.Snapshot.scanning()
                    : FaceIslandMiddleFaceTimeline.Snapshot.result(snapshot.successStage());
        }
        timeline = new FaceIslandMiddleFaceTimeline(saved);
        playOnEntry = saved.playing;
    }

    /** 首帧就绪后再推进视觉时间，恢复窗口沿用保存的播放位置。 */
    void start() {
        if (started) return;
        started = true;
        if (playOnEntry) timeline.resume(SystemClock.uptimeMillis());
        scheduleResultEnd();
        invalidate();
    }

    /** 应用锁重试沿用视图与绘制缓存，上一轮结果通知立即失效。 */
    void restartScanning() {
        cancelResultEnd();
        timeline = new FaceIslandMiddleFaceTimeline();
        playOnEntry = true;
        if (started) timeline.resume(SystemClock.uptimeMillis());
        invalidate();
    }

    /** 新结果从当前扫描姿态开始，重复结果沿用已经登记的完成通知。 */
    void showResult(boolean success, Runnable onEnd) {
        long now = SystemClock.uptimeMillis();
        if (!timeline.showResult(success, now)) return;
        playOnEntry = true;
        if (!started) timeline.pause(now);
        setResultEnd(onEnd);
        invalidate();
    }

    /** 恢复结果中间帧或终态时，重新绑定当前窗口的完成通知。 */
    void setResultEnd(Runnable onEnd) {
        cancelResultEnd();
        if (timeline.frame(SystemClock.uptimeMillis()).phase == FaceIslandMotion.PHASE_SCANNING) return;
        resultEnd = onEnd;
        scheduleResultEnd();
    }

    FaceIslandMiddleSnapshot captureVisual() {
        long now = SystemClock.uptimeMillis();
        return FaceIslandMiddleSnapshot.face(timeline.snapshot(now, started ? timeline.isAnimating(now) : playOnEntry));
    }

    /** 结果超时后切到静止终态，同时作废旧动画完成任务。 */
    void setStaticResult(boolean success) {
        cancelResultEnd();
        timeline = new FaceIslandMiddleFaceTimeline(FaceIslandMiddleFaceTimeline.Snapshot.result(success));
        playOnEntry = false;
        invalidate();
    }

    /** 回收和接管使旧结果通知失效，图案固定在当前帧。 */
    void pause() {
        timeline.pause(SystemClock.uptimeMillis());
        cancelResultEnd();
    }

    /** 同时结束播放任务和当前视图持有的扫描缓存。 */
    void dispose() {
        pause();
        painter.release();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        long now = SystemClock.uptimeMillis();
        float scale = Math.min(getWidth(), getHeight()) / (float) expandedSize;
        canvas.save();
        canvas.translate(getWidth() * 0.5f, getHeight() * 0.5f);
        canvas.scale(scale, scale);
        painter.draw(canvas, timeline.frame(now), checkGlyphMode);
        canvas.restore();
        if (timeline.isAnimating(now)) postInvalidateOnAnimation();
    }

    @Override
    protected void onDetachedFromWindow() {
        dispose();
        super.onDetachedFromWindow();
    }

    private void scheduleResultEnd() {
        if (!started || resultEnd == null) return;
        final long generation = resultGeneration;
        completionTask = () -> {
            if (generation != resultGeneration || resultEnd == null) return;
            completionTask = null;
            timeline.pause(SystemClock.uptimeMillis());
            Runnable callback = resultEnd;
            resultEnd = null;
            invalidate();
            callback.run();
        };
        postDelayed(completionTask, timeline.remainingMs(SystemClock.uptimeMillis()));
    }

    private void cancelResultEnd() {
        resultGeneration++;
        if (completionTask != null) removeCallbacks(completionTask);
        completionTask = null;
        resultEnd = null;
    }
}
