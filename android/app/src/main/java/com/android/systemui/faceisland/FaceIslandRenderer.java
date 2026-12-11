package com.android.systemui.faceisland;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewParent;

/** 绘制超级岛左右图形；认证与周期状态只由控制器提供。 */
public final class FaceIslandRenderer extends View {
    private android.view.ViewTreeObserver commitObserver;
    private Runnable commitCallback;
    private int committedPhase = FaceIslandMotion.PHASE_CLOSED;
    private long committedRound = -1L;
    private long committedResultAtMs = -1L;
    private String committedSource = "NONE";
    private static final int SIDE_LOCK = 0;
    private static final int SIDE_FACE = 1;
    private static final float LOCK_DRAW_SIZE_DP = 23.4f;
    private static final float RIGHT_GLYPH_RADIUS_DP = 9.2f;
    private static final long LOOP_CYCLE_MS = 1000L;
    private static final long LOOP_SETTLE_MS = 280L;
    private static final float LOOP_SETTLE_PULSE = 0.06f;
    private static final long LOOP_DIM_MS = 160L;
    private static final float LOOP_FACE_PEAK = 23f / 60f;
    private static final float LOOP_FINGERPRINT_PEAK = 29f / 60f;

    private final FaceIslandRenderOwner controller;
    private final FaceIslandHostView hostView;
    private final int side;
    private final boolean fake;
    private final boolean small;
    private final boolean checkGlyphMode;
    private final long cycle;
    private final long viewGen;
    private final long treeToken;
    private final FaceIslandLockPainter lockPainter;
    private final Rect visibleRect = new Rect();
    private final float density;
    private final FaceIslandFacePainter facePainter;
    private final FaceIslandFingerprintPainter fingerprintPainter;
    private FaceIslandLoopGlyphPainter loopGlyphPainter;

