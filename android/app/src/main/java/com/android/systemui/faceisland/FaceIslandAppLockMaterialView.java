package com.android.systemui.faceisland;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.util.Log;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;

import com.leon.superisland.settings.MaterialStyle;
import com.leon.superisland.settings.MaterialBackgroundMode;
import com.leon.superisland.module.RuntimeSettings;

import java.lang.reflect.InvocationTargetException;

/** 在中岛本体内应用系统玻璃或磨砂材质，并管理失败回退和效果释放。 */
public final class FaceIslandAppLockMaterialView extends ImageView {
    private static final String TAG = "SuperIslandMaterial";
    private static final String PLUGIN_PACKAGE = "miui.systemui.plugin";
    private static final String SYSTEM_UI_PACKAGE = "com.android.systemui";
    // 对应 HyperOS Configuration.BLUR_CLOSE，未知配置继续尝试实际调用。
    private static final int BACKGROUND_BLUR_CLOSED = 2;
    private static final int DARK_FROST_BLUR_RADIUS = 100;
    private static final float LIGHT_FROST_BLUR_RADIUS_DP = 60.0f;
    private static final int LIGHT_FROST_SHADE_ALPHA = 0x20;
    private static final int LIGHT_FROST_WHITE_TINT = 0x08ffffff;
    private static final int DARK_GLASS_WHITE_TINT = 0x10ffffff;
    private static final int DARK_GLASS_TINT = 0x73000000;
    // 采用锁屏 PIN 玻璃配方的采样半径，保留背景颜色与轮廓。
    private static final int GLASS_BACKGROUND_BLUR_RADIUS = 15;
    private static final int GLASS_SMALL_BLUR_RADIUS = 15;
    private static final int GLASS_BIG_BLUR_RADIUS = 30;
    private static final int GLASS_SHADER_PARAM_COUNT = 42;
    private static final int BLOOM_PARAM_COUNT = 21;
    private static final int LUMINANCE_AMOUNT_INDEX = 4;
    // 按系统 BionicsToken 核实的玻璃 RGBA 着色参数位置。
    private static final int GLASS_TINT_RED_INDEX = 11;
    private static final int GLASS_TINT_GREEN_INDEX = 12;
    private static final int GLASS_TINT_BLUE_INDEX = 13;
    private static final int GLASS_TINT_ALPHA_INDEX = 14;
    private static final int CLASSIC_SHADE_ALPHA = 0x40;

    private final Paint fallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float cornerRadius;
    private int maxMaterialSize;
    private boolean nativeMaterialApplied;
    private String materialStyle = MaterialStyle.DEFAULT;
    private String materialBackgroundMode = MaterialBackgroundMode.DEFAULT;

