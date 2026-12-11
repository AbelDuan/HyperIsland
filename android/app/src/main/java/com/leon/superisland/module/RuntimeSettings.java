package com.leon.superisland.module;

import android.content.SharedPreferences;

import com.leon.superisland.settings.FaceAnimationMode;
import com.leon.superisland.settings.LockStyle;
import com.leon.superisland.settings.LockscreenCollapseMode;
import com.leon.superisland.settings.MiddleIslandSize;
import com.leon.superisland.settings.MaterialStyle;
import com.leon.superisland.settings.MaterialBackgroundMode;
import com.leon.superisland.settings.PinLayoutConfig;

import io.github.libxposed.api.XposedModule;

import io.github.hyperisland.faceisland.FaceIslandPrefs;

/** 在 SystemUI 和系统界面组件进程中读取应用同步过来的外观设置。 */
public final class RuntimeSettings {
    private static final String FILE_NAME = "super_island_settings";
    private static final String KEY_MODULE_ENABLED = "module_enabled";
    private static final String KEY_WIDTH_PERCENT = "super_island_width_percent";
    private static final String KEY_ICON_EDGE_OFFSET_DP = "super_island_icon_edge_offset_dp";
    private static final String KEY_DEBUG_PREVIEW_ENABLED = "debug_preview_enabled";
    private static final String KEY_DEBUG_PREVIEW_LEASE_UNTIL = "debug_preview_lease_until";
    private static final String KEY_DIAGNOSTIC = "diagnostic_enabled";
    private static final String KEY_DESKTOP_EXIT_HOLD_MS = "super_island_desktop_exit_hold_ms";
    private static final String KEY_FINGERPRINT_ISLAND_HIDDEN = "super_island_fingerprint_island_hidden";
    private static final String KEY_SUCCESS_GLYPH_MODE = "success_glyph_mode";
    private static final String KEY_LOCK_STYLE = "lock_style";
    private static final String KEY_FACE_ANIMATION_MODE = "face_animation_mode";
    private static final String KEY_MATERIAL_STYLE = "island_material_style";
    private static final String KEY_MATERIAL_BACKGROUND_MODE = "island_material_background_mode";
    private static final String KEY_NATIVE_FACE_PREVIEW_REQUEST = "native_face_preview_request";
    private static final String KEY_NATIVE_FACE_PREVIEW_UNTIL_MS = "native_face_preview_until_ms";
    private static final String KEY_LOCAL_FACE_PREVIEW_REQUEST = "local_face_preview_request";
    private static final String KEY_LOCAL_FACE_PREVIEW_UNTIL_MS = "local_face_preview_until_ms";
    public static final String SUCCESS_GLYPH_MODE_SMILE = "smile";
    public static final String SUCCESS_GLYPH_MODE_CHECK = "check";
    /** 动态光环档：按解锁来源播放对应的循环素材。 */
    public static final String SUCCESS_GLYPH_MODE_DYNAMIC_LOOP = "dynamic_loop";
    /** 旧版本存档值，只在读取时兼容，不再写入。 */
    static final String SUCCESS_GLYPH_MODE_LEGACY_DYNAMIC_LOOP = "ios27";
    private static final int DEFAULT_WIDTH_PERCENT = 100;
    private static final int MIN_WIDTH_PERCENT = 80;
    private static final int MAX_WIDTH_PERCENT = 140;
    private static final int DEFAULT_ICON_EDGE_OFFSET_DP = 0;
    private static final int MIN_ICON_EDGE_OFFSET_DP = -8;
    private static final int MAX_ICON_EDGE_OFFSET_DP = 8;
    private static final long DEFAULT_DESKTOP_EXIT_HOLD_MS = 800L;
    private static final long MIN_DESKTOP_EXIT_HOLD_MS = 0L;
    private static final long MAX_DESKTOP_EXIT_HOLD_MS = 5000L;

