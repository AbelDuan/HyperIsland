package com.android.systemui.faceisland;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;

/** 沿已确认的圆形纹理逐层展开，完成后绘制完整指纹。 */
final class FaceIslandFingerprintPainter {
    private static final float SOURCE_SIZE = 48.0f;
    private static final float SOURCE_CENTER = SOURCE_SIZE * 0.5f;
    private static final float SOURCE_RADIUS = 20.0f;
    private static final int SUCCESS_COLOR = 0xFF8BFFB1;
    private static final int RIDGE_LAYER_COUNT = 6;
    private static final float OUTER_LAYER_DELAY = 0.35f;
    private static final int[] LAYERS = {6, 6, 6, 5, 5, 4, 4, 4, 3, 3, 2, 2, 1, 1, 0};
    private final Path path = createFingerprintPath();
    private final Path partial = new Path();
    private final PathMeasure[] contours = new PathMeasure[LAYERS.length];
    private final float[] lengths = new float[LAYERS.length];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final float scale;

    /** 按共用的主轮廓半径准备缩放，原始指纹轮廓半径为二十坐标单位。 */
    FaceIslandFingerprintPainter(float glyphRadiusPx) {
        scale = glyphRadiusPx / SOURCE_RADIUS;
        paint.setColor(SUCCESS_COLOR);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.4f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        PathMeasure source = new PathMeasure(path, false);
        for (int index = 0; index < contours.length; index++) {
            Path contour = new Path();
            source.getSegment(0.0f, source.getLength(), contour, true);
            contours[index] = new PathMeasure(contour, false);
            lengths[index] = contours[index].getLength();
            source.nextContour();
        }
    }

    /** 调用方将画布原点放在槽位中心，指纹一次绘制完整纹理。 */
    void draw(Canvas canvas) {
        draw(canvas, 1.0f);
    }

    /** 中心先起笔，各层沿原曲线展开，完成帧使用原始完整路径。 */
    void draw(Canvas canvas, float progress) {
        if (progress <= 0.0f) return;
        canvas.save();
        canvas.scale(scale, scale);
        canvas.translate(-SOURCE_CENTER, -SOURCE_CENTER);
        if (progress >= 1.0f) {
            canvas.drawPath(path, paint);
        } else {
            partial.reset();
            for (int index = 0; index < contours.length; index++) {
                // 六层均匀错开，最外层仍在总进度的 35% 起笔。
                float delay = (float) LAYERS[index] / RIDGE_LAYER_COUNT * OUTER_LAYER_DELAY;
                float local = Math.max(0.0f, Math.min(1.0f, (progress - delay) / (1.0f - delay)));
                float remaining = 1.0f - local;
                float reveal = 1.0f - remaining * remaining * remaining;
                contours[index].getSegment(0.0f, lengths[index] * reveal, partial, true);
            }
            canvas.drawPath(partial, paint);
        }
        canvas.restore();
    }