    /** 使用系统界面的窗口上下文创建材质视图。 */
    public FaceIslandAppLockMaterialView(Context context) {
        super(context);
        fallbackPaint.setColor(Color.BLACK);
        // 为系统玻璃合成器提供绘制内容，沿用 PIN 玻璃层的 1/255 白色输入。
        setImageDrawable(new ColorDrawable(0x01ffffff));
        setWillNotDraw(false);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerRadius);
            }
        });
        setClipToOutline(true);
    }

    /** 更新当前几何对应的圆角，材质始终裁剪到中岛本体。 */
    public void setCornerRadius(float radius) {
        cornerRadius = Math.max(0.0f, radius);
        invalidateOutline();
        invalidate();
    }

    /** 提供展开后的主体尺寸，避免玻璃形状缓存按初始圆点尺寸建立。 */
    public void setMaxMaterialSize(int size) {
        maxMaterialSize = Math.max(1, size);
    }

    /** 附着并完成布局后应用指定系统材质，必要配置调用完成后返回成功。 */
    public boolean applyNativeMaterial(Context pluginContext, String style) {
        return applyNativeMaterial(pluginContext, style, RuntimeSettings.materialBackgroundMode());
    }

    /** 按窗口锁存的明暗选择读取配方，不受系统主题切换影响。 */
    public boolean applyNativeMaterial(Context pluginContext, String style, String backgroundMode) {
        clearMaterial();
        materialStyle = MaterialStyle.normalize(style);
        materialBackgroundMode = MaterialBackgroundMode.normalize(backgroundMode);
        boolean glass = MaterialStyle.SOFT_GLASS.equals(materialStyle);
        String stage = "CAPABILITY";
        try {
            if (!isAttachedToWindow() || getWidth() <= 0 || getHeight() <= 0) {
                throw new IllegalStateException("material view is not laid out");
            }
            ClassLoader loader = pluginContext.getClassLoader();
            Class<?> blur = Class.forName("miui.systemui.util.MiBlurCompat", true, loader);
            int configurationBlur = readConfigurationBlur();
            trace("MATERIAL_REQUEST", "configurationBlur=" + configurationBlur
                    + " loader=" + loader.getClass().getName());
            if (configurationBlur == BACKGROUND_BLUR_CLOSED) {
                trace("MATERIAL_CLOSED", "reason=BACKGROUND_DISABLED configurationBlur="
                        + configurationBlur);
                return false;
            }
            Context materialContext = backgroundContext(getContext());
            Context paletteContext = backgroundContext(pluginContext);
            int[] blend = glass ? glassBlend()
                    : classicBlend(materialContext, paletteContext);
            int blurRadius = glass ? GLASS_BACKGROUND_BLUR_RADIUS : classicBlurRadius(materialContext);
            Object backgroundStyle = glass ? Class.forName(
                    "miui.systemui.util.MiBackgroundStyle", true, loader)
                    .getField("INSTANCE").get(null) : null;
            float[] glassParams = glass ? glassParams(backgroundStyle) : null;
            stage = "PASS_WINDOW_BLUR";
            FaceIslandReflect.call(this, "setPassWindowBlurEnabled", true);
            if (glass) {
                // 排除窗口下层内容，减少投影参与玻璃采样的影响。
                applyOptionalEffect("disableMiBackgroundContainBelow", true);
            }
            stage = "VIEW_MODES";
            FaceIslandReflect.call(this, "setMiViewBlurMode", 1);
            FaceIslandReflect.call(this, "setMiBackgroundBlurMode", 1);
            FaceIslandReflect.call(this, "setMiBackgroundBlurRadius", blurRadius);
            stage = glass ? "GLASS_BLEND" : "CLASSIC_BLEND";
            // 第三个参数是颜色透明度倍率，保留配方中每层颜色各自的透明度。
            blur.getMethod("setMiBackgroundBlendColors",
                    View.class, int[].class, float.class).invoke(null, this, blend, 1.0f);
            if (glass) {
                stage = "BLOOM";
                try {
                    FaceIslandReflect.call(this, "setMiBloomStroke", bloomParams(backgroundStyle));
                } catch (Throwable error) {
                    warn("MATERIAL_OPTIONAL_ERROR", "method=setMiBloomStroke", error);
                }
                stage = "GLASS";
                FaceIslandReflect.call(this, "setMiGlassBlurRadius",
                        GLASS_SMALL_BLUR_RADIUS, GLASS_BIG_BLUR_RADIUS);
                stage = "GLASS_BOUNDS";
                float maxSize = Math.max(maxMaterialSize, Math.max(getWidth(), getHeight()));
                applyOptionalEffect("setMiGlassSdfMaxSize", maxSize, maxSize);
                stage = "GLASS_SHADER";
                FaceIslandReflect.call(this, "setMiViewMaterialType", 1);
                FaceIslandReflect.call(this, "setMiGlass", glassParams);
                trace("GLASS_RECIPE", "tintR=" + glassParams[GLASS_TINT_RED_INDEX]
                        + " tintG=" + glassParams[GLASS_TINT_GREEN_INDEX]
                        + " tintB=" + glassParams[GLASS_TINT_BLUE_INDEX]
                        + " tintAlpha=" + glassParams[GLASS_TINT_ALPHA_INDEX]);
            } else {
                applyOptionalEffect("setMiViewMaterialType", 0);
            }

            nativeMaterialApplied = true;
            invalidate();
            trace("MATERIAL_APPLIED", "completion=CALLS_FINISHED radius=" + blurRadius
                    + " configurationBlur=" + configurationBlur);
        } catch (Throwable error) {
            clearMaterial();
            warn("MATERIAL_FALLBACK", "stage=" + stage, error);
            return false;
        }
        traceMaterialState(glass);
        return true;
    }

    private int readConfigurationBlur() {
        try {
            return FaceIslandReflect.number(FaceIslandReflect.optionalField(
                    getContext().getResources().getConfiguration(), "blur"), 0);
        } catch (Throwable error) {
            warn("MATERIAL_CONFIG_UNKNOWN", "继续尝试实际材质调用", error);
            return 0;
        }
    }

    private void applyOptionalEffect(String method, Object... arguments) {
        try {
            FaceIslandReflect.call(this, method, arguments);
        } catch (Throwable error) {
            warn("MATERIAL_OPTIONAL_ERROR", "method=" + method, error);
        }
    }

    /** 清理本视图所有原生效果，部分接口缺失时继续释放其余状态。 */
    public void clearMaterial() {
        nativeMaterialApplied = false;
        resetEffect("setPassWindowBlurEnabled", false);
        resetEffect("disableMiBackgroundContainBelow", false);
        resetEffect("setMiViewBlurMode", 0);
        resetEffect("setMiBackgroundBlurMode", 0);
        resetEffect("setMiBackgroundBlurRadius", 0);
        resetEffect("clearMiBackgroundBlendColor");
        resetEffect("setMiBloomStroke", new float[BLOOM_PARAM_COUNT]);
        resetEffect("setMiGlass", new float[0]);
        resetEffect("setMiGlassBlurRadius", 0, 0);
        resetEffect("setMiGlassSdfMaxSize", 0.0f, 0.0f);
        resetEffect("setMiViewMaterialType", 0);
        invalidate();
    }

    private void resetEffect(String method, Object... arguments) {
        try {
            FaceIslandReflect.call(this, method, arguments);
        } catch (NoSuchMethodException ignored) {
            // 缺少该接口的系统不会留下对应的材质状态。
        } catch (Throwable error) {
            trace("MATERIAL_CLEAR_ERROR", "method=" + method + " error=" + error);
        }
    }

    private float[] glassParams(Object backgroundStyle) throws Exception {
        Object token = FaceIslandReflect.call(backgroundStyle, "getDEFAULT_GLASS_TOKEN");
        Object params = FaceIslandReflect.call(token, "getToBionicsParams");
        if (!(params instanceof float[]) || ((float[]) params).length != GLASS_SHADER_PARAM_COUNT) {
            throw new IllegalStateException("default glass parameters unavailable");
        }
        // 在模块副本中调整 PIN 亮度映射和深色玻璃自身的着色。
        float[] copy = ((float[]) params).clone();
        copy[LUMINANCE_AMOUNT_INDEX] = 0.14f;
        if (isDarkBackground()) {
            copy[GLASS_TINT_RED_INDEX] = Color.red(DARK_GLASS_TINT) / 255.0f;
            copy[GLASS_TINT_GREEN_INDEX] = Color.green(DARK_GLASS_TINT) / 255.0f;
            copy[GLASS_TINT_BLUE_INDEX] = Color.blue(DARK_GLASS_TINT) / 255.0f;
            copy[GLASS_TINT_ALPHA_INDEX] = Color.alpha(DARK_GLASS_TINT) / 255.0f;
        }
        return copy;
    }

    private static float[] bloomParams(Object backgroundStyle) throws Exception {
        Object params = FaceIslandReflect.call(backgroundStyle, "getObtainBloomStrokeParams");
        if (!(params instanceof float[]) || ((float[]) params).length != BLOOM_PARAM_COUNT) {
            throw new IllegalStateException("default bloom parameters unavailable");
        }
        return ((float[]) params).clone();
    }

    private int[] glassBlend() {
        if (isDarkBackground()) {
            // 减弱白色混色并加强深色染色，让暗色主体与玻璃高光形成层次。
            return new int[] { DARK_GLASS_WHITE_TINT, 101, DARK_GLASS_TINT, 3 };
        }
        return new int[] { 0x23ffffff, 101 };
    }

    private int[] classicBlend(Context materialContext, Context pluginContext) {
        if (!isDarkBackground()) {
            // 降低控制中心首层灰染色，少量白色提亮，中岛继续透出壁纸色块。
            Resources resources = materialContext.getResources();
            int id = resources.getIdentifier("shade_blend_colors", "array", SYSTEM_UI_PACKAGE);
            if (id == 0) throw new Resources.NotFoundException("shade_blend_colors");
            int[] colors = resources.getIntArray(id);
            if (colors.length == 0 || colors.length % 2 != 0) {
                throw new IllegalStateException("control center blend parameters unavailable");
            }
            int[] blend = new int[colors.length + 2];
            System.arraycopy(colors, 0, blend, 0, colors.length);
            int gray = colors[0];
            blend[0] = Color.argb(Math.min(Color.alpha(gray), LIGHT_FROST_SHADE_ALPHA),
                    Color.red(gray), Color.green(gray), Color.blue(gray));
            blend[colors.length] = LIGHT_FROST_WHITE_TINT;
            blend[colors.length + 1] = 3;
            return blend;
        }
        Resources resources = pluginContext.getResources();
        int shade = blendColor(resources, pluginContext, "island_element_blend_shade_color_3");
        return new int[] {
                blendColor(resources, pluginContext, "island_element_blend_shade_color_1"), 100,
                blendColor(resources, pluginContext, "island_element_blend_shade_color_2"), 106,
                Color.argb(CLASSIC_SHADE_ALPHA,
                        Color.red(shade), Color.green(shade), Color.blue(shade)), 3
        };
    }

    private int classicBlurRadius(Context materialContext) {
        if (isDarkBackground()) return DARK_FROST_BLUR_RADIUS;
        Resources resources = materialContext.getResources();
        // 当前框架 View 模糊半径接口接受 0 到 400px。
        return Math.min(400, Math.max(1,
                Math.round(LIGHT_FROST_BLUR_RADIUS_DP * resources.getDisplayMetrics().density)));
    }

    private boolean isDarkBackground() {
        return MaterialBackgroundMode.DARK.equals(materialBackgroundMode);
    }

    private Context backgroundContext(Context context) {
        Configuration configuration = new Configuration(context.getResources().getConfiguration());
        configuration.uiMode = (configuration.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | (isDarkBackground() ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        return context.createConfigurationContext(configuration);
    }

    private static int blendColor(Resources resources, Context context, String name) {
        int id = resources.getIdentifier(name, "color", PLUGIN_PACKAGE);
        if (id == 0) throw new Resources.NotFoundException(name);
        return resources.getColor(id, context.getTheme());
    }

    private void traceMaterialState(boolean glass) {
        try {
            if (!RuntimeSettings.diagnosticEnabled()) return;
            String state = "backgroundMode=" + readEffectState("getMiBackgroundBlurMode")
                    + " viewMode=" + readEffectState("getMiViewBlurMode")
                    + " radius=" + readEffectState("getMiBackgroundBlurRadius")
                    + " passBlur=" + readEffectState("getPassWindowBlurEnabled")
                    + " materialType=" + FaceIslandReflect.optionalField(this, "mMaterialType")
                    + " blend=" + readEffectState("getMiBackgroundBlendColors");
            if (glass) {
                state += " smallRadius=" + FaceIslandReflect.optionalField(this, "mGlassSmallRadius")
                        + " bigRadius=" + FaceIslandReflect.optionalField(this, "mGlassBigRadius")
                        + " excludeBelow=" + FaceIslandReflect.optionalField(
                                this, "mDisableBackgroundContainBelow");
            }
            trace("MATERIAL_STATE", state);
        } catch (Throwable error) {
            // 观测失败不撤销已经完成的材质配置。
            warn("MATERIAL_STATE_UNAVAILABLE", "读取诊断状态失败", error);
        }
    }

    private Object readEffectState(String method) {
        try {
            return FaceIslandReflect.call(this, method);
        } catch (Throwable error) {
            return "unavailable(" + error.getClass().getSimpleName() + ")";
        }
    }

    private void warn(String stage, String detail, Throwable error) {
        Throwable cause = error instanceof InvocationTargetException
                && error.getCause() != null ? error.getCause() : error;
        // 失败原因始终进入系统日志，便于关闭诊断时仍能定位回退。
        Log.w(TAG, "stage=" + stage + " style=" + materialStyle
                + " background=" + materialBackgroundMode + " " + detail, cause);
        com.leon.superisland.module.RuntimeSettings.persistError(TAG,
                "stage=" + stage + " style=" + materialStyle + " background=" + materialBackgroundMode + " " + detail, cause);
        trace(stage, detail + " error=" + cause);
    }

    private void trace(String stage, String detail) {
        FaceIslandRuntimeTrace.nativeFaceBridge(stage, null, this, null,
                "style=" + materialStyle + " background=" + materialBackgroundMode
                        + " width=" + getWidth() + " height=" + getHeight()
                        + " " + detail);
    }

    @Override
    protected void onDetachedFromWindow() {
        clearMaterial();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!nativeMaterialApplied) {
            canvas.drawRoundRect(0.0f, 0.0f, getWidth(), getHeight(),
                    cornerRadius, cornerRadius, fallbackPaint);
        }
    }
}