    private static volatile XposedModule module;

    private RuntimeSettings() {
    }

    /** 绑定当前进程的 LSPosed 模块实例，供后续布局创建时读取设置。 */
    public static void bind(XposedModule xposedModule) {
        module = xposedModule;
    }

    /** 异步写入 LSPosed 模块日志；错误始终记录，其余按日志总开关过滤。 */
    public static void persistLog(int priority, String tag, String message, Throwable error) {
        if (priority < android.util.Log.ERROR && !diagnosticEnabled()) return;
        RuntimeLogQueue.offer(module, priority, tag, message, error);
    }

    /** 记录错误，不受日志总开关控制，也不依赖远程设置是否可读。 */
    public static void persistError(String tag, String message, Throwable error) {
        RuntimeLogQueue.offer(module, android.util.Log.ERROR, tag, message, error);
    }

    /** 记录受日志总开关控制的普通事件。 */
    public static void persistInfo(String tag, String message) {
        if (!diagnosticEnabled()) return;
        RuntimeLogQueue.offer(module, android.util.Log.INFO, tag, message, null);
    }

    /** 返回应用锁独立开关。 */
    public static boolean appLockEnabled() {
        return readBoolean("app_lock_enabled", false);
    }

    /** 锁屏独立开关只控制锁屏视觉，共用宿主继续为应用锁提供模板。 */
    public static boolean lockscreenEnabled() {
        return moduleEnabled() && readBoolean("lockscreen_enabled", true);
    }

    /** 读取键盘独立开关；调用方在进程启动时采样。 */
    public static boolean pinGlassEnabled() {
        return readBoolean("lockscreen_pin_glass_enabled", false);
    }

    /** 读取普通锁屏 PIN 滑动输入开关；调用方在进程启动时采样。 */
    public static boolean pinSwipeEnabled() {
        return readBoolean("lockscreen_pin_swipe_enabled", false);
    }

    /** 读取数字密码界面布局开关；热读取，开关后无需重启即可生效。 */
    public static boolean pinLayoutEnabled() {
        return readBoolean("lockscreen_pin_layout_enabled", PinLayoutConfig.DEFAULT_ENABLED);
    }

    /** 读取数字键行间距增量，超出范围的远程值按边界收敛。 */
    public static int pinLayoutRowSpacingDp() {
        return PinLayoutConfig.normalizeRowSpacing(readInt("lockscreen_pin_layout_row_spacing_dp",
                PinLayoutConfig.DEFAULT_ROW_SPACING_DP,
                PinLayoutConfig.MIN_ROW_SPACING_DP, PinLayoutConfig.MAX_ROW_SPACING_DP));
    }

    /** 读取键盘高度增量，负值让键盘变矮并自然下沉。 */
    public static int pinLayoutKeyboardHeightDeltaDp() {
        return PinLayoutConfig.normalizeKeyboardHeightDelta(readInt("lockscreen_pin_layout_height_delta_dp",
                PinLayoutConfig.DEFAULT_KEYBOARD_HEIGHT_DELTA_DP,
                PinLayoutConfig.MIN_KEYBOARD_HEIGHT_DELTA_DP, PinLayoutConfig.MAX_KEYBOARD_HEIGHT_DELTA_DP));
    }

    /** 读取数字键左右边距，正值把三列按键向中间收拢。 */
    public static int pinLayoutHorizontalMarginDp() {
        return PinLayoutConfig.normalizeHorizontalMargin(readInt("lockscreen_pin_layout_horizontal_margin_dp",
                PinLayoutConfig.DEFAULT_HORIZONTAL_MARGIN_DP,
                PinLayoutConfig.MIN_HORIZONTAL_MARGIN_DP, PinLayoutConfig.MAX_HORIZONTAL_MARGIN_DP));
    }

