package com.android.systemui.faceisland;

import android.content.Context;
import android.view.View;

import java.lang.reflect.Method;
import java.util.ArrayList;

/** 独立控制人脸图案透明度与系统自身模糊，缺少接口时保留透明度动画。 */
final class FaceIslandAppLockGlyphEffect {
    private static final int MAX_SELF_BLUR_PX = 40;
    private final View target;
    private Method selfBlur;
    private int lastRadius = -1;
    private boolean prepared;
    private boolean enabled;

    FaceIslandAppLockGlyphEffect(View target) {
        this.target = target;
    }

    /** 参数签名与系统 DynamicIslandAnimationController 的兼容封装一致。 */
    void prepare(Context pluginContext, boolean materialEnabled) {
        enabled = materialEnabled;
        if (!materialEnabled) {
            clear();
            return;
        }
        if (!prepared) {
            prepared = true;
            try {
                selfBlur = View.class.getMethod("setMiSelfBlur", int.class, ArrayList.class);
                Class<?> blur = Class.forName("miui.systemui.util.MiBlurCompat", true,
                        pluginContext.getClassLoader());
                blur.getMethod("setMiSelfBlurEnhance", View.class).invoke(null, target);
                trace("GLYPH_BLUR_READY", "maxRadiusPx=" + MAX_SELF_BLUR_PX);
            } catch (Throwable error) {
                selfBlur = null;
                trace("GLYPH_BLUR_UNAVAILABLE", error.getClass().getSimpleName());
            }
        }
        updateBlur(target.getAlpha());
    }

    void setVisibility(float alpha) {
        float value = Math.max(0.0f, Math.min(1.0f, alpha));
        target.setAlpha(value);
        updateBlur(value);
    }

    void clear() {
        setBlurRadius(0);
    }

    private void updateBlur(float alpha) {
        setBlurRadius(enabled ? Math.round(MAX_SELF_BLUR_PX * (1.0f - alpha)) : 0);
    }

    private void setBlurRadius(int radius) {
        Method method = selfBlur;
        if (method == null || radius == lastRadius) return;
        try {
            method.invoke(target, radius, null);
            lastRadius = radius;
        } catch (Throwable error) {
            try { method.invoke(target, 0, null); }
            catch (Throwable fallbackError) { FaceIslandErrorLog.error("图标模糊复位失败", fallbackError); }
            selfBlur = null;
            trace("GLYPH_BLUR_ERROR", error.getClass().getSimpleName());
        }
    }

    private void trace(String stage, String detail) {
        FaceIslandRuntimeTrace.nativeFaceBridge(stage, null, target, null, detail);
    }
}
