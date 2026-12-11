package miui.systemui.dynamicisland.faceisland;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewOutlineProvider;

import java.lang.reflect.Method;

/** 从真实胶囊树捕获当前画面，背景和内容分开绘制以保留轮廓外的透明描边。 */
final class FaceIslandExitCapture {
    final Bitmap bitmap;
    final Rect screenRect;
    final Rect containerRect;
    final Rect localRect;
    final Matrix screenToLocal;
    final float alpha;
    final float cornerRadius;

    private FaceIslandExitCapture(Bitmap bitmap, Rect screen, Rect container, Rect local,
            Matrix inverse, float alpha, float cornerRadius) {
        this.bitmap = bitmap;
        screenRect = screen;
        containerRect = container;
        localRect = local;
        screenToLocal = inverse;
        this.alpha = alpha;
        this.cornerRadius = cornerRadius;
    }

    /** 必须使用当前轮廓和实际绘制边界；无法确定时让入口安全回退。 */
    static FaceIslandExitCapture take(View background, View content, View big) throws Exception {
        if (!background.isShown() || !content.isShown() || !big.isShown()
                || !contains(background, content) || !contains(background, big)) {
            throw new IllegalStateException("background_tree_not_visible");
        }

        OutlineData outline = readOutline(content);
        int[] bounds = FaceIslandExitGeometry.drawableBounds(
                number(background, "getActualLeft"), number(background, "getActualTop"),
                number(background, "getActualWidth"), number(background, "getActualHeight"),
                number(background, "getStokeWidth"), background.getWidth(), background.getHeight());
        if (bounds.length != 4) throw new IllegalStateException("invalid_drawable_bounds");
        Rect local = new Rect(bounds[0], bounds[1], bounds[2], bounds[3]);

        Matrix backgroundToScreen = globalMatrix(background);
        Matrix inverse = new Matrix();
        if (!backgroundToScreen.invert(inverse)) throw new IllegalStateException("non_invertible_background_matrix");
        RectF mapped = new RectF(local);
        backgroundToScreen.mapRect(mapped);
        if (!finite(mapped.left) || !finite(mapped.top)
                || !finite(mapped.right) || !finite(mapped.bottom)) {
            throw new IllegalStateException("non_finite_screen_bounds");
        }
        Rect screen = new Rect();
        mapped.roundOut(screen);
        Rect visible = new Rect();
        if (!screenVisibleRect(background, visible) || !screen.intersect(visible) || screen.isEmpty()) {
            throw new IllegalStateException("capsule_outside_visible_area");
        }
        if (screen.width() > background.getResources().getDisplayMetrics().widthPixels
                || screen.height() > background.getResources().getDisplayMetrics().heightPixels) {
            throw new IllegalStateException("snapshot_exceeds_display");
        }

        Bitmap bitmap = Bitmap.createBitmap(screen.width(), screen.height(), Bitmap.Config.ARGB_8888);
        try {
            bitmap.setDensity(Bitmap.DENSITY_NONE);
            Canvas canvas = new Canvas(bitmap);
            float alpha = visibleAlpha(background);
            if (alpha <= 0f) throw new IllegalStateException("background_alpha_zero");
            int save = canvas.save();
            canvas.translate(-screen.left, -screen.top);

            // 先画真实 Drawable。它的外扩边界提供黑底和描边，内容不会把角落填黑。
            Drawable drawable = (Drawable) call(background, "getDrawable");
            if (drawable == null) throw new IllegalStateException("background_drawable_missing");
            Rect oldBounds = new Rect(drawable.getBounds());
            int oldAlpha = drawableAlpha(drawable);
            try {
                drawable.setBounds(local);
                canvas.save();
                canvas.concat(backgroundToScreen);
                drawable.draw(canvas);
                canvas.restore();
            } finally {
                drawable.setBounds(oldBounds);
                if (oldAlpha >= 0) drawable.setAlpha(oldAlpha);
            }

            // 再画内容，并在内容自己的坐标中套用原生 Outline，避免软件 View.draw 丢失 clipToOutline。
            Matrix contentToScreen = globalMatrix(content);
            int contentSave = canvas.save();
            canvas.concat(contentToScreen);
            int contentLayer = canvas.saveLayerAlpha(outline.rect,
                    Math.round(relativeAlpha(content, background) * 255f), Canvas.ALL_SAVE_FLAG);
            Path path = new Path();
            path.addRoundRect(outline.rect, outline.radius, outline.radius, Path.Direction.CW);
            canvas.clipPath(path);
            content.draw(canvas);
            canvas.restoreToCount(contentLayer);
            canvas.restoreToCount(contentSave);
            canvas.restoreToCount(save);
            return new FaceIslandExitCapture(bitmap, screen, visible, local, inverse, alpha, outline.radius);
        } catch (Throwable error) {
            bitmap.recycle();
            throw error;
        }
    }