    /** 读取按钮半径百分比，界面显示为 0.70 ~ 1.30。 */
    public static int pinLayoutButtonRadiusPercent() {
        return PinLayoutConfig.normalizeButtonRadiusPercent(readInt(
                "lockscreen_pin_layout_button_radius_percent",
                PinLayoutConfig.DEFAULT_BUTTON_RADIUS_PERCENT,
                PinLayoutConfig.MIN_BUTTON_RADIUS_PERCENT, PinLayoutConfig.MAX_BUTTON_RADIUS_PERCENT));
    }

    /** 读取提示文字跟随键盘开关，热读取，无需重启。 */
    public static boolean pinLayoutFollowPromptEnabled() {
        return readBoolean("lockscreen_pin_layout_follow_prompt_enabled",
                PinLayoutConfig.DEFAULT_FOLLOW_PROMPT_ENABLED);
    }

    /** 读取提示文字手动高度增量，正值上移、负值下移。 */
    public static int pinLayoutPromptHeightDeltaDp() {
        return PinLayoutConfig.normalizePromptHeightDelta(readInt(
                "lockscreen_pin_layout_prompt_height_delta_dp",
                PinLayoutConfig.DEFAULT_PROMPT_HEIGHT_DELTA_DP,
                PinLayoutConfig.MIN_PROMPT_HEIGHT_DELTA_DP, PinLayoutConfig.MAX_PROMPT_HEIGHT_DELTA_DP));
    }

    /** 一次读取完整布局快照，供键盘与锁屏页在同一个布局阶段保持一致。 */
    public static PinLayoutConfig.Snapshot pinLayoutSnapshot() {
        return new PinLayoutConfig.Snapshot(pinLayoutEnabled(), pinLayoutFollowPromptEnabled(),
                pinLayoutRowSpacingDp(), pinLayoutKeyboardHeightDeltaDp(),
                pinLayoutHorizontalMarginDp(), pinLayoutButtonRadiusPercent(),
                pinLayoutPromptHeightDeltaDp());
    }

    /** 读取锁屏壁纸模糊关闭开关；调用方在进程启动时采样。 */
    public static boolean wallpaperBlurDisabled() {
        return readBoolean("lockscreen_wallpaper_blur_disabled", false);
    }

    /** 应用锁确认成功后隐藏超级岛，零保留时长在显示控制器中采用同一规则。 */
    public static boolean appLockHideAfterSuccess() {
        return readBoolean("app_lock_success_island_hidden", false);
    }

    /** 应用锁放行后的保留时长，独立于桌面退出设置。 */
    public static long appLockExitHoldMs() {
        return readLong("app_lock_exit_hold_ms", 800L, 0L, 5000L);
    }

    /** 读取中岛比例，远程设置不可用时回退默认值。 */
    public static int middleScalePercent() {
        return readInt("middle_island_scale_percent", MiddleIslandSize.DEFAULT_PERCENT,
                MiddleIslandSize.MIN_PERCENT, MiddleIslandSize.MAX_PERCENT);
    }

    public static int widthPercent() {
        return readInt(KEY_WIDTH_PERCENT, DEFAULT_WIDTH_PERCENT,
                MIN_WIDTH_PERCENT, MAX_WIDTH_PERCENT);
    }

    public static int iconEdgeOffsetDp() {
        return readInt(KEY_ICON_EDGE_OFFSET_DP, DEFAULT_ICON_EDGE_OFFSET_DP,
                MIN_ICON_EDGE_OFFSET_DP, MAX_ICON_EDGE_OFFSET_DP);
    }

    /** 读取进入桌面后的超级岛保留时长，并限制在允许范围内。 */
    public static long desktopExitHoldMs() {
        if (legacyMiddleOnly() && !middleOnlyAutoCollapseEnabled()) return 0L;
        return readLong(KEY_DESKTOP_EXIT_HOLD_MS, DEFAULT_DESKTOP_EXIT_HOLD_MS,
                MIN_DESKTOP_EXIT_HOLD_MS, MAX_DESKTOP_EXIT_HOLD_MS);
    }

