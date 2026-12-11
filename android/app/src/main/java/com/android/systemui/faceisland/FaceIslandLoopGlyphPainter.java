package com.android.systemui.faceisland;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.view.View;

import java.lang.reflect.Method;

/** 把 dynamicLoop 循环素材的当前帧画进超级岛槽位，不再额外挂一个动画视图。 */
final class FaceIslandLoopGlyphPainter {
    /** 素材坐标系为 456，图案本体半径约 97.5，按此换算到槽位半径。 */
    private static final float ASSET_SIZE = 456f;
    private static final float ASSET_CENTER = ASSET_SIZE * 0.5f;
    private static final float CONTENT_RADIUS = 97.5f;
    /** 失败态压暗：亮度降到 45%，饱和度降到 65%，保留色相只做暗色处理。 */
    private static final float DIM_BRIGHTNESS = 0.45f;
    private static final float DIM_SATURATION = 0.35f;

    private final float glyphRadius;
    private final Paint dimPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private String loadedResource;
    private Drawable drawable;
    private Object progressTarget;
    private Method setProgress;
    private boolean failed;

    FaceIslandLoopGlyphPainter(float glyphRadius) {
        this.glyphRadius = glyphRadius;
    }

    /** 按归一化进度绘制，dim>0 时整体压暗表示失败；解析失败返回 false。 */
    boolean draw(Canvas canvas, Context pluginContext, String resourceName, float progress, float dim) {
        if (!ensureDrawable(pluginContext, resourceName)) return false;
        try {
            setProgress.invoke(progressTarget, Math.max(0f, Math.min(1f, progress)));
        } catch (Throwable error) {
            failed = true;
            return false;
        }
        drawable.setBounds(0, 0, Math.round(ASSET_SIZE), Math.round(ASSET_SIZE));
        float scale = glyphRadius / CONTENT_RADIUS;
        canvas.save();
        canvas.scale(scale, scale);
        canvas.translate(-ASSET_CENTER, -ASSET_CENTER);
        if (dim > 0.001f) {
            dimPaint.setColorFilter(new ColorMatrixColorFilter(dimMatrix(dim)));
            int layer = canvas.saveLayer(0f, 0f, ASSET_SIZE, ASSET_SIZE, dimPaint);
            drawable.draw(canvas);
            canvas.restoreToCount(layer);
        } else {
            drawable.draw(canvas);
        }
        canvas.restore();
        return true;
    }

    private static ColorMatrix dimMatrix(float dim) {
        float brightness = 1f - (1f - DIM_BRIGHTNESS) * dim;
        float saturation = 1f - DIM_SATURATION * dim;
        ColorMatrix matrix = new ColorMatrix();
        matrix.setSaturation(saturation);
        ColorMatrix scale = new ColorMatrix();
        scale.setScale(brightness, brightness, brightness, 1f);
        matrix.postConcat(scale);
        return matrix;
    }

    private boolean ensureDrawable(Context pluginContext, String resourceName) {
        if (drawable != null && resourceName.equals(loadedResource)) return true;
        if (failed && resourceName.equals(loadedResource)) return false;
        drawable = null;
        progressTarget = null;
        setProgress = null;
        try {
            Context context = moduleContext(pluginContext);
            View view = createLottieView(context, pluginPackageContext(pluginContext));
            String json = FaceIslandAppLockStyleWindow.readModuleRaw(context, resourceName);
            Method parse = view.getClass().getMethod("setAnimationFromJson", String.class, String.class);
            parse.invoke(view, json, "super_" + resourceName);
            Object value = drawableOf(view);
            if (value == null) value = buildDrawable(view.getClass().getClassLoader(), json, resourceName);
            if (!(value instanceof Drawable)) throw new IllegalStateException("drawable missing");
            drawable = (Drawable) value;
            try {
                setProgress = view.getClass().getMethod("setProgress", float.class);
                progressTarget = view;
            } catch (NoSuchMethodException publicOnView) {
                setProgress = drawable.getClass().getMethod("setProgress", float.class);
                progressTarget = drawable;
            }
            loadedResource = resourceName;
            return true;
        } catch (Throwable error) {
            failed = true;
            loadedResource = resourceName;
            drawable = null;
            setProgress = null;
            return false;
        }
    }

    /** getLottieDrawable() 在这版 Lottie 里不是公开方法，直接读实例字段。 */
    private static Object drawableOf(View view) {
        for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass()) {
            try {
                java.lang.reflect.Field field = type.getDeclaredField("lottieDrawable");
                field.setAccessible(true);
                return field.get(view);
            } catch (Throwable ignored) {
                // 继续向父类找，字段所在层级随 Lottie 版本变化。
            }
        }
        return null;
    }

    /** 兜底：绕开 LottieAnimationView，直接用 LottieDrawable + 同步解析组合。 */
    private static Object buildDrawable(ClassLoader loader, String json, String resourceName)
            throws Exception {
        Class<?> compositionType = Class.forName("com.airbnb.lottie.LottieComposition", true, loader);
        Class<?> factoryType = Class.forName("com.airbnb.lottie.LottieCompositionFactory", true, loader);
        Object composition;
        try {
            composition = factoryType.getMethod("fromJsonStringSync", String.class, String.class)
                    .invoke(null, json, "super_" + resourceName);
        } catch (NoSuchMethodException missing) {
            Class<?> legacy = Class.forName("com.airbnb.lottie.LottieComposition$Factory", true, loader);
            composition = legacy.getMethod("fromJsonString", String.class, String.class)
                    .invoke(null, json, "super_" + resourceName);
        }
        Class<?> drawableType = Class.forName("com.airbnb.lottie.LottieDrawable", true, loader);
        Object created = drawableType.getConstructor().newInstance();
        drawableType.getMethod("setComposition", compositionType).invoke(created, composition);
        return created;
    }

    /**
     * Lottie 随 miui.systemui.plugin 打包，岛视图上下文、模块上下文都看不到它；
     * 按“插件包上下文 → 本模块类加载器 → 上下文类加载器”的顺序尝试。
     */
    private static View createLottieView(Context context, Context pluginContext) throws Exception {
        ClassLoader[] candidates = {
                pluginContext == null ? null : pluginContext.getClassLoader(),
                FaceIslandLoopGlyphPainter.class.getClassLoader(),
                context.getClassLoader(),
        };
        StringBuilder failures = new StringBuilder();
        for (ClassLoader loader : candidates) {
            if (loader == null) continue;
            try {
                Class<?> type = Class.forName("com.airbnb.lottie.LottieAnimationView", true, loader);
                return (View) type.getConstructor(Context.class).newInstance(context);
            } catch (Throwable error) {
                if (failures.length() > 0) failures.append(" | ");
                failures.append(error.getClass().getSimpleName());
            }
        }
        throw new IllegalStateException("lottie class unavailable: " + failures);
    }

    private static Context pluginPackageContext(Context base) {
        try {
            return base.createPackageContext("miui.systemui.plugin",
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
        } catch (Throwable error) {
            FaceIslandErrorLog.error("创建插件上下文失败", error);
            return null;
        }
    }

    /** 岛视图的 context 来自 miui.systemui.plugin，读模块素材需要模块包上下文。 */
    private static Context moduleContext(Context base) {
        try {
            return base.createPackageContext("com.leon.superisland",
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
        } catch (Throwable error) {
            FaceIslandErrorLog.error("创建模块上下文失败", error);
            return base;
        }
    }
}
