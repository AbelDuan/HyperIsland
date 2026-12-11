package miui.systemui.dynamicisland.faceisland;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/** 统一冻结层和独立退出窗口的绘制边界，首帧直接保留捕获时的透明圆角。 */
final class FaceIslandExitPainter {
    private final FaceIslandExitCapture capture;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path clip = new Path();

    FaceIslandExitPainter(FaceIslandExitCapture capture) { this.capture = capture; }

    void drawFrozen(Canvas canvas, int alpha) {
        int save = canvas.save();
        canvas.concat(capture.screenToLocal);
        drawAt(canvas, capture.screenRect.left, capture.screenRect.top, 0f, alpha);
        canvas.restoreToCount(save);
    }

    void drawWindow(Canvas canvas, float progress, int alpha) {
        drawAt(canvas, 0f, 0f, progress, alpha);
    }

    private void drawAt(Canvas canvas, float left, float top, float progress, int alpha) {
        Bitmap bitmap = capture.bitmap;
        if (bitmap == null) return;
        paint.setAlpha(Math.max(0, Math.min(255, alpha)));
        float width = bitmap.getWidth();
        float height = bitmap.getHeight();
        if (progress <= 0f) {
            // 捕获位图自身已经保留真实圆角和描边留边，不能再用矩形外框套一层黑色裁剪。
            canvas.drawBitmap(bitmap, left, top, paint);
            return;
        }
        float collapse = Math.min(1f, progress / 0.72f);
        float clipWidth = width + (Math.min(width, height) - width) * collapse;
        float clipLeft = left + (width - clipWidth) / 2f;
        float radius = Math.min(height, clipWidth) / 2f;
        radius = capture.cornerRadius + (radius - capture.cornerRadius) * collapse;
        clip.reset();
        clip.addRoundRect(new RectF(clipLeft, top, clipLeft + clipWidth, top + height),
                Math.max(0f, radius), Math.max(0f, radius), Path.Direction.CW);
        int save = canvas.save();
        canvas.clipPath(clip);
        canvas.drawBitmap(bitmap, left, top, paint);
        canvas.restoreToCount(save);
    }
}
