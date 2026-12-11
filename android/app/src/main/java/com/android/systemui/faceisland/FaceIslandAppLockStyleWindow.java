package com.android.systemui.faceisland;

import android.animation.Animator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Outline;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.SystemClock;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.leon.superisland.module.RuntimeSettings;
import com.leon.superisland.settings.MaterialStyle;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.Map;

/** 在 SystemUI 中承载应用锁黑色方形人脸视觉规格。 */
public final class FaceIslandAppLockStyleWindow extends FrameLayout {
    private static final String PLUGIN_PACKAGE = "miui.systemui.plugin";
    private static final String MODULE_PACKAGE = "com.leon.superisland";
    /** 运行期素材来源：用户设备自带的安全中心，不随模块分发。 */
    private static final String SECURITY_CENTER_PACKAGE = "com.miui.securitycenter";
    /** 解析后的动画 JSON 只留一份，避免每次锁屏重复解包安全中心 APK。 */
    private static final Map<String, String> RAW_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long ENTRY_FACE_FADE_MS = 150L;
    private static final long ENTRY_FIRST_FRAME_TIMEOUT_MS = 200L;
    private static final long ENTRY_FRAME_COMMIT_TIMEOUT_MS = 48L;
    private static final long EXIT_FACE_FADE_MS = 130L;
    // 新旧人脸层重叠三帧，确保切换瞬间不会出现空白帧。
    private static final long RESULT_OVERLAP_MS = 48L;
    private static final float SUCCESS_ANIMATION_SPEED = 1.5f;
    private static final float SUCCESS_BREATH_SPEED = 1.5f;
    private static final float LOOP_ANIMATION_SPEED = 1.0f;
    private static final long LOOP_CYCLE_MS = 1000L;
    private static final long LOOP_SETTLE_MS = 280L;
    private static final long LOOP_DIM_MS = 160L;
    private static final float LOOP_FACE_PEAK = 23f / 60f;
    private static final float LOOP_FINGERPRINT_PEAK = 29f / 60f;
    private static final int LOOP_SCAN = 0;
    private static final int LOOP_SETTLE = 1;
    private static final int LOOP_DIM = 2;
    private static final int LOOP_FROZEN = 3;
    // 扫描素材取自设备本机安全中心的 raw/face_start。
    private static final String SCAN_RESOURCE = "applock_face_start";
    // 成功态取自安全中心 raw/face_success。
    private static final String SUCCESS_RESOURCE = "applock_face_success_scan";
    // 成功态回退：同一份 face_success，运行期把 scan 图层透明度置 0。
    private static final String SUCCESS_FALLBACK_RESOURCE = "applock_face_success_overlay";
    // 状态栏子面板高于锁屏主窗口，低于超级岛使用的 TYPE_KEYGUARD_DIALOG。
    private static final int TYPE_STATUS_BAR_SUB_PANEL = 2017;
    // WindowManager 隐藏私有标志：与组件窗口相同的可信覆盖层。
    private static final int PRIVATE_FLAG_TRUSTED_OVERLAY = 0x20000000;

    private final WindowManager windowManager;
    private final WindowManager.LayoutParams windowParams;
    private final FrameLayout island;
    private final FrameLayout faceAnimationLayer;
    private final FaceIslandAppLockGlyphEffect glyphEffect;
    private final FaceIslandMiddleTouch middleTouch;
    private final FaceIslandMiddleFaceView smileView;
    private String currentAnimationResource = SCAN_RESOURCE;
    private boolean currentAnimationLooping = true;
    private boolean playOnEntry = true;
    private float restoredProgress;
    private final boolean dynamicLoopGlyph;
    private long loopOriginMs = -1L;
    private int loopState = LOOP_SCAN;
    private long loopStepStartedAt = -1L;
    private float loopFromProgress;
    private float loopToProgress;
    private float loopDim;
    private boolean loopCompositionLoaded;
    private Runnable loopStepEndCallback;
    private final Runnable loopTicker = new Runnable() {
        @Override
        public void run() {
            tickLoop();
        }
    };
    private View lottie;
    private View retiringLottie;
    private View preparedSuccessLottie;
    private String preparedSuccessJson;
    private final FaceIslandMiddleGeometry geometry;
    private final int entryDotSize;
    private final int faceSize;
    private final int faceTop;
    private final int shadowPadding;
    private final int rootHeight;
    private final FaceIslandAppLockMaterialView materialView;
    private final Context systemUiContext;
    private final Context pluginContext;
    private final String materialStyle;
    private final String materialBackgroundMode;
    private ViewTreeObserver.OnPreDrawListener materialReadyListener;
    private ViewTreeObserver entryCommitObserver;
    private Runnable entryCommitCallback;
    private Runnable entryFrameFallback;
    private Runnable entryTimeout;
    private Runnable entryReadyCallback;
    private Runnable entryExpandedCallback;
    private ViewTreeObserver exitCommitObserver;
    private Runnable exitCommitCallback;
    private Runnable exitFrameFallback;
    private Animator.AnimatorListener animatorListener;
    private Animator.AnimatorListener breathBoundaryListener;
    private View acceleratedBreathView;
    private float originalBreathSpeed;
    private ValueAnimator geometryAnimator;
    private ValueAnimator faceFadeAnimator;
    private Runnable breathWaitTask;
    private long breathWaitToken;
    private Runnable retireTask;
    private Runnable superStartCallback;
    private long superStartAtMs;
    private Runnable exitEndCallback;
    private boolean exitAnimationCanceled;
    private boolean exiting;
    private boolean attached;
    private boolean entryStarted;
    private int currentGeometryWidth;
    private float islandCornerRadius;
    private float islandShadowAlpha = 1.0f;
    private long entryAttachedAt;
    private long exitStartedAt;
    private long exitGeneration;
    private Runnable frameCommitHandler;
    private Runnable hardwareCommitCallback;
    private ViewTreeObserver hardwareCommitObserver;

