package com.android.systemui.faceisland;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import com.leon.superisland.settings.FaceAnimationMode;
import com.leon.superisland.module.RuntimeSettings;
import com.leon.superisland.settings.MaterialStyle;
import com.leon.superisland.settings.MaterialBackgroundMode;
import com.leon.superisland.settings.MiddleIslandSize;
import java.util.Objects;
import java.lang.reflect.Method;
import java.util.function.Consumer;
import java.util.function.BiConsumer;

/** 负责预览前景组件、材质与动画的生命周期。 */
final class FaceIslandSettingsPreviewScene extends FrameLayout {
    private final Context plugin;
    private final Bundle configuration;
    private final Consumer<String> status;
    private final FaceIslandAppLockMaterialView material;
    private final FaceIslandMiddleFaceView smile;
    private final FaceIslandSettingsPreviewOwner owner;
    private final FrameLayout middle;
    private final FrameLayout superIsland;
    private final View superArtwork;
    private final int superTop, superHeight, superTargetWidth;
    private final float[] cutoutBounds;
    private final float expandedOffset, expandedCorner;
    private float superCorner;
    private GradientDrawable superBackground;
    private final boolean check;
    private final boolean dynamicLoop;
    private final boolean reduceMotion;
    private final boolean lockPreview;
    private final boolean sizePreview;
    private final boolean collapsePreview;
    private FaceIslandSettingsPreviewCollapsePlayback playback;
    private BiConsumer<String, String> phaseCallback;
    private final boolean modeHandoff;
    private final boolean middleOnly;
    private final boolean autoCollapse;
    private final float density;
    private FaceIslandMiddleGeometry geometry;
    private float middleShadowAlpha = 1f;
    private ValueAnimator entryAnimator;
    private ValueAnimator superVisibilityAnimator;
    private float entryProgress = 1f;
    private float exitElapsed = -1f;
    private boolean exitHandsOff;
    private String currentStatus;
    private View lottie;
    private ValueAnimator exitAnimator;
    private boolean disposed;
    private long sceneGeneration;
    private Animator.AnimatorListener lottieResultListener;
    private android.view.ViewTreeObserver.OnPreDrawListener resultDrawListener;
    private android.view.ViewTreeObserver resultCommitObserver;
    private Runnable resultCommitCallback;
    private final Handler animation = new Handler(Looper.getMainLooper());
    private android.view.ViewTreeObserver.OnPreDrawListener readyListener;

    /** 与中岛窗口保持同一套 dynamicLoop 定格参数。 */
    private static final long LOOP_SETTLE_MS = 280L;
    private static final long LOOP_DIM_MS = 160L;
    private static final float LOOP_FACE_PEAK = 23f / 60f;
    private static final float LOOP_FINGERPRINT_PEAK = 29f / 60f;