    /** 将六层 SVG 的十五段开放轮廓保存为独立笔画。 */
    private static Path createFingerprintPath() {
        Path path = new Path();
        path.moveTo(4.71f, 29.29f);
        path.cubicTo(4.37f, 27.53f, 4f, 25.76f, 4f, 24f);
        path.cubicTo(4f, 20.11f, 5.14f, 16.3f, 7.27f, 13.04f);

        path.moveTo(9.37f, 10.37f);
        path.cubicTo(13.15f, 6.31f, 18.45f, 4f, 24f, 4f);
        path.cubicTo(27.21f, 4f, 30.37f, 4.77f, 33.22f, 6.25f);

        path.moveTo(35.44f, 7.6f);
        path.cubicTo(40.81f, 11.34f, 44f, 17.46f, 44f, 24f);

        path.moveTo(8.28f, 36.36f);
        path.cubicTo(8.47f, 35.57f, 8.59f, 34.79f, 8.61f, 34f);
        path.cubicTo(8.69f, 30.67f, 7.36f, 27.33f, 7.36f, 24f);
        path.cubicTo(7.36f, 14.81f, 14.81f, 7.36f, 24f, 7.36f);

        path.moveTo(26.89f, 7.61f);
        path.cubicTo(34.84f, 9.02f, 40.64f, 15.92f, 40.64f, 24f);
        path.cubicTo(40.64f, 26.99f, 41.71f, 29.99f, 41.87f, 32.98f);

        path.moveTo(10.71f, 38.95f);
        path.cubicTo(11.46f, 37.3f, 11.93f, 35.65f, 11.97f, 34f);
        path.cubicTo(11.98f, 33.47f, 11.96f, 32.93f, 11.91f, 32.4f);

        path.moveTo(11.51f, 29.7f);
        path.cubicTo(11.15f, 27.8f, 10.72f, 25.9f, 10.72f, 24f);
        path.cubicTo(10.72f, 18.67f, 13.91f, 13.86f, 18.81f, 11.78f);
        path.cubicTo(23.72f, 9.69f, 29.39f, 10.75f, 33.23f, 14.45f);

        path.moveTo(35.01f, 16.57f);
        path.cubicTo(36.49f, 18.77f, 37.28f, 21.35f, 37.28f, 24f);
        path.cubicTo(37.28f, 27.33f, 38.61f, 30.67f, 38.53f, 34f);
        path.cubicTo(38.49f, 35.66f, 38.02f, 37.31f, 37.26f, 38.97f);

        path.moveTo(13.13f, 40.79f);
        path.cubicTo(14.41f, 38.53f, 15.28f, 36.26f, 15.33f, 34f);
        path.cubicTo(15.41f, 30.67f, 14.08f, 27.33f, 14.08f, 24f);
        path.cubicTo(14.08f, 21.07f, 15.38f, 18.29f, 17.62f, 16.4f);

        path.moveTo(19.97f, 14.94f);
        path.cubicTo(23.03f, 13.57f, 26.59f, 13.85f, 29.4f, 15.68f);
        path.cubicTo(32.22f, 17.51f, 33.92f, 20.64f, 33.92f, 24f);
        path.cubicTo(33.92f, 27.33f, 35.25f, 30.67f, 35.17f, 34f);
        path.cubicTo(35.1f, 36.77f, 33.82f, 39.54f, 32.06f, 42.31f);

        path.moveTo(15.66f, 42.18f);
        path.cubicTo(17.38f, 39.45f, 18.62f, 36.72f, 18.69f, 34f);
        path.cubicTo(18.72f, 32.7f, 18.54f, 31.4f, 18.3f, 30.1f);

        path.moveTo(17.78f, 27.3f);
        path.cubicTo(17.58f, 26.2f, 17.44f, 25.1f, 17.44f, 24f);
        path.cubicTo(17.44f, 20.38f, 20.38f, 17.44f, 24f, 17.44f);
        path.cubicTo(27.62f, 17.44f, 30.56f, 20.38f, 30.56f, 24f);
        path.cubicTo(30.56f, 27.33f, 31.89f, 30.67f, 31.81f, 34f);
        path.cubicTo(31.73f, 37.21f, 30.02f, 40.42f, 27.81f, 43.63f);

        path.moveTo(18.36f, 43.19f);
        path.cubicTo(19.9f, 40.89f, 21.16f, 38.6f, 21.73f, 36.3f);

        path.moveTo(22.05f, 33.8f);
        path.cubicTo(22.08f, 30.53f, 20.8f, 27.27f, 20.8f, 24f);
        path.cubicTo(20.8f, 22.23f, 22.23f, 20.8f, 24f, 20.8f);
        path.cubicTo(25.77f, 20.8f, 27.2f, 22.23f, 27.2f, 24f);
        path.cubicTo(27.2f, 27.33f, 28.53f, 30.67f, 28.45f, 34f);
        path.cubicTo(28.37f, 37.33f, 26.53f, 40.67f, 24.2f, 44f);

        path.moveTo(24f, 24f);
        path.cubicTo(24f, 27.33f, 25.33f, 30.67f, 25.25f, 34f);
        path.cubicTo(25.17f, 37.26f, 23.41f, 40.53f, 21.14f, 43.79f);
        return path;
    }
}