    /** 创建左右图形绘制器；side 为 0 时绘制锁头，为 1 时按认证来源绘制结果。 */
    public FaceIslandRenderer(Context context, FaceIslandRenderOwner controller,
            FaceIslandHostView hostView, int side, boolean fake, boolean small,
            boolean checkGlyphMode, long cycle, long viewGen, long treeToken) {
        super(context);
        if (side != SIDE_LOCK && side != SIDE_FACE) {
            throw new IllegalArgumentException("side 只能是 0（锁）或 1（脸）");
        }
        if (controller == null) {
            throw new IllegalArgumentException("controller 不能为空");
        }
        if (hostView == null) {
            throw new IllegalArgumentException("hostView 不能为空");
        }
        this.controller = controller;
        this.hostView = hostView;
        this.side = side;
        this.fake = fake;
        this.small = small;
        this.checkGlyphMode = checkGlyphMode;
        this.cycle = cycle;
        this.viewGen = viewGen;
        this.treeToken = treeToken;
        density = getResources().getDisplayMetrics().density;
        lockPainter = side == SIDE_LOCK ? new FaceIslandLockPainter(controller.lockStyle()) : null;
        facePainter = side == SIDE_FACE ? new FaceIslandFacePainter(RIGHT_GLYPH_RADIUS_DP * density) : null;
        fingerprintPainter = side == SIDE_FACE
                ? new FaceIslandFingerprintPainter(RIGHT_GLYPH_RADIUS_DP * density) : null;
        controller.registerRenderer(this);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = Math.round(32.0f * density);
        int height = Math.round(34.0f * density);
        setMeasuredDimension(resolveSize(width, widthMeasureSpec),
                resolveSize(height, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        boolean actuallyVisible = isShown() && hasVisibleAlpha()
                && getGlobalVisibleRect(visibleRect) && !visibleRect.isEmpty();
        boolean notifyVisible = actuallyVisible && !fake;
        FaceIslandSnapshot validation = controller.snapshot();
        if (!belongsToCurrentTree(validation)) {
            return;
        }
        if (notifyVisible && side == SIDE_FACE) {
            controller.onRendererVisible(cycle, viewGen);
        }
        FaceIslandSnapshot first = controller.snapshot();
        if (!belongsToCurrentTree(first)) {
            return;
        }

        FaceIslandMotion.Frame frame = first.frame;
        if (notifyVisible && side == SIDE_FACE) {
            controller.onRendererFrame(cycle, viewGen, frame.phase);
        }
        if (first.phase == FaceIslandMotion.PHASE_CLOSED
                || frame.phase == FaceIslandMotion.PHASE_CLOSED) {
            return;
        }
        canvas.save();
        canvas.translate(getWidth() * 0.5f, getHeight() * 0.5f);
        if (side == SIDE_LOCK) {
            drawLock(canvas, frame, first);
        } else if (controller.isDynamicLoopGlyphMode() && drawLoopGlyph(canvas, first)) {
            // 扫描呼吸、成功定格、失败压暗都由循环素材自己画。
        } else if ("FINGERPRINT".equals(first.source) && first.successStartMs >= 0L) {
            drawFingerprint(canvas, first);
        } else {
            facePainter.draw(canvas, frame, checkGlyphMode);
        }
        canvas.restore();
        confirmHardwareFrame(canvas, actuallyVisible, first, frame.phase);
        if (actuallyVisible && isAnimating(frame, first)) {
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (commitObserver != null && commitObserver.isAlive() && commitCallback != null) {
            commitObserver.unregisterFrameCommitCallback(commitCallback);
        }
        commitObserver = null;
        commitCallback = null;
        if (facePainter != null) facePainter.release();
        super.onDetachedFromWindow();
    }

    private void confirmHardwareFrame(Canvas canvas, boolean visible, FaceIslandSnapshot snapshot, int phase) {
        long round = snapshot.round;
        String source = snapshot.source;
        long resultAt = snapshot.fingerprint == null ? snapshot.successStartMs : snapshot.fingerprint.resultAtMs;
        boolean needsCommit = committedRound != round || committedPhase != phase
                || !committedSource.equals(source) || committedResultAtMs != resultAt;
        if (!visible || fake || side != SIDE_FACE || !needsCommit || commitCallback != null
                || !canvas.isHardwareAccelerated() || android.os.Build.VERSION.SDK_INT < 29) return;
        commitObserver = getViewTreeObserver();
        commitCallback = () -> post(() -> {
            commitCallback = null;
            commitObserver = null;
            FaceIslandSnapshot current = controller.snapshot();
            if (!isAttachedToWindow() || !belongsToCurrentTree(current)) return;
            long currentResultAt = current.fingerprint == null ? current.successStartMs : current.fingerprint.resultAtMs;
            if (current.round != round || !source.equals(current.source) || currentResultAt != resultAt) {
                postInvalidateOnAnimation();
                return;
            }
            committedRound = round;
            committedPhase = phase;
            committedSource = source;
            committedResultAtMs = resultAt;
            controller.onRendererCommitted(cycle, viewGen, round, phase);
            if (controller.snapshot().frame.phase != phase) postInvalidateOnAnimation();
        });
        commitObserver.registerFrameCommitCallback(commitCallback);
    }

    private boolean belongsToCurrentTree(FaceIslandSnapshot snapshot) {
        return hostView.isRendererCurrent(fake, small, cycle, viewGen, treeToken, snapshot);
    }

    private boolean hasVisibleAlpha() {
        View current = this;
        while (current != null) {
            if (current.getAlpha() <= 0.0f) {
                return false;
            }
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return true;
    }

    private boolean isAnimating(FaceIslandMotion.Frame frame, FaceIslandSnapshot snapshot) {
        if (side == SIDE_FACE && controller.isDynamicLoopGlyphMode()) {
            if (snapshot.returnStartMs >= 0L) {
                return snapshot.nowMs - snapshot.returnStartMs < FaceIslandMotion.FAILURE_SHAKE_DURATION_MS;
            }
            if (snapshot.fingerprint != null) {
                return snapshot.fingerprint.progress < 1.0;
            }
            if (snapshot.successStartMs >= 0L && snapshot.nowMs >= snapshot.successStartMs) {
                // 定格在成功帧后不再重绘。
                return snapshot.nowMs - snapshot.successStartMs < LOOP_SETTLE_MS;
            }
            return true;
        }
        if (snapshot.fingerprint != null) {
            return snapshot.fingerprint.progress < 1.0;
        }
        if (frame.phase == FaceIslandMotion.PHASE_SCANNING
                || frame.phase == FaceIslandMotion.PHASE_RETURNING) {
            return true;
        }
        if (controller.isDynamicLoopGlyphMode() && snapshot.successStartMs >= 0L
                && snapshot.nowMs - snapshot.successStartMs < 1000L) {
            return true;
        }
        return frame.phase == FaceIslandMotion.PHASE_SUCCESS_TRANSITION
                && snapshot.successStartMs >= 0L
                && snapshot.nowMs - snapshot.successStartMs < FaceIslandMotion.SUCCESS_TOTAL_MS;
    }

    private void drawFingerprint(Canvas canvas, FaceIslandSnapshot snapshot) {
        FaceIslandFingerprintMotion.Sample fingerprint = snapshot.fingerprint;
        if (fingerprint == null) {
            fingerprintPainter.draw(canvas);
            return;
        }
        if (fingerprint.previousAlpha > 0.0) {
            canvas.saveLayerAlpha(-getWidth() * 0.5f, -getHeight() * 0.5f,
                    getWidth() * 0.5f, getHeight() * 0.5f,
                    (int) Math.round(fingerprint.previousAlpha * 255.0));
            facePainter.draw(canvas, fingerprint.previousFrame, checkGlyphMode);
            canvas.restore();
        }
        fingerprintPainter.draw(canvas, (float) fingerprint.progress);
    }

    private void drawLock(Canvas canvas, FaceIslandMotion.Frame frame,
            FaceIslandSnapshot snapshot) {
        float scale = LOCK_DRAW_SIZE_DP * density / 24.0f;
        canvas.scale(scale, scale);
        float shakeX = snapshot.fingerprint != null ? (float) snapshot.fingerprint.lockOffsetX
                : frame.phase == FaceIslandMotion.PHASE_RETURNING
                ? (float) FaceIslandMotion.failureShakeOffset(
                        snapshot.returnStartMs, snapshot.nowMs) : 0.0f;
        canvas.translate(-12.0f + shakeX, -12.0f);
        float openProgress = clamp01(
                -((float) frame.shackleAngle) / (float) -FaceIslandMotion.SHACKLE_OPEN_ANGLE);

        lockPainter.draw(canvas, openProgress, density, scale);
    }

    private boolean drawLoopGlyph(Canvas canvas, FaceIslandSnapshot snapshot) {
        if (loopGlyphPainter == null) {
            loopGlyphPainter = new FaceIslandLoopGlyphPainter(RIGHT_GLYPH_RADIUS_DP * density);
        }
        boolean fingerprint = "FINGERPRINT".equals(snapshot.source);
        String resource = FaceIslandSuccessAsset.forSource(fingerprint);
        float peak = fingerprint ? LOOP_FINGERPRINT_PEAK : LOOP_FACE_PEAK;
        if (fingerprint && snapshot.fingerprint != null) {
            // 指纹没有扫描段：成功时从第一帧直接播一遍，停在成功帧。
            FaceIslandFingerprintMotion.Sample sample = snapshot.fingerprint;
            if (sample.previousAlpha > 0.0) {
                canvas.saveLayerAlpha(-getWidth() * 0.5f, -getHeight() * 0.5f,
                        getWidth() * 0.5f, getHeight() * 0.5f,
                        (int) Math.round(sample.previousAlpha * 255.0));
                facePainter.draw(canvas, sample.previousFrame, checkGlyphMode);
                canvas.restore();
            }
            float settle = smoothstep((float) sample.progress);
            canvas.save();
            float pulse = 1f + LOOP_SETTLE_PULSE * (float) Math.sin(Math.PI * settle);
            canvas.scale(pulse, pulse);
            boolean drawn = loopGlyphPainter.draw(canvas, getContext(), resource, peak * settle, 0f);
            canvas.restore();
            return drawn;
        }
        if (snapshot.successStartMs >= 0L && snapshot.nowMs >= snapshot.successStartMs) {
            float from = loopPhase(snapshot.scanStartMs, snapshot.successStartMs);
            float settle = clamp01((snapshot.nowMs - snapshot.successStartMs) / (float) LOOP_SETTLE_MS);
            return loopGlyphPainter.draw(canvas, getContext(), resource,
                    from + (peak - from) * easeOutCubic(settle), 0f);
        }
        if (snapshot.returnStartMs >= 0L) {
            float phase = loopPhase(snapshot.scanStartMs, snapshot.returnStartMs);
            float dim = clamp01((snapshot.nowMs - snapshot.returnStartMs) / (float) LOOP_DIM_MS);
            double shake = FaceIslandMotion.failureShakeOffset(
                    snapshot.returnStartMs, snapshot.nowMs);
            canvas.save();
            canvas.translate((float) (shake * 0.5 * density), 0f);
            boolean drawn = loopGlyphPainter.draw(canvas, getContext(), resource, phase, dim);
            canvas.restore();
            return drawn;
        }
        return loopGlyphPainter.draw(canvas, getContext(), resource,
                loopPhase(snapshot.scanStartMs, snapshot.nowMs), 0f);
    }

    /** 与中岛共用一条时间线：从扫描开始算 1.000 s 一循环。 */
    private static float loopPhase(long scanStartMs, long atMs) {
        if (scanStartMs <= 0L || atMs <= scanStartMs) return 0f;
        return ((atMs - scanStartMs) % LOOP_CYCLE_MS) / (float) LOOP_CYCLE_MS;
    }

    /** 指纹过渡由指纹 motion 的可见起点驱动，视图出现再晚也能完整播完。 */
    private static float smoothstep(float t) {
        float clamped = clamp01(t);
        return clamped * clamped * (3f - 2f * clamped);
    }

    private static float easeOutCubic(float t) {
        float inverse = 1f - t;
        return 1f - inverse * inverse * inverse;
    }

    private static float clamp01(float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }
}