    /** 读取指纹解锁后是否隐藏超级岛。 */
    public static boolean hideAfterFingerprintUnlock() {
        return readBoolean(KEY_FINGERPRINT_ISLAND_HIDDEN, false);
    }

    /** 读取解锁后的图标模式；未知值回退到默认笑脸。 */
    public static String successGlyphMode() {
        XposedModule currentModule = module;
        if (currentModule == null) return SUCCESS_GLYPH_MODE_SMILE;
        try {
            SharedPreferences preferences = FaceIslandPrefs.get();
            String value = preferences == null
                    ? null : preferences.getString(KEY_SUCCESS_GLYPH_MODE, SUCCESS_GLYPH_MODE_SMILE);
            if (SUCCESS_GLYPH_MODE_DYNAMIC_LOOP.equals(value)
                    || SUCCESS_GLYPH_MODE_LEGACY_DYNAMIC_LOOP.equals(value)) {
                return SUCCESS_GLYPH_MODE_DYNAMIC_LOOP;
            }
            return SUCCESS_GLYPH_MODE_CHECK.equals(value)
                    ? SUCCESS_GLYPH_MODE_CHECK : SUCCESS_GLYPH_MODE_SMILE;
        } catch (Throwable ignored) {
            return SUCCESS_GLYPH_MODE_SMILE;
        }
    }

    /** 读取锁屏收起方式，异常或未知值使用桌面后收起。 */
    public static String lockscreenCollapseMode() {
        if (legacyMiddleOnly()) return middleOnlyAutoCollapseEnabled()
                ? LockscreenCollapseMode.AFTER_RESULT : LockscreenCollapseMode.AFTER_DESKTOP;
        return LockscreenCollapseMode.normalize(readString("lockscreen_collapse_mode", LockscreenCollapseMode.DEFAULT));
    }

    /** 兼容主应用尚未同步过的新版本远程配置。 */
    private static boolean legacyMiddleOnly() {
        return !readBoolean("lockscreen_collapse_migrated", false)
                && FaceAnimationMode.MIDDLE_ONLY.equals(faceAnimationMode());
    }

    /** 读取成功和失败共用的额外保留时长，沿用旧配置名称兼容已保存的值。 */
    public static long lockscreenSuccessHoldMs() {
        return readLong("lockscreen_success_hold_ms", 0L, 0L, 5000L);
    }

    /** 读取当前周期的锁头样式，异常或未知值回退到经典。 */
    public static String lockStyle() {
        return LockStyle.normalize(readString(KEY_LOCK_STYLE, LockStyle.DEFAULT));
    }

    public static boolean isCheckGlyphMode() {
        return SUCCESS_GLYPH_MODE_CHECK.equals(successGlyphMode());
    }

    /** 动态光环档使用按解锁来源切分的人脸/指纹循环素材，替代原笑脸与对勾图标。 */
    public static boolean isDynamicLoopGlyphMode() {
        return isDynamicLoopGlyphMode(successGlyphMode());
    }

    /** 预览按面板当前选项判断，不读已保存设置。 */
    public static boolean isDynamicLoopGlyphMode(String value) {
        return SUCCESS_GLYPH_MODE_DYNAMIC_LOOP.equals(value)
                || SUCCESS_GLYPH_MODE_LEGACY_DYNAMIC_LOOP.equals(value);
    }

    /** 读取当前周期使用的人脸动画模式；未知值回退到组合模式。 */
    public static String faceAnimationMode() {
        return FaceAnimationMode.normalize(readString(
                KEY_FACE_ANIMATION_MODE,
                FaceAnimationMode.DEFAULT));
    }

    /** 读取仅中岛结果自动收起设置，旧安装默认开启。 */
    public static boolean middleOnlyAutoCollapseEnabled() {
        return readBoolean("middle_only_auto_collapse_enabled", true);
    }

