package com.android.systemui.faceisland;

import android.graphics.Canvas;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;

/** 绘制带三轴透视亮度、历史相位光晕和亮弧的连续扫描环。 */
public final class FaceIslandRingPainter {
    private static final int SAMPLE_COUNT = 144;
    private static final int DEPTH_BANDS = 16;
    private static final int HISTORY_SAMPLES = 34;
    private static final int RING_COLOR = 0xFF73FF78;
    private static final int HIGHLIGHT_COLOR = 0xFFC8FFC5;
    private static final double TAU = Math.PI * 2.0;
    private static final double[] CIRCLE_COS = createCircleCoordinates(true);
    private static final double[] CIRCLE_SIN = createCircleCoordinates(false);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint historyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path[] depthPaths = new Path[DEPTH_BANDS];
    private final Path historyPath = new Path();
    private final FaceIslandTrailProjection middleTrailProjection;
    private final int[] lastPointByBand = new int[DEPTH_BANDS];
    private final double[] rotation = new double[9];
    private final double[] projectedPoint = new double[3];
    private final double[] blendedPoint = new double[2];
    private final float[] ringPoints = new float[SAMPLE_COUNT * 3];
    private final Path highlightPath = new Path();
    private final Path continuousPath = new Path();
    private final double[] depthAxis = new double[2];
    private final boolean continuousShading;
    private Shader depthShader;
    private final float pointScale;
    private final float historyPointScale;
    private final float historyHalfExtent;
    private final int historyBitmapSize;
    private final RectF historyBounds;
    private final float glowStrength;
    private final float historyOpacity;
    private final PorterDuffColorFilter coreColorFilter;
    private Bitmap historyBitmap;
    private Canvas historyCanvas;
    private FaceIslandMotion.Frame lastMiddleHistoryPose;
    private float lastMiddleHistorySettle;

    /** 创建绘制缓存；环半径按源图 80 单位映射到当前 dp 半径。 */
    public FaceIslandRingPainter(float glyphRadius) {
        this(glyphRadius, 1.0f, false);
    }

    /** 中岛可以减弱泛光，实线与亮弧仍按共用姿态绘制。 */
    public FaceIslandRingPainter(float glyphRadius, float glowStrength, boolean continuousShading) {
        this(glyphRadius, glowStrength, glowStrength, continuousShading);
    }

    /** 历史轮廓与环边发光分别控制，中岛使用两倍缓存保存扫过的形状。 */
    public FaceIslandRingPainter(float glyphRadius, float glowStrength, float historyOpacity,
            boolean continuousShading) {
        this.glowStrength = clamp(glowStrength);
        this.historyOpacity = clamp(historyOpacity);
        this.continuousShading = continuousShading;
        middleTrailProjection = continuousShading ? new FaceIslandTrailProjection() : null;
        coreColorFilter = continuousShading
                ? new PorterDuffColorFilter(HIGHLIGHT_COLOR, PorterDuff.Mode.SRC_IN) : null;
        pointScale = glyphRadius / (float) FaceIslandGeometry.SOURCE_RADIUS;
        // 中岛按参考脚本使用两倍采样，最终合成时缩回目标尺寸。
        float historyRenderScale = continuousShading ? 2.0f : 1.0f;
        historyPointScale = Math.max(pointScale,
                9.2f / (float) FaceIslandGeometry.SOURCE_RADIUS) * historyRenderScale;
        float historyBlurSourceRadius = continuousShading ? 0.0f : 14.0f;
        float blurRadius = historyBlurSourceRadius * historyPointScale;
        float trailStrokeWidth = 11.0f * historyPointScale;
        // 按柔化核的完整外扩和半像素抗锯齿留白，不依赖窗口画布大小。
        float blurPadding = (float) Math.ceil(3.0f * (blurRadius * 0.57735f + 0.5f));
        float halfExtent = (float) FaceIslandGeometry.SOURCE_RADIUS * historyPointScale
                + blurPadding + trailStrokeWidth * 0.5f + 0.5f;
        historyBitmapSize = Math.max(1, (int) Math.ceil(halfExtent * 2.0f));
        historyHalfExtent = historyBitmapSize * 0.5f;
        float displayHalfExtent = historyHalfExtent * pointScale / historyPointScale;
        historyBounds = new RectF(-displayHalfExtent, -displayHalfExtent,
                displayHalfExtent, displayHalfExtent);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        historyPaint.setStyle(Paint.Style.STROKE);
        historyPaint.setStrokeCap(Paint.Cap.ROUND);
        historyPaint.setStrokeJoin(Paint.Join.ROUND);
        historyPaint.setColor(RING_COLOR);
        historyPaint.setStrokeWidth(trailStrokeWidth);
        if (blurRadius > 0.0f) {
            historyPaint.setMaskFilter(new BlurMaskFilter(blurRadius, BlurMaskFilter.Blur.NORMAL));
        }
        historyPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
        for (int index = 0; index < DEPTH_BANDS; index++) {
            depthPaths[index] = new Path();
        }
    }