    private static OutlineData readOutline(View content) throws Exception {
        Object clip = optional(content, "getClipToOutline");
        Object providerObject = optional(content, "getOutlineProvider");
        if (!(clip instanceof Boolean) || !((Boolean) clip) || !(providerObject instanceof ViewOutlineProvider)) {
            throw new IllegalStateException("content_outline_unavailable");
        }
        Outline outline = new Outline();
        ((ViewOutlineProvider) providerObject).getOutline(content, outline);
        Rect rect = new Rect();
        if (!outline.getRect(rect) || rect.isEmpty()) throw new IllegalStateException("content_outline_empty");
        float radius = outline.getRadius();
        if (!finite(radius) || radius < 0f) throw new IllegalStateException("content_outline_radius_invalid");
        return new OutlineData(new RectF(rect), radius);
    }

    private static Matrix globalMatrix(View view) throws Exception {
        Matrix matrix = new Matrix();
        call(view, "transformMatrixToGlobal", new Class<?>[]{Matrix.class}, matrix);
        return matrix;
    }

    static boolean contains(View ancestor, View child) {
        View current = child;
        while (current != null) {
            if (current == ancestor) return true;
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    private static boolean finite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }

    private static float visibleAlpha(View view) {
        float alpha = 1f;
        View current = view;
        while (current != null) {
            alpha *= current.getAlpha();
            Object transition = optional(current, "getTransitionAlpha");
            if (transition instanceof Number) alpha *= ((Number) transition).floatValue();
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return Math.max(0f, Math.min(1f, alpha));
    }

    /** 只计算内容到背景之间的透明度，避免冻结覆盖层漏掉内容自身 alpha。 */
    private static float relativeAlpha(View child, View ancestor) {
        float alpha = 1f;
        View current = child;
        while (current != null && current != ancestor) {
            alpha *= current.getAlpha();
            Object transition = optional(current, "getTransitionAlpha");
            if (transition instanceof Number) alpha *= ((Number) transition).floatValue();
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        if (current != ancestor) throw new IllegalStateException("content_not_under_background");
        return Math.max(0f, Math.min(1f, alpha));
    }

    private static int drawableAlpha(Drawable drawable) {
        Object value = optional(drawable, "getAlpha");
        return value instanceof Number ? ((Number) value).intValue() : -1;
    }

    private static boolean screenVisibleRect(View view, Rect rect) {
        if (!view.getGlobalVisibleRect(rect)) return false;
        int[] rootLocation = new int[2];
        view.getRootView().getLocationOnScreen(rootLocation);
        rect.offset(rootLocation[0], rootLocation[1]);
        return true;
    }

    private static int number(Object target, String name) throws Exception {
        Object value = call(target, name);
        if (!(value instanceof Number)) throw new IllegalStateException(name + "_missing");
        return ((Number) value).intValue();
    }

    static Object optional(Object target, String name) {
        if (target == null) return null;
        try { return call(target, name); } catch (Exception ignored) { return null; }
    }

    static Object call(Object target, String name) throws Exception {
        return call(target, name, new Class<?>[0]);
    }

    static Object call(Object target, String name, Class<?>[] types, Object... arguments) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Method method = type.getDeclaredMethod(name, types);
                method.setAccessible(true);
                return method.invoke(target, arguments);
            } catch (NoSuchMethodException ignored) { type = type.getSuperclass(); }
        }
        throw new NoSuchMethodException(name);
    }

    private static final class OutlineData {
        final RectF rect;
        final float radius;
        OutlineData(RectF rect, float radius) { this.rect = rect; this.radius = radius; }
    }
}