    /** 读取息屏指纹成功显示中岛的独立开关，默认关闭。 */
    public static boolean aodFingerprintMiddleEnabled() {
        return readBoolean("middle_only_aod_fingerprint_enabled", false);
    }

    /** 读取自定义人脸中岛的材质风格；未知值回退到柔光玻璃。 */
    public static String materialStyle() {
        return MaterialStyle.normalize(readString(
                KEY_MATERIAL_STYLE,
                MaterialStyle.DEFAULT));
    }

    /** 返回中岛固定的背景明暗选择。 */
    public static String materialBackgroundMode() {
        return MaterialBackgroundMode.normalize(readString(
                KEY_MATERIAL_BACKGROUND_MODE, MaterialBackgroundMode.DEFAULT));
    }

    /** 返回设置页最近一次原生人脸中岛诊断请求的序号。 */
    public static long nativeFacePreviewRequest() {
        return readLong(KEY_NATIVE_FACE_PREVIEW_REQUEST, 0L);
    }

    /** 返回原生人脸中岛诊断请求的有效截止时间。 */
    public static long nativeFacePreviewUntilMs() {
        return readLong(KEY_NATIVE_FACE_PREVIEW_UNTIL_MS, 0L);
    }

    /** 返回模块自有原生素材预览请求序号。 */
    public static long localFacePreviewRequest() {
        return readLong(KEY_LOCAL_FACE_PREVIEW_REQUEST, 0L);
    }

    /** 返回模块自有原生素材预览有效截止时间。 */
    public static long localFacePreviewUntilMs() {
        return readLong(KEY_LOCAL_FACE_PREVIEW_UNTIL_MS, 0L);
    }

    /** 读取模块总开关，关闭时不应创建任何调试预览。 */
    public static boolean moduleEnabled() {
        return readBoolean(KEY_MODULE_ENABLED, false);
    }

    /** 读取运行时诊断开关；关闭时不输出阶段一观测日志。 */
    public static boolean diagnosticEnabled() {
        return readBoolean(KEY_DIAGNOSTIC, false);
    }

    /** 只有设置开关和应用前台租约同时有效时，SystemUI 才保留调试预览。 */
    public static boolean isDebugPreviewActive() {
        return moduleEnabled()
                && FaceAnimationMode.allowsSuper(faceAnimationMode())
                && readBoolean(KEY_DEBUG_PREVIEW_ENABLED, false)
                && readLong(KEY_DEBUG_PREVIEW_LEASE_UNTIL, 0L) > System.currentTimeMillis();
    }

    private static int readInt(String key, int fallback, int min, int max) {
        XposedModule currentModule = module;
        if (currentModule == null) return fallback;
        try {
            SharedPreferences preferences = FaceIslandPrefs.get();
            if (preferences == null) return fallback;
            return Math.max(min, Math.min(max, preferences.getInt(key, fallback)));
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static boolean readBoolean(String key, boolean fallback) {
        XposedModule currentModule = module;
        if (currentModule == null) return fallback;
        try {
            SharedPreferences preferences = FaceIslandPrefs.get();
            return preferences == null ? fallback : preferences.getBoolean(key, fallback);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static long readLong(String key, long fallback) {
        XposedModule currentModule = module;
        if (currentModule == null) return fallback;
        try {
            SharedPreferences preferences = FaceIslandPrefs.get();
            return preferences == null ? fallback : preferences.getLong(key, fallback);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String readString(String key, String fallback) {
        XposedModule currentModule = module;
        if (currentModule == null) return fallback;
        try {
            SharedPreferences preferences = FaceIslandPrefs.get();
            return preferences == null ? fallback : preferences.getString(key, fallback);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static long readLong(String key, long fallback, long min, long max) {
        long value = readLong(key, fallback);
        return Math.max(min, Math.min(max, value));
    }
}