    private FaceIslandAppLockStyleWindow(Context systemUiContext, String animationJson,
            boolean checkGlyphMode, FaceIslandMiddleSnapshot snapshot)
            throws Exception {
        super(createWindowContext(systemUiContext));
        this.systemUiContext = systemUiContext;
        materialStyle = RuntimeSettings.materialStyle();
        materialBackgroundMode = RuntimeSettings.materialBackgroundMode();
        Context windowContext = getContext();
        float density = windowContext.getResources().getDisplayMetrics().density;
        pluginContext = windowContext.createPackageContext(
                PLUGIN_PACKAGE,
                Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
        dynamicLoopGlyph = RuntimeSettings.isDynamicLoopGlyphMode();
        boolean lottieGlyph = dynamicLoopGlyph || (checkGlyphMode && animationJson != null);
        lottie = lottieGlyph ? createLottieView(pluginContext, animationJson) : null;
        geometry = new FaceIslandMiddleGeometry(density, RuntimeSettings.middleScalePercent());
        entryDotSize = geometry.dotSize;
        faceSize = geometry.expandedSize;
        // 对勾档拿不到安全中心素材时退回纯代码绘制，FaceIslandArtwork 已有绿色对勾矢量。
        smileView = lottieGlyph ? null
                : new FaceIslandMiddleFaceView(windowContext, faceSize, snapshot, checkGlyphMode);
        faceTop = geometry.expandedTop;
        shadowPadding = geometry.shadowPadding;
        rootHeight = faceTop + faceSize + shadowPadding;
        islandCornerRadius = entryDotSize / 2.0f;
        windowManager = (WindowManager) windowContext.getSystemService(Context.WINDOW_SERVICE);
        if (windowManager == null) throw new IllegalStateException("WindowManager unavailable");

        setClipChildren(false);
        setClipToPadding(false);
        island = new FrameLayout(windowContext);
        island.setClipChildren(false);
        island.setClipToPadding(false);
        materialView = new FaceIslandAppLockMaterialView(windowContext);
        materialView.setMaxMaterialSize(faceSize);
        materialView.setCornerRadius(entryDotSize / 2.0f);
        island.addView(materialView, new FrameLayout.LayoutParams(
                entryDotSize, entryDotSize, Gravity.CENTER));
        island.setElevation(geometry.shadowElevation);
        island.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(),
                        islandCornerRadius);
                outline.setAlpha(islandShadowAlpha * materialView.getAlpha());
            }
        });
        island.setClipToOutline(false);
        FrameLayout.LayoutParams islandParams = new FrameLayout.LayoutParams(
                entryDotSize, entryDotSize, Gravity.TOP | Gravity.LEFT);
        islandParams.leftMargin = shadowPadding + (faceSize - entryDotSize) / 2;
        islandParams.topMargin = geometry.dotTop;
        addView(island, islandParams);

        // 扫描层与结果层共用入口透明度，快速解锁时避免新旧层亮度跳变。
        faceAnimationLayer = new FrameLayout(windowContext);
        faceAnimationLayer.setClipChildren(false);
        faceAnimationLayer.setClipToPadding(false);
        glyphEffect = new FaceIslandAppLockGlyphEffect(faceAnimationLayer);
        glyphEffect.setVisibility(0.0f);
        island.addView(faceAnimationLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (smileView != null) {
            faceAnimationLayer.addView(smileView, new FrameLayout.LayoutParams(
                    entryDotSize, entryDotSize, Gravity.CENTER));
        } else {
            if (lottie instanceof ImageView) {
                ((ImageView) lottie).setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            }
            faceAnimationLayer.addView(lottie, new FrameLayout.LayoutParams(
                    entryDotSize, entryDotSize, Gravity.CENTER));
            prewarmSuccessLottie();
        }
        // 顶层窗口为阴影预留四周空间，内部方形单独执行位移和缩放。
        windowParams = createWindowParams(faceSize + shadowPadding * 2, rootHeight);
        currentGeometryWidth = entryDotSize;
        middleTouch = new FaceIslandMiddleTouch(this, island);
    }

    /** 创建并显示一次本地中岛预览。 */
    public static FaceIslandAppLockStyleWindow show(Context systemUiContext) throws Exception {
        return showScanning(systemUiContext, RuntimeSettings.isCheckGlyphMode(), null, null);
    }

    /** 创建认证流程使用的扫描态窗口。 */
    public static FaceIslandAppLockStyleWindow showScanning(Context systemUiContext,
            Runnable onEntryReady, Runnable onEntryExpanded) throws Exception {
        return showScanning(systemUiContext, RuntimeSettings.isCheckGlyphMode(), onEntryReady, onEntryExpanded);
    }

    /** 正式认证使用本锁屏周期已经确定的图案模式。 */
    public static FaceIslandAppLockStyleWindow showScanning(Context systemUiContext, boolean checkGlyphMode,
            Runnable onEntryReady, Runnable onEntryExpanded) throws Exception {
        return showRestored(systemUiContext, checkGlyphMode, FaceIslandMiddleSnapshot.scanning(),
                onEntryReady, onEntryExpanded, null);
    }

    /** 恢复已保存素材与播放位置，窗口的展开过渡独立于人脸播放进度。 */
    static FaceIslandAppLockStyleWindow showRestored(Context context, boolean checkGlyphMode,
            FaceIslandMiddleSnapshot snapshot,
            Runnable onReady, Runnable onExpanded, Runnable onResultEnd) throws Exception {
        String json;
        if (RuntimeSettings.isDynamicLoopGlyphMode()) {
            json = readModuleRaw(context, snapshot.resource);
        } else if (checkGlyphMode) {
            json = readCheckResourcesOrNull(context, snapshot.resource);
        } else {
            json = null;
        }
        FaceIslandAppLockStyleWindow window = new FaceIslandAppLockStyleWindow(context, json, checkGlyphMode, snapshot);
        if (window.smileView != null) {
            if (!snapshot.scanningStage()) window.smileView.setResultEnd(onResultEnd);
        } else if (window.dynamicLoopGlyph) {
            // 循环素材的相位由扫描起点决定，接管播放位置，不让 Lottie 自己起播。
            window.currentAnimationResource = snapshot.resource;
            window.playOnEntry = false;
            window.restoredProgress = snapshot.scanningStage() ? 0f : snapshot.progress;
        } else {
            window.setAnimationJson(json, snapshot.looping, onResultEnd, snapshot.resource);
            window.playOnEntry = snapshot.playing;
            window.restoredProgress = snapshot.progress;
            Method speed = findMethod(window.lottie.getClass(), "setSpeed", float.class);
            if (speed != null) speed.invoke(window.lottie, snapshot.speed);
        }
        window.attach(onReady, onExpanded);
        if (window.dynamicLoopGlyph && window.lottie != null) window.applySnapshotStage(snapshot);
        return window;
    }

    /** 在手动收起前保存图案，后续收缩和淡出不会改写这份播放快照。 */
    FaceIslandMiddleSnapshot captureVisual() {
        if (smileView != null) return smileView.captureVisual();
        float speed = 1;
        boolean playing = currentAnimationLooping;
        try {
            Method getter = findMethod(lottie.getClass(), "getSpeed");
            if (getter != null) speed = ((Number) getter.invoke(lottie)).floatValue();
            getter = findMethod(lottie.getClass(), "isAnimating");
            if (getter != null) playing = currentAnimationLooping || Boolean.TRUE.equals(getter.invoke(lottie));
        } catch (Throwable error) { traceError("MIDDLE_SNAPSHOT_ERROR", error); }
        return new FaceIslandMiddleSnapshot(currentAnimationResource, animationProgress(lottie), speed,
                currentAnimationLooping, playing);
    }

    /**
     * 动态光环档的相位与超级岛同源：都从扫描起点按 1.000 s 取模，
     * 交接那 160 ms 里两边看的是同一帧。
     */
    void setLoopOrigin(long originMs) {
        if (!dynamicLoopGlyph || originMs <= 0L) return;
        loopOriginMs = originMs;
    }

    /** 循环素材只装一次合成，播放相位全交给 ticker，不能让 Lottie 自己走时间轴。 */
    private boolean ensureLoopComposition() {
        if (loopCompositionLoaded) return true;
        if (lottie == null) return false;
        String resource = FaceIslandSuccessAsset.isLoopAsset(currentAnimationResource)
                ? currentAnimationResource : FaceIslandSuccessAsset.FACE_LOOP;
        try {
            String json = readModuleRaw(systemUiContext, resource);
            if (json == null) return false;
            configureAnimation(lottie, json, false, resource);
        } catch (Exception e) {
            FaceIslandErrorLog.error("循环动画素材配置失败", e);
            return false;
        }
        currentAnimationResource = resource;
        currentAnimationLooping = false;
        loopCompositionLoaded = true;
        return true;
    }

    private void applySnapshotStage(FaceIslandMiddleSnapshot snapshot) {
        if (snapshot.scanningStage()) startLoop();
        else if (snapshot.successStage()) freezeAtPeak();
        else freezeDimmed();
    }

    private void startLoop() {
        if (!dynamicLoopGlyph || lottie == null) return;
        if (!ensureLoopComposition()) return;
        if (loopOriginMs <= 0L) loopOriginMs = SystemClock.elapsedRealtime();
        loopState = LOOP_SCAN;
        loopStepEndCallback = null;
        setProgress(lottie, loopPhase(SystemClock.elapsedRealtime()));
        setDim(0f);
        removeCallbacks(loopTicker);
        postOnAnimation(loopTicker);
    }

    /** 定格在成功帧，不再重绘。 */
    private void freezeAtPeak() {
        if (!dynamicLoopGlyph || lottie == null) return;
        if (!ensureLoopComposition()) return;
        removeCallbacks(loopTicker);
        loopState = LOOP_FROZEN;
        loopStepEndCallback = null;
        setProgress(lottie, loopPeakProgress());
        setDim(0f);
    }

    private void freezeDimmed() {
        if (!dynamicLoopGlyph || lottie == null) return;
        if (!ensureLoopComposition()) return;
        removeCallbacks(loopTicker);
        loopState = LOOP_FROZEN;
        loopStepEndCallback = null;
        setDim(1f);
    }

    /** 成功后从当前相位减速吸附到成功帧；失败时停在当前帧并压暗。 */
    private void settleLoop(boolean success, Runnable onEnd) {
        if (!dynamicLoopGlyph || lottie == null || !ensureLoopComposition()) {
            if (onEnd != null) onEnd.run();
            return;
        }
        loopFromProgress = Math.max(0f, animationProgress(lottie));
        loopToProgress = success ? loopPeakProgress() : loopFromProgress;
        loopStepStartedAt = SystemClock.elapsedRealtime();
        loopState = success ? LOOP_SETTLE : LOOP_DIM;
        loopStepEndCallback = onEnd;
        removeCallbacks(loopTicker);
        postOnAnimation(loopTicker);
    }

    private void tickLoop() {
        View target = lottie;
        if (!dynamicLoopGlyph || target == null) return;
        long now = SystemClock.elapsedRealtime();
        if (loopState == LOOP_SCAN) {
            setProgress(target, loopPhase(now));
            postOnAnimation(loopTicker);
            return;
        }
        if (loopState != LOOP_SETTLE && loopState != LOOP_DIM) return;
        boolean settle = loopState == LOOP_SETTLE;
        long duration = settle ? LOOP_SETTLE_MS : LOOP_DIM_MS;
        float raw = Math.min(1f, (now - loopStepStartedAt) / (float) duration);
        if (settle) {
            float inverse = 1f - raw;
            float eased = 1f - inverse * inverse * inverse;
            setProgress(target, loopFromProgress + (loopToProgress - loopFromProgress) * eased);
        } else {
            setDim(raw);
        }
        if (raw < 1f) {
            postOnAnimation(loopTicker);
            return;
        }
        if (settle) setProgress(target, loopToProgress);
        else setDim(1f);
        loopState = LOOP_FROZEN;
        Runnable end = loopStepEndCallback;
        loopStepEndCallback = null;
        if (end != null) end.run();
    }

    private float loopPeakProgress() {
        return FaceIslandSuccessAsset.FINGERPRINT_LOOP.equals(currentAnimationResource)
                ? LOOP_FINGERPRINT_PEAK : LOOP_FACE_PEAK;
    }

    private float loopPhase(long now) {
        if (loopOriginMs <= 0L) return 0f;
        return ((now - loopOriginMs) % LOOP_CYCLE_MS) / (float) LOOP_CYCLE_MS;
    }

    private static void setProgress(View view, float progress) {
        try {
            Method method = findMethod(view.getClass(), "setProgress", float.class);
            if (method != null) method.invoke(view, Math.max(0f, Math.min(1f, progress)));
        } catch (Throwable error) {
            FaceIslandErrorLog.error("设置循环动画进度失败", error);
        }
    }

    /** 失败态整体压暗，色相保持不变。 */
    private void setDim(float dim) {
        View target = lottie;
        if (target == null) return;
        try {
            Method method = findMethod(target.getClass(), "setColorFilter", ColorFilter.class);
            if (method == null) return;
            method.invoke(target, dim <= 0.001f ? null : new ColorMatrixColorFilter(loopDimMatrix(dim)));
        } catch (Throwable error) {
            FaceIslandErrorLog.error("设置循环动画暗化失败", error);
        }
    }

    private static ColorMatrix loopDimMatrix(float dim) {
        ColorMatrix matrix = new ColorMatrix();
        matrix.setSaturation(1f - 0.35f * dim);
        ColorMatrix scale = new ColorMatrix();
        float brightness = 1f - 0.55f * dim;
        scale.setScale(brightness, brightness, brightness, 1f);
        matrix.postConcat(scale);
        return matrix;
    }

    /** 触摸接口不足时保留窗口原来的穿透行为。 */
    void setSwipeUpHandler(Runnable callback) {
        boolean enabled = callback != null && middleTouch.enable(callback);
        if (!enabled) middleTouch.disable();
        if (enabled) windowParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        else windowParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        windowParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        if (attached) windowManager.updateViewLayout(this, windowParams);
    }

    /** 在已经展开的窗口内恢复扫描，沿用当前材质和几何位置。 */
    void restartScanning() throws Exception {
        if (smileView != null) {
            smileView.restartScanning();
            return;
        }
        if (dynamicLoopGlyph) {
            loopOriginMs = SystemClock.elapsedRealtime();
            startLoop();
            return;
        }
        cancelBreathWait();
        removeAnimatorListener();
        startAnimationNow(SCAN_RESOURCE, true, null);
    }

    /** 识别停止时保留当前图案，明确结果到达后再切换内容。 */
    void pauseScanning() {
        if (smileView != null) {
            smileView.pause();
            return;
        }
        if (dynamicLoopGlyph) {
            removeCallbacks(loopTicker);
            return;
        }
        try {
            Method pause = findMethod(lottie.getClass(), "pauseAnimation");
            if (pause != null) pause.invoke(lottie);
            else cancelAnimation(lottie);
        } catch (Throwable error) {
            cancelAnimation(lottie);
            traceError("SCAN_PAUSE_ERROR", error);
        }
    }

    /** 动画结束通知缺失时固定结果末帧，避免保持期间继续播放。 */
    boolean setStaticResult(boolean success) {
        if (dynamicLoopGlyph) {
            if (success) freezeAtPeak();
            else freezeDimmed();
            return true;
        }
        try {
            if (smileView != null) {
                smileView.setStaticResult(success);
            } else {
                cancelBreathWait();
                removeAnimatorListener();
                cancelAnimation(lottie);
                String resource = success ? SUCCESS_RESOURCE : FaceIslandMiddleSnapshot.FAILURE;
                configureAnimation(lottie, readModuleRaw(systemUiContext, resource), false, resource);
                Method progress = findMethod(lottie.getClass(), "setProgress", float.class);
                if (progress == null) return false;
                progress.invoke(lottie, 1.0f);
                restoredProgress = 1.0f;
                playOnEntry = false;
                currentAnimationResource = resource;
                currentAnimationLooping = false;
            }
            return true;
        } catch (Throwable error) {
            traceError("RESULT_STATIC_ERROR", error);
            return false;
        }
    }

    /** 切换成功或失败素材，并在一次性动画结束后通知控制器。 */
    public void showResult(String resourceName, Runnable onEnd) throws Exception {
        if (smileView != null) {
            currentAnimationResource = resourceName;
            currentAnimationLooping = false;
            smileView.showResult(SUCCESS_RESOURCE.equals(resourceName)
                    || SUCCESS_FALLBACK_RESOURCE.equals(resourceName), onEnd);
            FaceIslandRuntimeTrace.nativeFaceBridge("MIDDLE_FACE_RESULT_START", null, smileView, null,
                    "resource=" + resourceName + " sharedMotion=true");
            return;
        }
        if (dynamicLoopGlyph) {
            settleLoop(FaceIslandSuccessAsset.isLoopAsset(resourceName), onEnd);
            return;
        }
        cancelBreathWait();
        removeAnimatorListener();
        if (SUCCESS_RESOURCE.equals(resourceName)) {
            try {
                waitForBreathBoundary(() -> {
                    try {
                        startAnimationNow(resourceName, false, onEnd);
                    } catch (Throwable error) {
                        traceError("SUCCESS_START_ERROR", error);
                        try {
                            startAnimationNow(SUCCESS_FALLBACK_RESOURCE, false, onEnd);
                        } catch (Throwable fallbackError) {
                            traceError("SUCCESS_FALLBACK_ERROR", fallbackError);
                            if (onEnd != null) onEnd.run();
                        }
                    }
                });
            } catch (Throwable error) {
                traceError("SUCCESS_WAIT_ERROR", error);
                cancelBreathWait();
                startAnimationNow(SUCCESS_FALLBACK_RESOURCE, false, onEnd);
            }
            return;
        }
        startAnimationNow(resourceName, false, onEnd);
    }

    private void accelerateBreathAfterSuccess() {
        View scanView = lottie;
        if (scanView == null) return;
        Method getSpeed = findMethod(scanView.getClass(), "getSpeed");
        Method setSpeed = findMethod(scanView.getClass(), "setSpeed", float.class);
        if (getSpeed == null || setSpeed == null) {
            traceError("SUCCESS_BREATH_SPEED_UNAVAILABLE", new NoSuchMethodException("Lottie speed"));
            return;
        }
        try {
            Object value = getSpeed.invoke(scanView);
            if (!(value instanceof Number)) {
                throw new IllegalStateException("Lottie speed is not numeric");
            }
            originalBreathSpeed = ((Number) value).floatValue();
            if (!Float.isFinite(originalBreathSpeed) || originalBreathSpeed <= 0.0f) {
                throw new IllegalStateException("Lottie speed is invalid");
            }
            acceleratedBreathView = scanView;
            setSpeed.invoke(scanView, SUCCESS_BREATH_SPEED);
            Object actualSpeed = getSpeed.invoke(scanView);
            if (!(actualSpeed instanceof Number)) {
                throw new IllegalStateException("Lottie speed is not numeric");
            }
            float actual = ((Number) actualSpeed).floatValue();
            if (!Float.isFinite(actual) || Math.abs(actual - SUCCESS_BREATH_SPEED) > 0.001f) {
                throw new IllegalStateException("Lottie speed did not change");
            }
            FaceIslandRuntimeTrace.nativeFaceBridge(
                    "SUCCESS_BREATH_SPEED_CONFIGURED", null, scanView, null,
                    "speed=" + actualSpeed + " original=" + originalBreathSpeed);
        } catch (Throwable error) {
            traceError("SUCCESS_BREATH_SPEED_ERROR", error);
            restoreBreathSpeed();
        }
    }

    private void restoreBreathSpeed() {
        View scanView = acceleratedBreathView;
        acceleratedBreathView = null;
        if (scanView == null) return;
        try {
            Method setSpeed = findMethod(scanView.getClass(), "setSpeed", float.class);
            if (setSpeed == null) throw new NoSuchMethodException("setSpeed");
            setSpeed.invoke(scanView, originalBreathSpeed);
        } catch (Throwable error) {
            traceError("SUCCESS_BREATH_RESTORE_ERROR", error);
        }
    }

    /** 等呼吸回到满透明度后再切换成功，避免从灰脸跳到白脸。 */
    private void waitForBreathBoundary(final Runnable action) {
        final long token = ++breathWaitToken;
        final View scanView = lottie;
        final boolean alreadyAtBoundary = isBreathBoundary(animationProgress(scanView));
        if (!alreadyAtBoundary) accelerateBreathAfterSuccess();
        final long deadline = android.os.SystemClock.uptimeMillis() + 1800L;
        breathBoundaryListener = new Animator.AnimatorListener() {
            private boolean finished;

            private void finishAtBoundary() {
                if (finished) return;
                finished = true;
                finishBreathWait(token, action);
            }

            @Override public void onAnimationStart(Animator animation) { }

            @Override public void onAnimationEnd(Animator animation) {
                finishAtBoundary();
            }

            @Override public void onAnimationCancel(Animator animation) { }

            @Override public void onAnimationRepeat(Animator animation) {
                finishAtBoundary();
            }
        };
        try {
            Method add = findMethod(scanView.getClass(),
                    "addAnimatorListener", Animator.AnimatorListener.class);
            if (add != null) add.invoke(scanView, breathBoundaryListener);
        } catch (Throwable error) {
            com.leon.superisland.module.RuntimeSettings.persistError("SuperIsland",
                    "成功动画呼吸边界监听注册失败", error);        }
        if (token != breathWaitToken) return;
        breathWaitTask = new Runnable() {
            public void run() {
                if (token != breathWaitToken) return;
                if (!attached || lottie != scanView) {
                    finishBreathWait(token, action);
                    return;
                }
                float progress = animationProgress(scanView);
                if (alreadyAtBoundary || isBreathBoundary(progress)
                        || android.os.SystemClock.uptimeMillis() >= deadline) {
                    finishBreathWait(token, action);
                    return;
                }
                postDelayed(this, 16L);
            }
        };
        postDelayed(breathWaitTask, 16L);
    }

    private static boolean isBreathBoundary(float progress) {
        return progress >= 0.0f && progress <= 1.0f
                && (progress >= 0.97f || progress <= 0.03f);
    }

    private void finishBreathWait(long token, Runnable action) {
        if (token != breathWaitToken) return;
        cancelBreathWait();
        action.run();
    }

    private void cancelBreathWait() {
        breathWaitToken++;
        if (breathWaitTask != null) removeCallbacks(breathWaitTask);
        breathWaitTask = null;
        restoreBreathSpeed();
        Animator.AnimatorListener listener = breathBoundaryListener;
        breathBoundaryListener = null;
        if (listener == null) return;
        View target = lottie;
        if (target == null) return;
        try {
            Method remove = findMethod(target.getClass(),
                    "removeAnimatorListener", Animator.AnimatorListener.class);
            if (remove != null) remove.invoke(target, listener);
        } catch (Throwable error) {
            FaceIslandErrorLog.error("移除动画监听失败", error);
        }
    }

    private static float animationProgress(View view) {
        try {
            Method method = findMethod(view.getClass(), "getProgress");
            if (method == null) return -1.0f;
            Object value = method.invoke(view);
            return value instanceof Number ? ((Number) value).floatValue() : -1.0f;
        } catch (Throwable error) {
            FaceIslandErrorLog.error("读取动画进度失败", error);
            return -1.0f;
        }
    }

    /** 执行成功或失败素材的实际切换。 */
    private void startAnimationNow(String resourceName, boolean repeat, Runnable onEnd) throws Exception {
        String animationJson = SUCCESS_RESOURCE.equals(resourceName)
                && preparedSuccessJson != null
                ? preparedSuccessJson
                : SUCCESS_RESOURCE.equals(resourceName)
                ? readSuccessAnimationJson()
                : readModuleRaw(systemUiContext, resourceName);
        View oldLottie = lottie;
        String oldResource = currentAnimationResource;
        boolean oldLooping = currentAnimationLooping;
        View resultLottie = null;
        try {
            resultLottie = takePreparedSuccess(resourceName);
            boolean prepared = resultLottie != null;
            if (resultLottie == null) {
                resultLottie = createLottieView(pluginContext, animationJson);
                if (resultLottie instanceof ImageView) {
                    ((ImageView) resultLottie).setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                }
                faceAnimationLayer.addView(resultLottie, new FrameLayout.LayoutParams(
                        Math.max(1, currentGeometryWidth),
                        Math.max(1, currentGeometryWidth), Gravity.CENTER));
            } else {
                resultLottie.setVisibility(View.VISIBLE);
            }
            updateGlyphLayout(resultLottie, Math.max(1, currentGeometryWidth));
            lottie = resultLottie;
            currentAnimationResource = resourceName;
            currentAnimationLooping = repeat;
            if (prepared) {
                // 预热视图已经完成资源解析，重复 setAnimationFromJson 会让画面短暂空白。
                bindAnimationEnd(resultLottie, onEnd);
                playAnimation(resultLottie);
            } else {
                String cacheKeySuffix = SUCCESS_RESOURCE.equals(resourceName)
                        ? SUCCESS_RESOURCE : resourceName;
                setAnimationJson(
                        animationJson,
                        repeat,
                        onEnd,
                        cacheKeySuffix);
            }
            replaceResultLayer(oldLottie, resultLottie);
        } catch (Throwable error) {
            lottie = oldLottie;
            currentAnimationResource = oldResource;
            currentAnimationLooping = oldLooping;
            if (resultLottie != null && resultLottie != oldLottie
                    && resultLottie.getParent() == faceAnimationLayer) {
                cancelAnimation(resultLottie);
                resultLottie.setAlpha(0.0f);
                faceAnimationLayer.removeView(resultLottie);
            }
            throw error;
        }
    }

    private static void traceError(String stage, Throwable error) {
        FaceIslandRuntimeTrace.nativeFaceBridge(
                stage, null, null, null, "error=" + error);
    }

    /** 关闭窗口并结束本轮图案播放和扫描缓存。 */
    public void dismiss() {
        setFrameCommitHandler(null);
        middleTouch.disable();
        if (smileView != null) smileView.dispose();
        cancelBreathWait();
        removeCallbacksAndMessages();
        cancelEntryStart();
        exitGeneration++;
        cancelExitFrameWait();
        cancelMaterialApplication();
        if (!attached) return;
        materialView.clearMaterial();
        attached = false;
        cancelGeometryAnimator();
        cancelFaceFadeAnimator();
        glyphEffect.clear();
        removeAnimatorListener();
        cancelAnimation(lottie);
        cancelAnimation(retiringLottie);
        cancelAnimation(preparedSuccessLottie);
        retiringLottie = null;
        try {
            windowManager.removeViewImmediate(this);
        } catch (Throwable error) {
            com.leon.superisland.module.RuntimeSettings.persistError("SuperIsland",
                    "应用锁风格窗口移除失败", error);
        }
    }

    /** 仅在当前窗口真正提交硬件帧后通知应用锁视觉接管。 */
    public void setFrameCommitHandler(Runnable callback) {
        if (hardwareCommitObserver != null && hardwareCommitObserver.isAlive()
                && hardwareCommitCallback != null && Build.VERSION.SDK_INT >= 29) {
            hardwareCommitObserver.unregisterFrameCommitCallback(hardwareCommitCallback);
        }
        hardwareCommitObserver = null;
        hardwareCommitCallback = null;
        frameCommitHandler = callback;
        if (callback != null) invalidate();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (frameCommitHandler == null || hardwareCommitCallback != null
                || !canvas.isHardwareAccelerated() || Build.VERSION.SDK_INT < 29) return;
        Runnable expected = frameCommitHandler;
        hardwareCommitObserver = getViewTreeObserver();
        hardwareCommitCallback = () -> post(() -> {
            if (!attached || frameCommitHandler != expected) return;
            frameCommitHandler = null;
            hardwareCommitCallback = null;
            hardwareCommitObserver = null;
            expected.run();
        });
        hardwareCommitObserver.registerFrameCommitCallback(hardwareCommitCallback);
    }

    private void attach(Runnable onEntryReady, Runnable onEntryExpanded) {
        if (attached) return;
        windowManager.addView(this, windowParams);
        attached = true;
        entryAttachedAt = SystemClock.uptimeMillis();
        entryReadyCallback = onEntryReady;
        entryExpandedCallback = onEntryExpanded;
        entryTimeout = () -> beginEntry("LAYOUT_TIMEOUT");
        postDelayed(entryTimeout, ENTRY_FIRST_FRAME_TIMEOUT_MS);
        applyMaterialBeforeDraw();
        if (lottie != null) lottie.setAlpha(1.0f);
    }

    /** 首次有效布局完成后、绘制前应用本轮锁定的材质。 */
    private void applyMaterialBeforeDraw() {
        cancelMaterialApplication();
        materialReadyListener = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (!attached) {
                    cancelMaterialApplication();
                    return true;
                }
                if (materialView.getWidth() <= 0 || materialView.getHeight() <= 0) return true;
                cancelMaterialApplication();
                applyMaterial();
                awaitEntryFrame();
                return true;
            }
        };
        materialView.getViewTreeObserver().addOnPreDrawListener(materialReadyListener);
    }

    private void applyMaterial() {
        boolean applied = materialView.applyNativeMaterial(pluginContext, materialStyle, materialBackgroundMode);
        glyphEffect.prepare(pluginContext, applied);
        // 通透玻璃的投影随材质减弱，避免形成不透明方块的暗色边框。
        islandShadowAlpha = applied && MaterialStyle.SOFT_GLASS.equals(materialStyle)
                ? 0.20f : 1.0f;
        island.invalidateOutline();
    }

    @Override
    protected void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (attached && materialView.getWidth() > 0 && materialView.getHeight() > 0) {
            applyMaterial();
        }
    }

    private void cancelMaterialApplication() {
        if (materialReadyListener == null) return;
        ViewTreeObserver observer = materialView.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(materialReadyListener);
        materialReadyListener = null;
    }

    /** 等待材质完成布局后的第一帧提交，缺少回调时保持有界等待。 */
    private void awaitEntryFrame() {
        if (!attached || entryStarted || exiting) return;
        try {
            if (Build.VERSION.SDK_INT >= 29 && isHardwareAccelerated()) {
                entryCommitObserver = getViewTreeObserver();
                entryCommitCallback = () -> post(() -> beginEntry("FRAME_COMMIT"));
                entryCommitObserver.registerFrameCommitCallback(entryCommitCallback);
                entryFrameFallback = () -> beginEntry("COMMIT_TIMEOUT");
                postDelayed(entryFrameFallback, ENTRY_FRAME_COMMIT_TIMEOUT_MS);
                return;
            }
        } catch (Throwable error) {
            traceError("ENTRY_FRAME_REGISTER_ERROR", error);
        }
        entryFrameFallback = () -> beginEntry("DRAW_FALLBACK");
        post(entryFrameFallback);
    }

    /** 当入场回调缺失时继续既有入场，不代替硬件首帧通知。 */
    boolean forceEntry() {
        beginEntry("CONTROLLER_WATCHDOG");
        return entryStarted && attached && !exiting;
    }

    private void beginEntry(String reason) {
        if (!attached || entryStarted || exiting) return;
        entryStarted = true;
        clearEntryFrameWait();
        FaceIslandRuntimeTrace.nativeFaceBridge("LOCAL_ENTRY_FIRST_FRAME", null, null, null,
                "reason=" + reason + " waitMs=" + (SystemClock.uptimeMillis() - entryAttachedAt));
        try {
            if (smileView != null) {
                smileView.start();
            } else {
                Method progress = findMethod(lottie.getClass(), "setProgress", float.class);
                if (progress != null) progress.invoke(lottie, restoredProgress);
                if (playOnEntry) {
                    Method resume = findMethod(lottie.getClass(), "resumeAnimation");
                    if (resume != null) resume.invoke(lottie);
                    else playAnimation(lottie);
                }
            }
            animateEntry();
        } catch (Throwable error) {
            traceError("ENTRY_ANIMATION_ERROR", error);
            updateGeometry(faceSize, faceTop);
            glyphEffect.setVisibility(1.0f);
            notifyEntryExpanded();
        }
        Runnable callback = entryReadyCallback;
        entryReadyCallback = null;
        if (callback != null) callback.run();
    }

    private void clearEntryFrameWait() {
        if (entryTimeout != null) removeCallbacks(entryTimeout);
        if (entryFrameFallback != null) removeCallbacks(entryFrameFallback);
        entryTimeout = null;
        entryFrameFallback = null;
        if (Build.VERSION.SDK_INT >= 29 && entryCommitObserver != null
                && entryCommitObserver.isAlive() && entryCommitCallback != null) {
            try {
                entryCommitObserver.unregisterFrameCommitCallback(entryCommitCallback);
            } catch (Throwable error) {
                FaceIslandErrorLog.error("入口帧回调注销失败", error);
            }
        }
        entryCommitObserver = null;
        entryCommitCallback = null;
    }

    private void cancelEntryStart() {
        entryStarted = true;
        clearEntryFrameWait();
        entryReadyCallback = null;
        entryExpandedCallback = null;
    }

    private void notifyEntryExpanded() {
        Runnable callback = entryExpandedCallback;
        entryExpandedCallback = null;
        // 动画可能因系统动画缩放为零而同步结束，先让首帧就绪通知返回。
        if (callback != null) post(callback);
    }

    /** 播放视频中的小圆点、圆形到方形的进入动画。 */
    private void animateEntry() {
        cancelGeometryAnimator();
        glyphEffect.setVisibility(0.0f);
        animateFaceAlpha(1.0f, ENTRY_FACE_FADE_MS);
        geometryAnimator = ValueAnimator.ofFloat(0.0f, 1.0f);
        geometryAnimator.setDuration(FaceIslandAppLockMotion.ENTRY_DURATION_MS);
        geometryAnimator.setInterpolator(new LinearInterpolator());
        geometryAnimator.addUpdateListener(value -> updateEntryGeometry(
                (Float) value.getAnimatedValue()));
        geometryAnimator.addListener(new Animator.AnimatorListener() {
            private boolean canceled;

            @Override public void onAnimationStart(Animator animation) { }
            @Override public void onAnimationEnd(Animator animation) {
                if (canceled) return;
                notifyEntryExpanded();
            }
            @Override public void onAnimationCancel(Animator animation) {
                canceled = true;
            }
            @Override public void onAnimationRepeat(Animator animation) { }
        });
        geometryAnimator.start();
    }

    /** 人脸图案按原生内容显隐曲线淡入淡出，并同步自身模糊。 */
    private void animateFaceAlpha(float target, long durationMs) {
        cancelFaceFadeAnimator();
        final float startAlpha = faceAnimationLayer.getAlpha();
        faceFadeAnimator = ValueAnimator.ofFloat(0.0f, 1.0f);
        faceFadeAnimator.setDuration(durationMs);
        faceFadeAnimator.setInterpolator(new LinearInterpolator());
        faceFadeAnimator.addUpdateListener(value -> {
            float progress = FaceIslandAppLockMotion.glyphProgress(
                    (Float) value.getAnimatedValue(), durationMs);
            glyphEffect.setVisibility(startAlpha + (target - startAlpha) * progress);
        });
        faceFadeAnimator.start();
    }

    /** 在成功动画结束后播放方形中岛的收起和上移。 */
    public void startExit(Runnable onSuperStart, Runnable onExitEnd) {
        animateExit(onSuperStart, onExitEnd, FaceIslandAppLockMotion.SUPER_START_MS);
    }

    /** 使用宿主指定的交接时点，收缩和透明帧回收共用原有生命周期。 */
    public void startExit(Runnable onSuperStart, Runnable onExitEnd, long superStartMs) {
        animateExit(onSuperStart, onExitEnd, superStartMs);
    }

    /** 普通收起只结束人脸窗口，接管期间保留当前画面作为过渡。 */
    public void startClose(Runnable onExitEnd) {
        animateExit(null, onExitEnd, FaceIslandAppLockMotion.SUPER_START_MS);
    }

    /** 普通停止后收到真实成功时，从当前尺寸和透明度恢复同一窗口。 */
    void resumeAfterClose(Runnable onExpanded) throws Exception {
        if (!attached) throw new IllegalStateException("中岛窗口已移除");
        exitGeneration++;
        cancelExitFrameWait();
        removeCallbacksAndMessages();
        cancelGeometryAnimator();
        exiting = false;
        entryExpandedCallback = onExpanded;
        final int startWidth = currentGeometryWidth;
        final int startTop = ((FrameLayout.LayoutParams) island.getLayoutParams()).topMargin;
        final float startAlpha = materialView.getAlpha();
        if (materialView.getVisibility() != View.VISIBLE) {
            materialView.setVisibility(View.VISIBLE);
            applyMaterial();
        }
        island.setElevation(geometry.shadowElevation);
        if (smileView != null) {
            smileView.start();
        } else {
            Method resume = findMethod(lottie.getClass(), "resumeAnimation");
            if (resume != null) resume.invoke(lottie);
            else playAnimation(lottie);
        }
        animateFaceAlpha(1.0f, ENTRY_FACE_FADE_MS);
        if (startWidth == faceSize && startTop == faceTop && startAlpha == 1.0f) {
            notifyEntryExpanded();
            return;
        }
        geometryAnimator = ValueAnimator.ofFloat(0.0f, 1.0f);
        geometryAnimator.setDuration(FaceIslandAppLockMotion.ENTRY_DURATION_MS);
        geometryAnimator.setInterpolator(new LinearInterpolator());
        geometryAnimator.addUpdateListener(value -> {
            float progress = (Float) value.getAnimatedValue();
            updateGeometry(lerp(startWidth, faceSize, FaceIslandAppLockMotion.entrySize(progress)),
                    lerp(startTop, faceTop, FaceIslandAppLockMotion.entryPosition(progress)));
            materialView.setAlpha(startAlpha + (1.0f - startAlpha) * progress);
            island.invalidateOutline();
        });
        geometryAnimator.addListener(new Animator.AnimatorListener() {
            private boolean canceled;
            @Override public void onAnimationStart(Animator animation) { }
            @Override public void onAnimationEnd(Animator animation) {
                if (!canceled) notifyEntryExpanded();
            }
            @Override public void onAnimationCancel(Animator animation) { canceled = true; }
            @Override public void onAnimationRepeat(Animator animation) { }
        });
        geometryAnimator.start();
    }

    /** 熄屏时接续已有收起进度，移交完成回调并撤销成功交接。 */
    public void startSleepClose(Runnable onExitEnd) {
        animateExit(null, onExitEnd, FaceIslandAppLockMotion.SUPER_START_MS);
    }

    /** 设备开始休眠时交互标志会提前变化，绘制资格以实际显示屏状态为准。 */
    public boolean isDisplayOn() {
        Display display = getDisplay();
        return attached && display != null && display.getState() == Display.STATE_ON;
    }

    private void animateExit(Runnable onSuperStart, Runnable onExitEnd, long superStartMs) {
        setSwipeUpHandler(null);
        if (!attached) {
            if (onExitEnd != null) onExitEnd.run();
            return;
        }
        superStartAtMs = Math.max(0L, Math.min(FaceIslandAppLockMotion.EXIT_GEOMETRY_MS, superStartMs));
        if (exiting) {
            // 接管与熄屏只替换本次结束通知，接续正在进行的收缩或末帧等待。
            superStartCallback = onSuperStart;
            exitEndCallback = onExitEnd;
            return;
        }
        cancelEntryStart();
        cancelBreathWait();
        removeAnimatorListener();
        removeCallbacksAndMessages();
        if (smileView != null) smileView.pause();
        cancelAnimation(lottie);
        cancelAnimation(retiringLottie);
        cancelAnimation(preparedSuccessLottie);
        cancelGeometryAnimator();
        final int exitStartWidth = currentGeometryWidth;
        final int exitStartTop = ((FrameLayout.LayoutParams) island.getLayoutParams()).topMargin;
        final float startMaterialAlpha = materialView.getAlpha();
        animateFaceAlpha(0.0f, EXIT_FACE_FADE_MS);
        superStartCallback = onSuperStart;
        exitEndCallback = onExitEnd;
        exitAnimationCanceled = false;
        exiting = true;
        exitGeneration++;
        exitStartedAt = SystemClock.uptimeMillis();
        geometryAnimator = ValueAnimator.ofFloat(0.0f, 1.0f);
        geometryAnimator.setDuration(FaceIslandAppLockMotion.EXIT_DURATION_MS);
        geometryAnimator.setInterpolator(new LinearInterpolator());
        geometryAnimator.addUpdateListener(value -> {
            float elapsed = (Float) value.getAnimatedValue() * FaceIslandAppLockMotion.EXIT_DURATION_MS;
            float progress = FaceIslandAppLockMotion.exitGeometry(elapsed);
            updateGeometry(lerp(exitStartWidth, geometry.dotSize, progress),
                    lerp(exitStartTop, geometry.dotTop, progress));
            materialView.setAlpha(startMaterialAlpha * FaceIslandAppLockMotion.exitMaterialAlpha(elapsed));
            island.invalidateOutline();
            if (elapsed >= superStartAtMs) {
                notifySuperStart("EXIT_SHRINK");
            }
        });
        geometryAnimator.addListener(new Animator.AnimatorListener() {
            @Override public void onAnimationStart(Animator animation) { }

            @Override public void onAnimationEnd(Animator animation) {
                if (exitAnimationCanceled || !attached) return;
                awaitInvisibleExitFrame();
            }

            @Override public void onAnimationCancel(Animator animation) {
                exitAnimationCanceled = true;
                exiting = false;
            }

            @Override public void onAnimationRepeat(Animator animation) { }
        });
        geometryAnimator.start();
    }

    /** 完整淡出后等待透明帧提交，再回收位于超级岛下方的本地窗口。 */
    private void awaitInvisibleExitFrame() {
        final long generation = exitGeneration;
        glyphEffect.setVisibility(0.0f);
        materialView.setAlpha(0.0f);
        materialView.setVisibility(View.INVISIBLE);
        materialView.clearMaterial();
        island.setElevation(0.0f);
        try {
            if (Build.VERSION.SDK_INT >= 29 && isHardwareAccelerated()) {
                exitCommitObserver = getViewTreeObserver();
                exitCommitCallback = () -> post(() -> completeExit(generation, "FRAME_COMMIT"));
                exitCommitObserver.registerFrameCommitCallback(exitCommitCallback);
            }
        } catch (Throwable error) {
            traceError("EXIT_FRAME_REGISTER_ERROR", error);
        }
        exitFrameFallback = () -> completeExit(generation, "FRAME_FALLBACK");
        postDelayed(exitFrameFallback, ENTRY_FRAME_COMMIT_TIMEOUT_MS);
        invalidate();
    }

    private void completeExit(long generation, String reason) {
        if (!attached || !exiting || generation != exitGeneration) return;
        exiting = false;
        cancelExitFrameWait();
        FaceIslandRuntimeTrace.nativeFaceBridge("LOCAL_AUTH_EXIT_INVISIBLE", null, null, null,
                "reason=" + reason + " elapsedMs=" + (SystemClock.uptimeMillis() - exitStartedAt));
        Runnable finished = exitEndCallback;
        exitEndCallback = null;
        try {
            notifySuperStart("EXIT_END_FALLBACK");
        } finally {
            if (finished != null) finished.run();
        }
    }

    /** 每轮只交接一次，取消或接管会清除尚未执行的通知。 */
    private void notifySuperStart(String reason) {
        Runnable callback = superStartCallback;
        superStartCallback = null;
        if (callback == null) return;
        FaceIslandRuntimeTrace.nativeFaceBridge("LOCAL_SUPER_START", null, null, null,
                "reason=" + reason + " elapsedMs=" + (SystemClock.uptimeMillis() - exitStartedAt));
        try {
            callback.run();
        } catch (Throwable error) {
            traceError("LOCAL_SUPER_START_ERROR", error);
        }
    }

    private void cancelExitFrameWait() {
        if (exitFrameFallback != null) removeCallbacks(exitFrameFallback);
        exitFrameFallback = null;
        if (Build.VERSION.SDK_INT >= 29 && exitCommitObserver != null
                && exitCommitObserver.isAlive() && exitCommitCallback != null) {
            try { exitCommitObserver.unregisterFrameCommitCallback(exitCommitCallback); }
            catch (Throwable error) {
                FaceIslandErrorLog.error("退场帧回调注销失败", error);
            }
        }
        exitCommitObserver = null;
        exitCommitCallback = null;
    }

    /** 调度兜底包含系统动画缩放、末帧等待及清理余量。 */
    public static long exitWatchdogMs() {
        float scale = Math.max(1.0f, ValueAnimator.getDurationScale());
        return Math.max(750L, Math.round(FaceIslandAppLockMotion.EXIT_DURATION_MS * scale) + 250L);
    }

    private void setAnimationJson(
            String json,
            boolean repeat,
            final Runnable onEnd,
            String cacheKeySuffix)
            throws Exception {
        configureAnimation(lottie, json, repeat, cacheKeySuffix);
        currentAnimationResource = cacheKeySuffix;
        currentAnimationLooping = repeat;
        bindAnimationEnd(lottie, onEnd);
        if (attached) playAnimation(lottie);
    }

    /** 给已配置好的 Lottie 绑定一次性结束回调。 */
    private void bindAnimationEnd(View target, final Runnable onEnd) throws Exception {
        if (onEnd == null) return;
        animatorListener = new Animator.AnimatorListener() {
            private boolean finished;

            @Override public void onAnimationStart(Animator animation) { }

            @Override public void onAnimationEnd(Animator animation) {
                if (finished) return;
                finished = true;
                onEnd.run();
            }

            @Override public void onAnimationCancel(Animator animation) { }

            @Override public void onAnimationRepeat(Animator animation) { }
        };
        Method add = findMethod(target.getClass(),
                "addAnimatorListener", Animator.AnimatorListener.class);
        if (add != null) add.invoke(target, animatorListener);
    }

    /** 只配置 Lottie，不在预热阶段启动播放。 */
    private static void configureAnimation(
            View target,
            String json,
            boolean repeat,
            String cacheKeySuffix)
            throws Exception {
        Method setAnimation = findMethod(target.getClass(),
                "setAnimationFromJson", String.class, String.class);
        String cacheKey = "face_recognition_local_" + cacheKeySuffix;
        if (setAnimation != null) {
            setAnimation.invoke(target, json, cacheKey);
        } else {
            Method fallback = findMethod(target.getClass(),
                    "setAnimationFromJson", String.class);
            if (fallback == null) throw new NoSuchMethodException("setAnimationFromJson");
            fallback.invoke(target, json);
        }
        Method repeatCount = findMethod(target.getClass(), "setRepeatCount", int.class);
        if (repeatCount != null) repeatCount.invoke(target, repeat ? -1 : 0);
        boolean loopAsset = FaceIslandSuccessAsset.isLoopAsset(cacheKeySuffix);
        if (SUCCESS_RESOURCE.equals(cacheKeySuffix)
                || SUCCESS_FALLBACK_RESOURCE.equals(cacheKeySuffix)
                || loopAsset) {
            Method setSpeed = findMethod(target.getClass(), "setSpeed", float.class);
            if (setSpeed == null) {
                traceError("SUCCESS_SPEED_UNAVAILABLE", new NoSuchMethodException("setSpeed"));
            } else {
                try {
                    setSpeed.invoke(target, loopAsset ? LOOP_ANIMATION_SPEED : SUCCESS_ANIMATION_SPEED);
                    Method getSpeed = findMethod(target.getClass(), "getSpeed");
                    Object speed = getSpeed == null ? "unavailable" : getSpeed.invoke(target);
                    FaceIslandRuntimeTrace.nativeFaceBridge(
                            "SUCCESS_SPEED_CONFIGURED", null, target, null,
                            "resource=" + cacheKeySuffix + " speed=" + speed);
                } catch (Throwable error) {
                    traceError("SUCCESS_SPEED_ERROR", error);
                }
            }
        }
    }

    /** 提前解析成功态资源，避免认证成功回调中创建 Lottie 视图。 */
    private void prewarmSuccessLottie() {
        try {
            preparedSuccessJson = readSuccessAnimationJson();
            preparedSuccessLottie = createLottieView(pluginContext, preparedSuccessJson);
            if (preparedSuccessLottie instanceof ImageView) {
                ((ImageView) preparedSuccessLottie)
                        .setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            }
            configureAnimation(
                    preparedSuccessLottie,
                    preparedSuccessJson,
                    false,
                    SUCCESS_RESOURCE);
            preparedSuccessLottie.setAlpha(0.0f);
            preparedSuccessLottie.setVisibility(View.INVISIBLE);
            faceAnimationLayer.addView(preparedSuccessLottie, new FrameLayout.LayoutParams(
                    faceSize, faceSize, Gravity.CENTER));
        } catch (Throwable error) {
            traceError("SUCCESS_PREWARM_ERROR", error);
            preparedSuccessJson = null;
            preparedSuccessLottie = null;
        }
    }

    /** 读取与扫描资源同源的成功覆盖层，首帧五官与扫描态完全一致。 */
    private String readSuccessAnimationJson() throws Exception {
        return readModuleRaw(systemUiContext, SUCCESS_RESOURCE);
    }

    /** 取出已预热的成功态视图；其他资源继续走兼容回退路径。 */
    private View takePreparedSuccess(String resourceName) {
        if (!SUCCESS_RESOURCE.equals(resourceName)) return null;
        View result = preparedSuccessLottie;
        preparedSuccessLottie = null;
        return result;
    }

    /** 换入结果层，并让旧人脸层多保留两帧，避免新视图首帧未绘制时出现空白。 */
    private void replaceResultLayer(View oldLottie, View resultLottie) {
        resultLottie.setAlpha(1.0f);
        if (oldLottie == null || oldLottie == resultLottie) return;
        if (retireTask != null) removeCallbacks(retireTask);
        if (retiringLottie != null && retiringLottie != oldLottie) {
            cancelAnimation(retiringLottie);
            faceAnimationLayer.removeView(retiringLottie);
        }
        retiringLottie = oldLottie;
        retireTask = () -> {
            retireTask = null;
            View old = retiringLottie;
            retiringLottie = null;
            if (old == null) return;
            cancelAnimation(old);
            old.setAlpha(0.0f);
            if (old.getParent() == faceAnimationLayer) faceAnimationLayer.removeView(old);
        };
        postDelayed(retireTask, RESULT_OVERLAP_MS);
    }

    private void removeAnimatorListener() {
        Animator.AnimatorListener listener = animatorListener;
        animatorListener = null;
        if (listener == null) return;
        try {
            Method remove = findMethod(lottie.getClass(),
                    "removeAnimatorListener", Animator.AnimatorListener.class);
            if (remove != null) remove.invoke(lottie, listener);
        } catch (Throwable error) {
            FaceIslandErrorLog.error("移除 Lottie 动画监听失败", error);
        }
    }

    private void updateEntryGeometry(float progress) {
        updateGeometry(lerp(entryDotSize, faceSize, FaceIslandAppLockMotion.entrySize(progress)),
                lerp(geometry.dotTop, faceTop, FaceIslandAppLockMotion.entryPosition(progress)));
    }

    private static int lerp(int start, int end, float progress) {
        return Math.round(start + (end - start) * progress);
    }

    private void updateGeometry(int width, int top) {
        if (!attached) return;
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) island.getLayoutParams();
        int left = shadowPadding + (faceSize - width) / 2;
        boolean sizeChanged = params.width != width || params.height != width;
        if (sizeChanged || params.leftMargin != left || params.topMargin != top) {
            params.width = width;
            params.height = width;
            params.leftMargin = left;
            params.topMargin = top;
            island.setLayoutParams(params);
        }
        currentGeometryWidth = width;
        if (!sizeChanged) return;
        float cornerRadius = geometry.cornerRadiusFor(width);
        islandCornerRadius = cornerRadius;
        middleTouch.setRadius(cornerRadius);
        island.invalidateOutline();
        materialView.setCornerRadius(cornerRadius);
        ViewGroup.LayoutParams materialParams = materialView.getLayoutParams();
        materialParams.width = width;
        materialParams.height = width;
        materialView.setLayoutParams(materialParams);
        int glyphSize = Math.max(1, width);
        updateGlyphLayout(smileView, glyphSize);
        updateGlyphLayout(lottie, glyphSize);
        updateGlyphLayout(retiringLottie, glyphSize);
        updateGlyphLayout(preparedSuccessLottie, glyphSize);
    }

    private static void updateGlyphLayout(View view, int size) {
        if (view == null) return;
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
        if (params == null) return;
        if (params.width == size && params.height == size && params.gravity == Gravity.CENTER) return;
        params.width = size;
        params.height = size;
        params.gravity = Gravity.CENTER;
        view.setLayoutParams(params);
    }

    private void cancelGeometryAnimator() {
        if (geometryAnimator == null) return;
        geometryAnimator.cancel();
        geometryAnimator = null;
    }

    private void cancelFaceFadeAnimator() {
        if (faceFadeAnimator == null) return;
        faceFadeAnimator.cancel();
        faceFadeAnimator = null;
    }

    private void removeCallbacksAndMessages() {
        superStartCallback = null;
        exitEndCallback = null;
        if (retireTask != null) removeCallbacks(retireTask);
        retireTask = null;
    }

    private WindowManager.LayoutParams createWindowParams(int width, int height) {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                width,
                height,
                TYPE_STATUS_BAR_SUB_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                        | WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        try {
            java.lang.reflect.Field privateFlags = params.getClass()
                    .getField("privateFlags");
            privateFlags.setInt(params,
                    privateFlags.getInt(params) | PRIVATE_FLAG_TRUSTED_OVERLAY);
            java.lang.reflect.Field showForAllUsers = params.getClass()
                    .getField("showForAllUsers");
            showForAllUsers.setBoolean(params, true);
        } catch (Throwable error) {
            FaceIslandErrorLog.probe("应用锁窗口私有标志设置失败", error);
        }
        params.setTitle("SuperIslandNativeFace");
        return params;
    }

    static View createLottieView(Context pluginContext, String json) throws Exception {
        ClassLoader loader = pluginContext.getClassLoader();
        Class<?> type = Class.forName("com.airbnb.lottie.LottieAnimationView", true, loader);
        Object value = type.getConstructor(Context.class).newInstance(pluginContext);
        if (!(value instanceof View)) throw new IllegalStateException("Lottie view is not View");
        return (View) value;
    }

    private static void playAnimation(View view) {
        try {
            Method method = view.getClass().getMethod("playAnimation");
            method.invoke(view);
        } catch (Throwable error) {
            FaceIslandErrorLog.probe("应用锁动画播放失败", error);
        }
    }

    private static void cancelAnimation(View view) {
        if (view == null) return;
        try {
            Method method = view.getClass().getMethod("cancelAnimation");
            method.invoke(view);
        } catch (Throwable error) {
            FaceIslandErrorLog.probe("应用锁动画取消失败", error);
        }
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... params) {
        try {
            return type.getMethod(name, params);
        } catch (Throwable ignored) {
            // 探测性查找：方法不存在是预期结果，不记录。
            return null;
        }
    }

    /** 对勾档需要三份安全中心素材齐全；任一缺失都退回纯代码绘制。 */
    private static String readCheckResourcesOrNull(Context context, String targetResource) {
        try {
            requireNonEmpty(readModuleRaw(context, SCAN_RESOURCE));
            requireNonEmpty(readModuleRaw(context, SUCCESS_RESOURCE));
            requireNonEmpty(readModuleRaw(context, FaceIslandMiddleSnapshot.FAILURE));
            return readModuleRaw(context, targetResource);
        } catch (Throwable error) {
            FaceIslandRuntimeTrace.nativeFaceBridge("SECURITYCENTER_RAW_FALLBACK", null, null, null,
                    "error=" + error.getClass().getSimpleName());
            return null;
        }
    }

    private static void requireNonEmpty(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new IllegalStateException("security center raw resource empty");
        }
    }

    /**
     * 读取动画 JSON。
     *
     * <p>循环素材随模块分发；扫描、成功、失败三类图案在运行期从用户设备自带的安全中心读取，
     * 不把提取素材打进开源包。读取结果按名字缓存，避免每次锁屏重复解包。</p>
     */
    static String readModuleRaw(Context systemUiContext, String name) throws Exception {
        String cached = RAW_CACHE.get(name);
        if (cached != null) return cached;
        String json = FaceIslandSuccessAsset.isLoopAsset(name)
                ? readPackageRaw(systemUiContext, MODULE_PACKAGE, name)
                : readSecurityCenterRaw(systemUiContext, name);
        RAW_CACHE.putIfAbsent(name, json);
        return json;
    }

    /** 安全中心素材按逻辑资源名读取，与 APK 内的混淆文件名无关。 */
    private static String readSecurityCenterRaw(Context context, String name) throws Exception {
        if (SUCCESS_FALLBACK_RESOURCE.equals(name)) {
            // 回退版本只是隐藏顶层 scan 层，直接在内存里派生，不存第二份文件。
            return hideScanLayer(readModuleRaw(context, SUCCESS_RESOURCE));
        }
        String entry = securityCenterEntry(name);
        if (entry == null) throw new IllegalStateException("unknown raw resource: " + name);
        return readPackageRaw(context, SECURITY_CENTER_PACKAGE, entry);
    }

    private static String securityCenterEntry(String name) {
        if (SCAN_RESOURCE.equals(name)) return "face_start";
        if (SUCCESS_RESOURCE.equals(name)) return "face_success";
        if (FaceIslandMiddleSnapshot.FAILURE.equals(name)) return "face_error";
        return null;
    }

    private static String readPackageRaw(Context context, String packageName, String entryName)
            throws Exception {
        // 只读资源，不加载对方代码。
        Context packageContext = context.createPackageContext(
                packageName, Context.CONTEXT_IGNORE_SECURITY);
        int id = packageContext.getResources().getIdentifier(entryName, "raw", packageName);
        if (id == 0) throw new IllegalStateException(
                "raw resource missing: " + packageName + "/" + entryName);
        try (InputStream input = packageContext.getResources().openRawResource(id);
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
            return output.toString("UTF-8");
        }
    }

    /** 把顶层 nm 为 scan 的图层透明度置 0，等价于原先单独落盘的覆盖层。 */
    private static String hideScanLayer(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONArray layers = root.optJSONArray("layers");
        if (layers == null) return json;
        boolean changed = false;
        for (int index = 0; index < layers.length(); index++) {
            JSONObject layer = layers.optJSONObject(index);
            if (layer == null || !"scan".equals(layer.optString("nm"))) continue;
            JSONObject transform = layer.optJSONObject("ks");
            if (transform == null) continue;
            JSONObject opacity = new JSONObject();
            opacity.put("a", 0);
            opacity.put("k", 0);
            transform.put("o", opacity);
            changed = true;
        }
        return changed ? root.toString() : json;
    }

    /** 为状态栏子面板创建独立 token，保持锁屏可见并低于超级岛。 */
    private static Context createWindowContext(Context base) {
        if (Build.VERSION.SDK_INT >= 30) {
            return base.createWindowContext(TYPE_STATUS_BAR_SUB_PANEL, null);
        }
        return base;
    }

}