    /** 绘制当前三轴姿态及由旧相位累积的柔和拖影。 */
    public void draw(Canvas canvas, FaceIslandMotion.Frame frame,
            float ringAlpha, float historyAlpha, float projectionSettleAlpha) {
        if (ringAlpha <= 0.001f || frame.shape <= 0.001) {
            return;
        }
        float overall = clamp((float) frame.glowAlpha * ringAlpha);
        float settle = clamp(projectionSettleAlpha);
        float trailStrength = clamp(historyAlpha);
        // 调用方单独传入拖影强度，环和辉光的衰退各在这里乘一次。
        float historyStrength = clamp(trailStrength * overall * historyOpacity);
        if (historyStrength > 0.001f) {
            drawHistory(canvas, frame, historyStrength, settle);
        }

        drawRingPose(canvas, frame.yaw, frame.pitch, frame.roll, frame.shape,
                overall, clamp((float) frame.highlightAlpha * ringAlpha),
                settle, 0.80f, 1.00f, Math.PI / 2.0);

        double oldPhase = frame.yaw - FaceIslandGeometry.TRAIL_PHASE_OFFSET;
        double oldPitch = frame.pitch + FaceIslandGeometry.pitchForPhase(oldPhase)
                - FaceIslandGeometry.pitchForPhase(frame.yaw);
        double oldRoll = frame.roll + FaceIslandGeometry.rollForPhase(oldPhase)
                - FaceIslandGeometry.rollForPhase(frame.yaw);
        drawRingPose(canvas, oldPhase, oldPitch, oldRoll, frame.shape,
                overall * trailStrength,
                clamp((float) frame.highlightAlpha * ringAlpha * trailStrength),
                settle, 0.46f, 0.46f / 0.80f, 0.25);

    }

    private void drawHistory(Canvas canvas, FaceIslandMotion.Frame frame, float strength, float settle) {
        FaceIslandMotion.Frame last = lastMiddleHistoryPose;
        // 暂停后容器仍会缩放、淡出。位图只由姿态决定，透明度在合成时更新。
        if (last == null || last.yaw != frame.yaw || last.pitch != frame.pitch
                || last.roll != frame.roll || last.shape != frame.shape || lastMiddleHistorySettle != settle) {
            lastMiddleHistoryPose = null;
            renderHistoryBitmap(frame.yaw, frame.pitch, frame.roll, frame.shape, settle);
            if (middleTrailProjection != null) {
                lastMiddleHistoryPose = frame;
                lastMiddleHistorySettle = settle;
            }
        }
        bitmapPaint.setAlpha(Math.round(255.0f * strength));
        canvas.drawBitmap(historyBitmap, null, historyBounds, bitmapPaint);
    }

    private void renderHistoryBitmap(double currentYaw, double currentPitch, double currentRoll,
            double shape, float settle) {
        ensureHistoryBitmap();
        historyBitmap.eraseColor(Color.TRANSPARENT);
        historyCanvas.save();
        historyCanvas.translate(historyHalfExtent, historyHalfExtent);
        double currentPitchByPhase = FaceIslandGeometry.pitchForPhase(currentYaw);
        double currentRollByPhase = FaceIslandGeometry.rollForPhase(currentYaw);
        for (int distance = HISTORY_SAMPLES; distance >= 1; distance--) {
            double phase = currentYaw - distance * FaceIslandGeometry.TRAIL_SAMPLE_PHASE_STEP;
            double pitch = currentPitch + FaceIslandGeometry.pitchForPhase(phase)
                    - currentPitchByPhase;
            double roll = currentRoll + FaceIslandGeometry.rollForPhase(phase)
                    - currentRollByPhase;
            historyPath.reset();
            appendCircle(historyPath, phase, pitch, roll, shape, settle);

            // 每个历史姿态独立叠加，较新的采样保持更高亮度。
            double recency = 1.0 - distance / (double) (HISTORY_SAMPLES + 1);
            float energy = (float) (0.020 + 0.055 * Math.pow(recency, 1.25));
            historyPaint.setAlpha(Math.round(255.0f * clamp(energy)));
            historyCanvas.drawPath(historyPath, historyPaint);
        }
        historyCanvas.restore();
    }