    FaceIslandSettingsPreviewScene(Context context, Bundle configuration, int width, int height,
            Consumer<String> status) throws Exception {
        super(scaledContext(context, width));
        this.configuration = new Bundle(configuration);
        this.status = status;
        reduceMotion = configuration.getBoolean("reduceMotion");
        lockPreview = "lock".equals(configuration.getString("focus"));
        sizePreview = "middle_size".equals(configuration.getString("focus"));
        collapsePreview = "collapse".equals(configuration.getString("focus"));
        plugin = context.createPackageContext("miui.systemui.plugin",
                Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY)
                .createConfigurationContext(getResources().getConfiguration());
        float scale = width / (float) context.getResources().getDisplayMetrics().widthPixels;
        density = context.getResources().getDisplayMetrics().density * scale;
        geometry = new FaceIslandMiddleGeometry(density,
                configuration.getInt("middleScalePercent", MiddleIslandSize.DEFAULT_PERCENT));
        int faceSize = geometry.expandedSize;
        check = "check".equals(configuration.getString("glyph"));
        dynamicLoop = RuntimeSettings.isDynamicLoopGlyphMode(configuration.getString("glyph"));
        middle = new FrameLayout(context);
        middle.setElevation(geometry.shadowElevation);
        LayoutParams middlePosition = new LayoutParams(faceSize, faceSize, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        middlePosition.topMargin = geometry.expandedTop;
        addView(middle, middlePosition);
        int screenWidth = configuration.getInt("screenWidth", 0);
        boolean hasCutout = configuration.getBoolean("hasCutout")
                && configuration.getInt("cutoutRight") > configuration.getInt("cutoutLeft");
        float holeOffset = hasCutout && screenWidth > 0
                ? ((configuration.getInt("cutoutLeft") + configuration.getInt("cutoutRight")) / 2f
                    - screenWidth / 2f) * width / screenWidth : 0f;
        middle.setTranslationX(holeOffset);
        expandedOffset = holeOffset;
        expandedCorner = 20 * density;
        superCorner = expandedCorner;
        cutoutBounds = FaceIslandSettingsPreviewCutoutView.drawingBounds(context, configuration, width);
        material = new FaceIslandAppLockMaterialView(getContext());
        material.setCornerRadius(geometry.expandedCornerRadius);
        // 实时放大前先为原生玻璃缓存准备完整边界。
        material.setMaxMaterialSize(sizePreview
                ? new FaceIslandMiddleGeometry(density, MiddleIslandSize.MAX_PERCENT).expandedSize : faceSize);
        middle.addView(material, new LayoutParams(-1, -1));
        middle.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(),
                        geometry.cornerRadiusFor(view.getWidth()));
                outline.setAlpha(middleShadowAlpha * material.getAlpha());
            }
        });
        // 对勾档先探测安全中心素材；缺任何一份就退回纯代码绘制，不在预览里建空动画。
        boolean checkFallback = check && !dynamicLoop && !lockPreview && !canReadCheckResources(context);
        smile = dynamicLoop || lockPreview || (check && !checkFallback) ? null
                : new FaceIslandMiddleFaceView(context, faceSize,
                reduceMotion && !collapsePreview ? FaceIslandMiddleSnapshot.result(true) : FaceIslandMiddleSnapshot.scanning(),
                checkFallback);
        if (smile != null) middle.addView(smile, new LayoutParams(-1, -1));
        else if (!lockPreview) {
            lottie = FaceIslandAppLockStyleWindow.createLottieView(plugin, "");
            if (lottie instanceof ImageView) ((ImageView) lottie).setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            middle.addView(lottie, new LayoutParams(-1, -1));
        }
        owner = new FaceIslandSettingsPreviewOwner(check, dynamicLoop, reduceMotion,
                configuration.getString("lockStyle"), lockPreview);
        middleOnly = !lockPreview && FaceAnimationMode.MIDDLE_ONLY.equals(configuration.getString("mode"));
        autoCollapse = configuration.getBoolean("middleOnlyAutoCollapse", true);
        boolean combined = !lockPreview && FaceAnimationMode.MIDDLE_PLUS_SUPER.equals(configuration.getString("mode"));
        modeHandoff = combined && (sizePreview || collapsePreview || "mode".equals(configuration.getString("focus")));
        superHeight = Math.max(1, Math.round(34 * density));
        int cameraCenter = configuration.getInt("cameraCenterY", 0);
        superTop = cameraCenter > 0 ? Math.max(0, Math.round(cameraCenter * scale - superHeight / 2f))
                : Math.round(5 * density);
        if (middleOnly) {
            superIsland = null;
            superArtwork = null;
            superTargetWidth = 0;
        } else {
            FaceIslandHostView host = new FaceIslandHostView(context, owner, 1L, true);
            superIsland = new FrameLayout(context);
            superBackground = new GradientDrawable();
            superBackground.setColor(Color.BLACK);
            superBackground.setCornerRadius(superCorner);
            superIsland.setBackground(superBackground);
            int percent = Math.max(80, Math.min(140, configuration.getInt("widthPercent", 100)));
            Object nativeContent = FaceIslandController.get().currentPluginContent();
            try { nativeContent = FaceIslandReflect.call(nativeContent, "real"); }
            catch (Throwable error) { FaceIslandErrorLog.error("读取插件真实内容失败", error); }
            int nativeWidth = FaceIslandReflect.number(FaceIslandReflect.optionalField(nativeContent, "bigIslandViewWidth"), 0);
            if (nativeWidth <= 0) nativeWidth = Math.round(158 * context.getResources().getDisplayMetrics().density);
            superTargetWidth = Math.max(1, Math.round(nativeWidth * scale * percent / 100f));
            LayoutParams superPosition = new LayoutParams(superTargetWidth, superHeight, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            superPosition.topMargin = superTop;
            addView(superIsland, superPosition);
            superIsland.setTranslationX(holeOffset);
            superArtwork = host.createTopView(plugin, superIsland, false, false);
            superIsland.setClipToOutline(true);
            superIsland.setAlpha(combined ? 0f : 1f);
        }
        middle.setVisibility(combined || middleOnly ? VISIBLE : GONE);
        setClipChildren(false);
    }

    /** 预览阶段只检查能不能读到安全中心素材，不解析 JSON 结构。 */
    private static boolean canReadCheckResources(Context context) {
        try {
            return readable(FaceIslandAppLockStyleWindow.readModuleRaw(context, "applock_face_start"))
                    && readable(FaceIslandAppLockStyleWindow.readModuleRaw(context, "applock_face_success_scan"))
                    && readable(FaceIslandAppLockStyleWindow.readModuleRaw(context, "applock_face_error"));
        } catch (Throwable error) {
            FaceIslandErrorLog.probe("预览读取安全中心素材失败，改用纯代码绘制", error);
            return false;
        }
    }

    private static boolean readable(String json) {
        return json != null && !json.trim().isEmpty();
    }

    /** 原生模板中的 dp 与预览壁纸采用相同缩放比例。 */
    private static Context scaledContext(Context context, int width) {
        Configuration configuration = new Configuration(context.getResources().getConfiguration());
        float scale = width / (float) context.getResources().getDisplayMetrics().widthPixels;
        configuration.densityDpi = Math.max(1, Math.round(configuration.densityDpi * scale));
        return context.createConfigurationContext(configuration);
    }

    /** 返回完全展开后的稳定触摸范围，避免动画过程中打断手势。 */
    void getSuperTouchBounds(float[] out) {
        if (superIsland == null) {
            java.util.Arrays.fill(out, 0f);
            return;
        }
        float left = (getWidth() - superTargetWidth) / 2f + expandedOffset;
        out[0] = left;
        out[1] = superTop;
        out[2] = left + superTargetWidth;
        out[3] = superTop + superHeight;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        readyListener = () -> {
            if (getWidth() == 0 || getHeight() == 0) return true;
            getViewTreeObserver().removeOnPreDrawListener(readyListener);
            readyListener = null;
            if (disposed) return true;
            boolean applied = middle.getVisibility() != VISIBLE || material.applyNativeMaterial(plugin,
                MaterialStyle.normalize(configuration.getString("material")),
                MaterialBackgroundMode.normalize(configuration.getString("background")));
            if (applied && middle.getVisibility() == VISIBLE) {
                // 嵌入画面内的壁纸属于同一视图树，允许原生材质采样下方内容。
                try {
                    FaceIslandReflect.call(material, "setPassWindowBlurEnabled", false);
                    FaceIslandReflect.call(material, "disableMiBackgroundContainBelow", false);
                } catch (Throwable error) { applied = false; }
            }
            // 与正式中岛一致，通透玻璃使用较轻投影，避免边缘形成深色方框。
            middleShadowAlpha = applied && MaterialStyle.SOFT_GLASS.equals(
                    MaterialStyle.normalize(configuration.getString("material"))) ? .20f : 1f;
            middle.invalidateOutline();
            reportStatus(applied ? "原生组件预览" : "原生材质不可用，当前显示兼容背景");
            if (collapsePreview) {
                playback = new FaceIslandSettingsPreviewCollapsePlayback(
                        !"failure".equals(configuration.getString("previewResult")),
                        "after_desktop".equals(configuration.getString("collapseMode")),
                        (int) Math.max(0L, Math.min(5000L, configuration.getLong("desktopExitHoldMs", 0L))),
                        (int) Math.max(0L, Math.min(5000L, configuration.getLong("lockscreen_success_hold_ms", 0L))),
                        middleOnly, this::onPlaybackPhase);
                playback.start();
                return true;
            }
            emitPhase("scanning", "正在识别");
            // 锁头演示由可见绘制帧启动，独立于中岛的交接和收回计时。
            if (lockPreview) {
                if (reduceMotion) emitPhase("success", "识别成功");
                else animation.postDelayed(() -> emitPhase("success", "识别成功"), 1250L);
                return true;
            }
            if (sizePreview) {
                if (reduceMotion) { showStaticMiddle(); emitPhase("success", "识别成功"); }
                else if (configuration.getInt("replay", 0) != 0) startSizeReplay();
                else startScanning();
                return true;
            }
            if (reduceMotion) {
                emitPhase("success", "识别成功");
                if (modeHandoff) {
                    middle.setVisibility(GONE);
                    superIsland.setAlpha(1f);
                    owner.refreshRenderers();
                    return true;
                }
                if (smile != null) smile.start();
                else {
                    playResource(dynamicLoop ? FaceIslandSuccessAsset.forSource(false)
                            : "applock_face_success_scan", false);
                    try {
                        FaceIslandReflect.call(lottie, "pauseAnimation");
                        FaceIslandReflect.call(lottie, "setProgress", dynamicLoop ? LOOP_FACE_PEAK : 1f);
                    } catch (Throwable error) {
                        FaceIslandErrorLog.error("预览定格成功帧失败", error);
                    }
                }
                if (middleOnly && autoCollapse) animation.postDelayed(this::collapseMiddleOnly, 1000L);
                return true;
            }
            if (smile != null) smile.start();
            else playResource(scanResource(), true);
            final long run = sceneGeneration;
            animation.postDelayed(() -> {
                if (disposed || run != sceneGeneration) return;
                emitPhase("success", "识别成功");
                playMiddleResult(true, () -> {
                    if (modeHandoff) startExit(true, null);
                    else if (middleOnly && autoCollapse) collapseMiddleOnly();
                });
            }, 1250L);
            return true;
        };
        getViewTreeObserver().addOnPreDrawListener(readyListener);
    }

    /** 仅中岛预览只收起自身，不创建或交接超级岛。 */
    private void collapseMiddleOnly() {
        startExit(false, null);
    }

    /** 按正式中岛的尺寸、位置和交接时间播放收回动画。 */
    private void startExit(boolean handoffSuper, Runnable onEnd) {
        if (disposed || exitAnimator != null) return;
        if (smile != null) smile.pause();
        if (lottie != null) {
            try { FaceIslandReflect.call(lottie, "cancelAnimation"); }
            catch (Throwable error) { FaceIslandErrorLog.error("预览退场取消动画失败", error); }
        }
        final View glyph = smile != null ? smile : lottie;
        exitHandsOff = handoffSuper;
        exitElapsed = 0f;
        if (reduceMotion) {
            middle.setVisibility(GONE);
            if (handoffSuper) {
                applySuperGeometry(superTargetWidth, superHeight, superTop, expandedOffset, expandedCorner);
                superIsland.setAlpha(1f);
                superArtwork.setAlpha(1f);
                owner.refreshRenderers();
            }
            if (onEnd != null) onEnd.run();
            return;
        }
        if (handoffSuper) {
            applySuperGeometry(Math.min(superHeight, superTargetWidth), superHeight, superTop,
                    expandedOffset, expandedCorner);
            superArtwork.setAlpha(0f);
        }
        final long duration = handoffSuper ? Math.max(FaceIslandAppLockMotion.EXIT_DURATION_MS,
                FaceIslandAppLockMotion.LOCKSCREEN_SUPER_START_MS + FaceIslandAppLockMotion.ENTRY_DURATION_MS)
                : FaceIslandAppLockMotion.EXIT_DURATION_MS;
        exitAnimator = ValueAnimator.ofFloat(0f, 1f);
        exitAnimator.setDuration(duration);
        exitAnimator.setInterpolator(new LinearInterpolator());
        exitAnimator.addUpdateListener(value -> {
            if (disposed) return;
            float elapsed = (Float) value.getAnimatedValue() * duration;
            exitElapsed = elapsed;
            updateMiddleGeometry();
            material.setAlpha(FaceIslandAppLockMotion.exitMaterialAlpha(elapsed));
            middle.invalidateOutline();
            if (glyph != null) glyph.setAlpha(1f - FaceIslandAppLockMotion.glyphProgress(
                    Math.min(1f, elapsed / 130f), 130L));
            if (handoffSuper && elapsed >= FaceIslandAppLockMotion.LOCKSCREEN_SUPER_START_MS) {
                // 同一帧交接，防止尚未收完的玻璃和阴影从黑色超级岛外缘露出。
                middle.setAlpha(0f);
                middle.setElevation(0f);
                float expansion = FaceIslandAppLockMotion.entrySize(
                        (elapsed - FaceIslandAppLockMotion.LOCKSCREEN_SUPER_START_MS) / FaceIslandAppLockMotion.ENTRY_DURATION_MS);
                LayoutParams superPosition = (LayoutParams) superIsland.getLayoutParams();
                int startWidth = Math.min(superHeight, superTargetWidth);
                superPosition.width = Math.round(startWidth + (superTargetWidth - startWidth) * expansion);
                superIsland.setLayoutParams(superPosition);
                superIsland.setAlpha(1f);
                superArtwork.setAlpha(Math.max(0f, Math.min(1f, (expansion - 0.2f) / 0.8f)));
                owner.refreshRenderers();
            }
            if (elapsed >= FaceIslandAppLockMotion.EXIT_DURATION_MS) middle.setVisibility(GONE);
        });
        final long run = sceneGeneration;
        exitAnimator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animator) {
                if (disposed || run != sceneGeneration || exitAnimator != animator) return;
                if (handoffSuper) owner.refreshRenderers();
                if (onEnd != null) onEnd.run();
                if (sizePreview) animation.postDelayed(FaceIslandSettingsPreviewScene.this::restoreSizeScan, 600L);
            }
        });
        exitAnimator.start();
    }

    /** 同场景的尺寸候选可以直接更新，重播与外观切换走完整场景创建。 */
    boolean canUpdateMiddleSize(Bundle next) {
        if (disposed || !sizePreview) return false;
        for (String key : new String[] { "focus", "mode", "glyph", "material", "background", "lockStyle", "collapseMode", "previewResult" }) {
            if (!Objects.equals(configuration.getString(key), next.getString(key))) return false;
        }
        for (String key : new String[] { "screenWidth", "screenHeight", "rotation", "cutoutLeft", "cutoutTop", "cutoutRight", "cutoutBottom" }) {
            if (configuration.getInt(key, 0) != next.getInt(key, 0)) return false;
        }
        return configuration.getLong("desktopExitHoldMs", 0L) == next.getLong("desktopExitHoldMs", 0L)
                && configuration.getLong("lockscreen_success_hold_ms", 0L) == next.getLong("lockscreen_success_hold_ms", 0L)
                && configuration.getBoolean("hasCutout") == next.getBoolean("hasCutout")
                && configuration.getInt("replay", 0) == next.getInt("replay", 0)
                && configuration.getInt("widthPercent", 100) == next.getInt("widthPercent", 100)
                && configuration.getInt("cameraCenterY", 0) == next.getInt("cameraCenterY", 0)
                && configuration.getBoolean("reduceMotion") == next.getBoolean("reduceMotion")
                && configuration.getBoolean("middleOnlyAutoCollapse", true) == next.getBoolean("middleOnlyAutoCollapse", true);
    }

    /** 尺寸变化沿用当前图案对象和时间进度，失败时恢复上一次几何。 */
    void updateMiddleSize(int percent) {
        if (disposed) return;
        FaceIslandMiddleGeometry previous = geometry;
        geometry = new FaceIslandMiddleGeometry(density, percent);
        try {
            updateMiddleGeometry();
            configuration.putInt("middleScalePercent", MiddleIslandSize.normalize(percent));
        } catch (RuntimeException error) {
            geometry = previous;
            updateMiddleGeometry();
            throw error;
        }
    }

    private void updateMiddleGeometry() {
        int size = geometry.expandedSize;
        int top = geometry.expandedTop;
        if (entryProgress < 1f) {
            size = Math.round(geometry.dotSize + (size - geometry.dotSize)
                    * FaceIslandAppLockMotion.entrySize(entryProgress));
            top = Math.round(geometry.dotTop + (top - geometry.dotTop)
                    * FaceIslandAppLockMotion.entryPosition(entryProgress));
        } else if (exitElapsed >= 0f) {
            float progress = FaceIslandAppLockMotion.exitGeometry(exitElapsed);
            int endTop = sizePreview ? geometry.dotTop
                    : Math.round(superTop + (superHeight - geometry.dotSize) / 2f);
            size = Math.round(size + (geometry.dotSize - size) * progress);
            top = Math.round(top + (endTop - top) * progress);
        }
        LayoutParams params = (LayoutParams) middle.getLayoutParams();
        params.width = Math.max(1, size);
        params.height = params.width;
        params.topMargin = top;
        middle.setLayoutParams(params);
        material.setCornerRadius(geometry.cornerRadiusFor(params.width));
        middle.invalidateOutline();
        middle.setElevation(exitHandsOff && exitElapsed >= FaceIslandAppLockMotion.LOCKSCREEN_SUPER_START_MS
                ? 0f : geometry.shadowElevation);
    }

    private void startScanning() {
        if (smile != null) smile.start();
        else playResource(scanResource(), true);
    }

    private void showStaticMiddle() {
        if (smile != null) smile.start();
        else {
            playResource(dynamicLoop ? FaceIslandSuccessAsset.forSource(false)
                    : "applock_face_success_scan", false);
            try {
                FaceIslandReflect.call(lottie, "pauseAnimation");
                FaceIslandReflect.call(lottie, "setProgress", dynamicLoop ? LOOP_FACE_PEAK : 1f);
            } catch (Throwable error) {
                FaceIslandErrorLog.error("预览结果定格失败", error);
            }
        }
    }

    private void startSizeReplay() {
        startScanning();
        entryProgress = 0f;
        entryAnimator = ValueAnimator.ofFloat(0f, 1f);
        entryAnimator.setDuration(FaceIslandAppLockMotion.ENTRY_DURATION_MS);
        entryAnimator.setInterpolator(new LinearInterpolator());
        entryAnimator.addUpdateListener(value -> {
            if (disposed) return;
            entryProgress = (Float) value.getAnimatedValue();
            updateMiddleGeometry();
            View glyph = smile != null ? smile : lottie;
            if (glyph != null) glyph.setAlpha(Math.min(1f,
                    entryProgress * FaceIslandAppLockMotion.ENTRY_DURATION_MS / 150f));
        });
        entryAnimator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animator) {
                if (disposed) return;
                entryAnimator = null;
                animation.postDelayed(FaceIslandSettingsPreviewScene.this::playSizeResult, 1250L);
            }
        });
        entryAnimator.start();
    }

    private void playSizeResult() {
        if (disposed) return;
        emitPhase("success", "识别成功");
        playMiddleResult(true, this::finishSizeResult);
    }

    private void finishSizeResult() {
        if (disposed) return;
        if (middleOnly && !autoCollapse) animation.postDelayed(this::restoreSizeScan, 600L);
        else startExit(modeHandoff, null);
    }

    private void restoreSizeScan() {
        if (disposed) return;
        exitAnimator = null;
        exitElapsed = -1f;
        exitHandsOff = false;
        middle.setVisibility(VISIBLE);
        middle.setAlpha(1f);
        material.setAlpha(1f);
        View glyph = smile != null ? smile : lottie;
        if (glyph != null) glyph.setAlpha(1f);
        if (superIsland != null) superIsland.setAlpha(0f);
        updateMiddleGeometry();
        if (smile != null) smile.restartScanning();
        else playResource(scanResource(), true);
    }

    /** 已连接场景在新请求版本下再次确认当前材质状态。 */
    void publishStatus() {
        if (!disposed && currentStatus != null) status.accept(currentStatus);
    }

    private void reportStatus(String text) {
        currentStatus = text;
        publishStatus();
    }

    /** 笑脸和对勾均以实际结果结束事件推进，异常时有界兜底。 */
    private void playMiddleResult(boolean success, Runnable onEnd) {
        final long run = sceneGeneration;
        final boolean[] finished = { false };
        Runnable done = () -> {
            if (disposed || run != sceneGeneration || finished[0]) return;
            finished[0] = true;
            removeLottieResultListener();
            if (onEnd != null) onEnd.run();
        };
        animation.postDelayed(done, 8000L);
        if (dynamicLoop && lottie != null) {
            // 循环素材不发结束事件：成功吸附到成功帧定格，失败就地压暗定格。
            removeLottieResultListener();
            String resource = FaceIslandSuccessAsset.forSource(false);
            if (reduceMotion) {
                configureResource(resource, false, 1f);
                startResource();
                freezeResource(resultProgress(resource, success));
                done.run();
            } else if (success) {
                settleResource(resultProgress(resource, true), done);
            } else {
                dimResource(done);
            }
            return;
        }
        if (smile != null) {
            if (reduceMotion) {
                smile.setStaticResult(success);
                done.run();
            } else smile.showResult(success, done);
            return;
        }
        removeLottieResultListener();
        FaceIslandMiddleSnapshot result = success
                ? FaceIslandMiddleSnapshot.successStarting(dynamicLoop, FaceIslandMiddleSnapshot.SOURCE_FACE)
                : FaceIslandMiddleSnapshot.failureStarting();
        configureResource(result.resource, false, result.speed);
        if (!reduceMotion) {
            lottieResultListener = new AnimatorListenerAdapter() {
                private boolean cancelled;
                @Override public void onAnimationCancel(Animator animator) { cancelled = true; }
                @Override public void onAnimationEnd(Animator animator) {
                    if (!cancelled) done.run();
                }
            };
            try {
                Method add = lottie.getClass().getMethod("addAnimatorListener", Animator.AnimatorListener.class);
                add.invoke(lottie, lottieResultListener);
            } catch (Throwable error) {
                FaceIslandErrorLog.error("预览动画监听注册失败", error);
                removeLottieResultListener();
            }
        }
        startResource();
        if (reduceMotion) {
            freezeResource(1f);
            done.run();
        }
    }

    private void removeLottieResultListener() {
        Animator.AnimatorListener listener = lottieResultListener;
        lottieResultListener = null;
        if (listener == null || lottie == null) return;
        try {
            Method remove = lottie.getClass().getMethod("removeAnimatorListener", Animator.AnimatorListener.class);
            remove.invoke(lottie, listener);
        } catch (Throwable error) {
            FaceIslandErrorLog.error("预览动画监听移除失败", error);
        }
    }

    private void playResource(String name, boolean repeat) {
        configureResource(name, repeat, 1f);
        startResource();
    }

    private void configureResource(String name, boolean repeat, float speed) {
        try {
            String json = FaceIslandAppLockStyleWindow.readModuleRaw(getContext(), name);
            FaceIslandReflect.call(lottie, "setAnimationFromJson", json, "settings_preview_" + name);
            FaceIslandReflect.call(lottie, "setRepeatCount", repeat ? -1 : 0);
            FaceIslandReflect.call(lottie, "setSpeed", speed);
        } catch (Throwable error) {
            FaceIslandErrorLog.error("预览动画资源加载失败", error);
            reportStatus("动画资源加载失败，" + error.getClass().getSimpleName());
        }
    }

    private void startResource() {
        try {
            FaceIslandReflect.call(lottie, "playAnimation");
        } catch (Throwable error) {
            FaceIslandErrorLog.error("预览动画播放失败", error);
            reportStatus("动画资源加载失败，" + error.getClass().getSimpleName());
        }
    }

    /** 使用既有交接曲线让超级岛完整几何在展开与挖孔之间收放。 */
    private void animateSuperVisibility(boolean show, Runnable onEnd) {
        if (superVisibilityAnimator != null) {
            ValueAnimator old = superVisibilityAnimator;
            superVisibilityAnimator = null;
            old.cancel();
        }
        LayoutParams params = (LayoutParams) superIsland.getLayoutParams();
        int startWidth = params.width, startHeight = params.height, startTop = params.topMargin;
        float startX = superIsland.getTranslationX(), startCorner = superCorner;
        float startArtworkAlpha = superArtwork.getAlpha();
        int endWidth = show ? superTargetWidth : Math.max(1, Math.round(cutoutBounds[2] - cutoutBounds[0]));
        int endHeight = show ? superHeight : Math.max(1, Math.round(cutoutBounds[3] - cutoutBounds[1]));
        int endTop = show ? superTop : Math.round(cutoutBounds[1]);
        float endX = show ? expandedOffset : (cutoutBounds[0] + cutoutBounds[2] - getWidth()) / 2f;
        float endCorner = show ? expandedCorner : (cutoutBounds[3] - cutoutBounds[1]) / 2f;
        if (reduceMotion || (show && startWidth == endWidth && startHeight == endHeight
                && startTop == endTop && startX == endX && startCorner == endCorner)) {
            applySuperGeometry(endWidth, endHeight, endTop, endX, endCorner);
            superIsland.setAlpha(show ? 1f : 0f);
            superArtwork.setAlpha(show ? 1f : 0f);
            if (show) owner.refreshRenderers();
            if (onEnd != null) onEnd.run();
            return;
        }
        if (show) superIsland.setAlpha(1f);
        superVisibilityAnimator = ValueAnimator.ofFloat(0f, 1f);
        superVisibilityAnimator.setDuration(FaceIslandAppLockMotion.ENTRY_DURATION_MS);
        superVisibilityAnimator.setInterpolator(new LinearInterpolator());
        superVisibilityAnimator.addUpdateListener(value -> {
            if (disposed) return;
            float raw = (Float) value.getAnimatedValue();
            float progress = show ? FaceIslandAppLockMotion.entrySize(raw)
                    : FaceIslandAppLockMotion.exitGeometry(raw * FaceIslandAppLockMotion.EXIT_GEOMETRY_MS);
            applySuperGeometry(Math.round(startWidth + (endWidth - startWidth) * progress),
                    Math.round(startHeight + (endHeight - startHeight) * progress),
                    Math.round(startTop + (endTop - startTop) * progress),
                    startX + (endX - startX) * progress, startCorner + (endCorner - startCorner) * progress);
            float targetArtworkAlpha = show ? 1f : 0f;
            superArtwork.setAlpha(startArtworkAlpha + (targetArtworkAlpha - startArtworkAlpha) * progress);
            if (show) owner.refreshRenderers();
            if (!show && raw >= 1f) superIsland.setAlpha(0f);
        });
        final long run = sceneGeneration;
        superVisibilityAnimator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animator) {
                if (disposed || run != sceneGeneration || superVisibilityAnimator != animator) return;
                if (show) owner.refreshRenderers();
                if (onEnd != null) onEnd.run();
            }
        });
        superVisibilityAnimator.start();
    }

    private void applySuperGeometry(int width, int height, int top, float x, float corner) {
        LayoutParams position = (LayoutParams) superIsland.getLayoutParams();
        position.width = width; position.height = height; position.topMargin = top;
        superIsland.setLayoutParams(position);
        superIsland.setTranslationX(x);
        superCorner = corner;
        superBackground.setCornerRadius(corner);
        superIsland.invalidateOutline();
    }

    private void freezeResource(float progress) {
        try { FaceIslandReflect.call(lottie, "pauseAnimation"); FaceIslandReflect.call(lottie, "setProgress", progress); }
        catch (Throwable error) { FaceIslandErrorLog.error("预览定格动画失败", error); }
    }

    /** 扫描阶段 dynamicLoop 直接播来源对应的循环素材，其余模式沿用旧继续素材。 */
    private String scanResource() {
        return dynamicLoop ? FaceIslandSuccessAsset.forSource(false) : "applock_face_start";
    }

    private float resultProgress(String resource, boolean success) {
        if (!success) return 0.45f;
        return FaceIslandSuccessAsset.FINGERPRINT_LOOP.equals(resource) ? LOOP_FINGERPRINT_PEAK : LOOP_FACE_PEAK;
    }

    private float currentProgress() {
        try {
            Object value = FaceIslandReflect.call(lottie, "getProgress");
            return value instanceof Float ? (Float) value : 0f;
        } catch (Throwable error) {
            FaceIslandErrorLog.error("读取预览动画进度失败", error);
            return 0f;
        }
    }

    /** 从当前相位减速吸附到成功帧，落定后回调，避免成功瞬间硬跳一帧。 */
    private void settleResource(float target, Runnable onEnd) {
        try { FaceIslandReflect.call(lottie, "pauseAnimation"); }
        catch (Throwable error) { FaceIslandErrorLog.error("预览吸附前暂停动画失败", error); }
        final float from = currentProgress();
        final long start = SystemClock.elapsedRealtime();
        final Runnable[] step = new Runnable[1];
        step[0] = () -> {
            if (disposed) { if (onEnd != null) onEnd.run(); return; }
            float t = Math.min(1f, (SystemClock.elapsedRealtime() - start) / (float) LOOP_SETTLE_MS);
            float inverse = 1f - t;
            setResourceProgress(from + (target - from) * (1f - inverse * inverse * inverse));
            if (t < 1f) animation.postDelayed(step[0], 16L);
            else { setResourceProgress(target); if (onEnd != null) onEnd.run(); }
        };
        step[0].run();
    }

    /** 失败就地定格并压暗，保留色相。 */
    private void dimResource(Runnable onEnd) {
        try { FaceIslandReflect.call(lottie, "pauseAnimation"); }
        catch (Throwable error) { FaceIslandErrorLog.error("预览暗化前暂停动画失败", error); }
        final long start = SystemClock.elapsedRealtime();
        final Runnable[] step = new Runnable[1];
        step[0] = () -> {
            if (disposed) { if (onEnd != null) onEnd.run(); return; }
            float t = Math.min(1f, (SystemClock.elapsedRealtime() - start) / (float) LOOP_DIM_MS);
            setResourceDim(t);
            if (t < 1f) animation.postDelayed(step[0], 16L);
            else if (onEnd != null) onEnd.run();
        };
        step[0].run();
    }

    private void setResourceProgress(float progress) {
        if (lottie == null) return;
        try { FaceIslandReflect.call(lottie, "setProgress", progress); }
        catch (Throwable error) { FaceIslandErrorLog.error("设置预览动画进度失败", error); }
    }

    private void setResourceDim(float dim) {
        if (lottie == null) return;
        ColorMatrix matrix = new ColorMatrix();
        matrix.setSaturation(1f - 0.35f * dim);
        ColorMatrix scale = new ColorMatrix();
        float brightness = 1f - 0.55f * dim;
        scale.setScale(brightness, brightness, brightness, 1f);
        matrix.postConcat(scale);
        if (lottie instanceof ImageView) ((ImageView) lottie).setColorFilter(new ColorMatrixColorFilter(matrix));
    }

    void setPhaseCallback(BiConsumer<String, String> callback) { phaseCallback = callback; }
    private void emitPhase(String phase, String label) { if (!disposed && phaseCallback != null) phaseCallback.accept(phase, label); }
    void previewTap() { if (playback != null) playback.tap(); }
    void previewSwipe() { if (playback != null) playback.swipe(); }
    /** 等结果终态绘制并提交，避免复用绘制器缓存的旧提交回调。 */
    private void awaitSuperResultFrame(long run) {
        final boolean[] finished = { false };
        final boolean[] terminalRefreshRequested = { false };
        Runnable done = () -> {
            if (disposed || playback == null || run != playback.generation() || finished[0]) return;
            finished[0] = true;
            clearSuperResultFrame();
            playback.resultComplete(run);
        };
        animation.postDelayed(done, 3000L);
        resultDrawListener = () -> {
            if (disposed || playback == null || run != playback.generation()) return true;
            FaceIslandSnapshot snapshot = owner.snapshot();
            int terminal = snapshot.faceSuccess ? FaceIslandMotion.PHASE_SUCCESS_HOLD : FaceIslandMotion.PHASE_IDLE;
            if (snapshot.frame.phase != terminal) {
                owner.refreshRenderers();
                return true;
            }
            if (!terminalRefreshRequested[0]) {
                terminalRefreshRequested[0] = true;
                owner.refreshRenderers();
                return true;
            }
            getViewTreeObserver().removeOnPreDrawListener(resultDrawListener);
            resultDrawListener = null;
            if (android.os.Build.VERSION.SDK_INT >= 29 && isHardwareAccelerated()) {
                resultCommitObserver = getViewTreeObserver();
                resultCommitCallback = done;
                resultCommitObserver.registerFrameCommitCallback(done);
            } else {
                postOnAnimation(done);
            }
            return true;
        };
        getViewTreeObserver().addOnPreDrawListener(resultDrawListener);
        owner.refreshRenderers();
        invalidate();
    }

    private void clearSuperResultFrame() {
        if (resultDrawListener != null && getViewTreeObserver().isAlive()) {
            getViewTreeObserver().removeOnPreDrawListener(resultDrawListener);
        }
        resultDrawListener = null;
        if (resultCommitObserver != null && resultCommitObserver.isAlive() && resultCommitCallback != null) {
            resultCommitObserver.unregisterFrameCommitCallback(resultCommitCallback);
        }
        resultCommitObserver = null;
        resultCommitCallback = null;
    }

    private void onPlaybackPhase(String phase, String label) {
        if (disposed) return;
        owner.previewPhase(phase);
        emitPhase(phase, label);
        if ("scanning".equals(phase)) {
            sceneGeneration++;
            removeLottieResultListener();
            clearSuperResultFrame();
            if (exitAnimator != null) {
                ValueAnimator old = exitAnimator;
                exitAnimator = null;
                old.cancel();
            }
            exitElapsed = -1f; exitHandsOff = false;
            if (middleOnly || modeHandoff) {
                middle.setVisibility(VISIBLE); middle.setAlpha(1f); material.setAlpha(1f);
                View glyph = smile != null ? smile : lottie;
                if (glyph != null) glyph.setAlpha(1f);
                updateMiddleGeometry();
                if (smile != null) {
                    smile.restartScanning();
                    if (!reduceMotion) smile.start();
                    else smile.pause();
                } else {
                    playResource(scanResource(), !reduceMotion);
                    if (reduceMotion) freezeResource(0f);
                }
                if (superIsland != null) superIsland.setAlpha(0f);
            } else if (superIsland != null) animateSuperVisibility(true, null);
        } else if ("success".equals(phase) || "failure".equals(phase)) {
            boolean success = "success".equals(phase);
            long run = playback.generation();
            if (middleOnly || modeHandoff) {
                playMiddleResult(success, () -> {
                    if (!playback.awaitingResult(run)) return;
                    if (modeHandoff) startExit(true, () -> awaitSuperResultFrame(run));
                    else playback.resultComplete(run);
                });
            } else if (superIsland != null) awaitSuperResultFrame(run);
        } else if ("collapsing".equals(phase)) {
            long run = playback.generation();
            if (middleOnly) startExit(false, () -> playback.collapseComplete(run));
            else if (superIsland != null) animateSuperVisibility(false, () -> playback.collapseComplete(run));
        } else if ("manual_open".equals(phase) && superIsland != null) {
            animateSuperVisibility(true, null);
        }
    }

    void dispose() {
        if (disposed) return;
        disposed = true;
        sceneGeneration++;
        removeLottieResultListener();
        clearSuperResultFrame();
        if (playback != null) playback.dispose();
        phaseCallback = null;
        animation.removeCallbacksAndMessages(null);
        if (readyListener != null && getViewTreeObserver().isAlive()) getViewTreeObserver().removeOnPreDrawListener(readyListener);
        readyListener = null;
        if (entryAnimator != null) entryAnimator.cancel();
        entryAnimator = null;
        if (exitAnimator != null) exitAnimator.cancel();
        exitAnimator = null;
        if (superVisibilityAnimator != null) superVisibilityAnimator.cancel();
        superVisibilityAnimator = null;
        middle.animate().cancel();
        if (superIsland != null) superIsland.animate().cancel();
        material.clearMaterial();
        if (smile != null) smile.dispose();
        if (lottie != null) {
            try { FaceIslandReflect.call(lottie, "cancelAnimation"); }
            catch (Throwable error) { FaceIslandErrorLog.error("预览释放时取消动画失败", error); }
        }
        owner.dispose();
    }

}
