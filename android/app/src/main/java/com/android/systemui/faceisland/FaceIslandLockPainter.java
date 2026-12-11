package com.android.systemui.faceisland;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import com.leon.superisland.settings.LockStyle;

/** 按会话选定的样式绘制锁梁和锁身。 */
final class FaceIslandLockPainter {
    private static final float CLASSIC_BODY_BOTTOM = 19.45f;
    private static final float ROUNDED_BODY_BOTTOM = 20.45f;
    private final boolean rounded;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Path path = new Path();
    private final RectF body = new RectF();

    FaceIslandLockPainter(String style) {
        rounded = LockStyle.ROUNDED.equals(LockStyle.normalize(style));
        paint.setColor(0xFFFFFFFF);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    /** 开度来自已缓动的快照；外部画布已转换到 24 × 24 坐标。 */
    void draw(Canvas canvas, float progress, float density, float scale) {
        float opened = Math.max(0.0f, Math.min(1.0f, progress));
        float classicStrokeWidth = 1.9f * density / scale;
        canvas.save();
        if (rounded) {
            // 贝塞尔拱顶的实际极值加上描边半宽，决定锁头的可见高度。
            float classicTop = 4.65f - classicStrokeWidth * 0.5f;
            float roundedTop = 4.2375f - 0.75f;
            float heightScale = (CLASSIC_BODY_BOTTOM - classicTop)
                    / (ROUNDED_BODY_BOTTOM - roundedTop);
            canvas.translate(0.0f, CLASSIC_BODY_BOTTOM - ROUNDED_BODY_BOTTOM * heightScale);
            canvas.scale(1.0f, heightScale);
        }
        paint.setAlpha(255);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(rounded ? 1.5f : classicStrokeWidth);
        if (rounded) drawRoundedShackle(canvas, opened);
        else drawClassicShackle(canvas, opened);
        paint.setStyle(Paint.Style.FILL);
        body.set(6.5f, 10.9f, 17.35f, rounded ? ROUNDED_BODY_BOTTOM : CLASSIC_BODY_BOTTOM);
        float radius = rounded ? 2.4f : 1.45f;
        canvas.drawRoundRect(body, radius, radius, paint);
        canvas.restore();
    }

    private void drawClassicShackle(Canvas canvas, float progress) {
        float root = lerp(15.30f, 14.00f, progress);
        float free = root + lerp(-6.80f, 5.8f, progress);
        path.reset();
        path.moveTo(root, 11.15f);
        path.lineTo(root, 7.35f);
        path.cubicTo(root, 3.75f, free, 3.75f, free, 7.35f);
        path.lineTo(free, lerp(11.0f, 9.55f, progress));
        canvas.drawPath(path, paint);
    }

    private void drawRoundedShackle(Canvas canvas, float progress) {
        float root = 15.05f - 1.05f * progress;
        double angle = Math.PI * progress;
        float free = 8.8f + 11.2f * (float) ((1.0 - Math.cos(angle)) / 2.0);
        float depth = 1.1f * (float) Math.sin(angle);
        float liftProgress = Math.min(1.0f, progress / 0.45f);
        float lifted = liftProgress * liftProgress * (3.0f - 2.0f * liftProgress);
        path.reset();
        path.moveTo(root, 10.9f);
        path.lineTo(root, 7.35f);
        // 固定纵向拱顶，侧面厚度由水平偏移补偿。
        path.cubicTo(root + depth, 3.2f, free + depth, 3.2f, free, 7.35f);
        path.lineTo(free, 11.65f - 2.1f * lifted);
        canvas.drawPath(path, paint);
    }

    private static float lerp(float start, float end, float progress) {
        return start + (end - start) * progress;
    }
}