    private void ensureHistoryBitmap() {
        if (historyBitmap == null) {
            historyBitmap = Bitmap.createBitmap(
                    historyBitmapSize, historyBitmapSize, Bitmap.Config.ARGB_8888);
            historyBitmap.setDensity(Bitmap.DENSITY_NONE);
            historyCanvas = new Canvas(historyBitmap);
        }
    }

    /** 释放绘制器持有的缓存引用，不主动回收仍可能被硬件显示列表引用的位图。 */
    public void release() {
        lastMiddleHistoryPose = null;
        historyBitmap = null;
        historyCanvas = null;
    }

    private void drawRingPose(Canvas canvas, double yaw, double pitch, double roll,
            double shape, float overall, float highlightAlpha, float settle,
            float energyStrength, float coreStrength, double highlightCenter) {
        if (overall <= 0.001f) {
            return;
        }
        buildDepthPaths(yaw, pitch, roll, shape, settle);
        buildHighlightPath(yaw, pitch, roll, shape, settle, highlightCenter);

        float energy = overall * energyStrength;
        drawDepthPaths(canvas, 24.0f * pointScale, energy * 0.22f * glowStrength);
        drawDepthPaths(canvas, 10.0f * pointScale, energy * 0.38f * glowStrength);
        if (continuousShading) {
            drawDepthPaths(canvas, 13.0f * pointScale, energy * glowStrength);
            // 浅绿色主线最后绘制，保持深度透明度，同时拉开主线与拖影的层次。
            paint.setColorFilter(coreColorFilter);
            drawDepthPaths(canvas, 6.0f * pointScale, overall * coreStrength);
            paint.setColorFilter(null);
        } else {
            drawDepthPaths(canvas, 6.0f * pointScale, overall * coreStrength);
            drawDepthPaths(canvas, 13.0f * pointScale, energy * glowStrength);
        }
        drawHighlight(canvas, highlightAlpha * energyStrength);
    }

    private void buildDepthPaths(double yaw, double pitch, double roll,
            double shape, float settle) {
        FaceIslandGeometry.setRotation(yaw, pitch, roll, rotation);
        for (int band = 0; band < DEPTH_BANDS; band++) {
            depthPaths[band].reset();
            lastPointByBand[band] = -1;
        }
        double radius = FaceIslandGeometry.SOURCE_RADIUS * shape;
        for (int index = 0; index < SAMPLE_COUNT; index++) {
            FaceIslandGeometry.projectPoint(radius * CIRCLE_COS[index],
                    radius * CIRCLE_SIN[index], 0.0, rotation, projectedPoint, 0);
            FaceIslandGeometry.blendProjectedPoint(
                    projectedPoint[0] - FaceIslandGeometry.SOURCE_CENTER,
                    projectedPoint[1] - FaceIslandGeometry.SOURCE_CENTER,
                    radius * CIRCLE_COS[index], radius * CIRCLE_SIN[index],
                    settle, blendedPoint, 0);
            int offset = index * 3;
            ringPoints[offset] = (float) (blendedPoint[0] * pointScale);
            ringPoints[offset + 1] = (float) (blendedPoint[1] * pointScale);
            ringPoints[offset + 2] = (float) (projectedPoint[2] * (1.0 - settle));
        }

        if (continuousShading) {
            continuousPath.reset();
            continuousPath.moveTo(ringPoints[0], ringPoints[1]);
            for (int index = 1; index < SAMPLE_COUNT; index++) {
                continuousPath.lineTo(ringPoints[index * 3], ringPoints[index * 3 + 1]);
            }
            continuousPath.close();
            depthShader = null;
            if (FaceIslandGeometry.depthGradientAxis(rotation, settle, pointScale, depthAxis)) {
                depthShader = new LinearGradient((float) -depthAxis[0], (float) -depthAxis[1],
                        (float) depthAxis[0], (float) depthAxis[1],
                        0x9973FF78, RING_COLOR, Shader.TileMode.CLAMP);
            }
            return;
        }

        for (int index = 0; index < SAMPLE_COUNT; index++) {
            int next = (index + 1) % SAMPLE_COUNT;
            int startOffset = index * 3;
            int endOffset = next * 3;
            double depth = (ringPoints[startOffset + 2] + ringPoints[endOffset + 2]) * 0.5;
            int band = depthBand(depth);
            Path path = depthPaths[band];
            if (lastPointByBand[band] == index) {
                path.lineTo(ringPoints[endOffset], ringPoints[endOffset + 1]);
            } else {
                path.moveTo(ringPoints[startOffset], ringPoints[startOffset + 1]);
                path.lineTo(ringPoints[endOffset], ringPoints[endOffset + 1]);
            }
            lastPointByBand[band] = next;
        }
    }

    private void buildHighlightPath(double yaw, double pitch, double roll,
            double shape, float settle, double centerAngle) {
        FaceIslandGeometry.setRotation(yaw, pitch, roll, rotation);
        highlightPath.reset();
        double radius = FaceIslandGeometry.SOURCE_RADIUS * shape;
        final int count = 32;
        for (int index = 0; index < count; index++) {
            double angle = centerAngle - 0.55 + 1.10 * index / (count - 1.0);
            FaceIslandGeometry.projectPoint(radius * Math.cos(angle),
                    radius * Math.sin(angle), 0.0, rotation, projectedPoint, 0);
            FaceIslandGeometry.blendProjectedPoint(
                    projectedPoint[0] - FaceIslandGeometry.SOURCE_CENTER,
                    projectedPoint[1] - FaceIslandGeometry.SOURCE_CENTER,
                    radius * Math.cos(angle), radius * Math.sin(angle),
                    settle, blendedPoint, 0);
            float x = (float) (blendedPoint[0] * pointScale);
            float y = (float) (blendedPoint[1] * pointScale);
            if (index == 0) {
                highlightPath.moveTo(x, y);
            } else {
                highlightPath.lineTo(x, y);
            }
        }
    }

    private void appendCircle(Path path, double yaw, double pitch, double roll,
            double shape, float settle) {
        FaceIslandGeometry.setRotation(yaw, pitch, roll, rotation);
        double radius = FaceIslandGeometry.SOURCE_RADIUS * shape;
        if (middleTrailProjection != null) {
            middleTrailProjection.project(path, rotation, radius * historyPointScale, settle);
            return;
        }
        for (int index = 0; index < SAMPLE_COUNT; index++) {
            FaceIslandGeometry.projectPoint(radius * CIRCLE_COS[index],
                    radius * CIRCLE_SIN[index], 0.0, rotation, projectedPoint, 0);
            FaceIslandGeometry.blendProjectedPoint(
                    projectedPoint[0] - FaceIslandGeometry.SOURCE_CENTER,
                    projectedPoint[1] - FaceIslandGeometry.SOURCE_CENTER,
                    radius * CIRCLE_COS[index], radius * CIRCLE_SIN[index],
                    settle, blendedPoint, 0);
            float x = (float) (blendedPoint[0] * historyPointScale);
            float y = (float) (blendedPoint[1] * historyPointScale);
            if (index == 0) {
                path.moveTo(x, y);
            } else {
                path.lineTo(x, y);
            }
        }
        path.close();
    }

    private void drawDepthPaths(Canvas canvas, float width, float alpha) {
        if (alpha <= 0.001f) {
            return;
        }
        paint.setColor(RING_COLOR);
        paint.setStrokeWidth(width);
        if (continuousShading) {
            paint.setShader(depthShader);
            paint.setAlpha(Math.round(255.0f * clamp(alpha) * (depthShader == null ? 0.80f : 1.0f)));
            canvas.drawPath(continuousPath, paint);
            paint.setShader(null);
            return;
        }
        for (int band = 0; band < DEPTH_BANDS; band++) {
            if (depthPaths[band].isEmpty()) {
                continue;
            }
            double depth = ((band + 0.5) / DEPTH_BANDS * 2.0 - 1.0)
                    * FaceIslandGeometry.SOURCE_RADIUS;
            paint.setAlpha(Math.round(255.0f * clamp(alpha)
                    * (float) FaceIslandGeometry.depthBrightness(depth)));
            canvas.drawPath(depthPaths[band], paint);
        }
    }

    private void drawHighlight(Canvas canvas, float alpha) {
        if (alpha <= 0.001f || highlightPath.isEmpty()) {
            return;
        }
        paint.setColor(HIGHLIGHT_COLOR);
        paint.setAlpha(Math.round(255.0f * clamp(alpha)));
        paint.setStrokeWidth(5.0f * pointScale);
        canvas.drawPath(highlightPath, paint);
    }

    private static int depthBand(double depth) {
        int band = (int) ((depth / FaceIslandGeometry.SOURCE_RADIUS + 1.0)
                * 0.5 * DEPTH_BANDS);
        return band < 0 ? 0 : band >= DEPTH_BANDS ? DEPTH_BANDS - 1 : band;
    }

    private static double[] createCircleCoordinates(boolean cosine) {
        double[] values = new double[SAMPLE_COUNT];
        for (int index = 0; index < SAMPLE_COUNT; index++) {
            double angle = TAU * index / SAMPLE_COUNT;
            values[index] = cosine ? Math.cos(angle) : Math.sin(angle);
        }
        return values;
    }

    private static float clamp(float value) {
        return value < 0.0f ? 0.0f : value > 1.0f ? 1.0f : value;
    }
}
