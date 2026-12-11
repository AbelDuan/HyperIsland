package com.android.systemui.faceisland;

/** 按应用锁录屏校准尺寸、位移和显隐阶段，时间单位为毫秒。 */
final class FaceIslandAppLockMotion {
    static final long ENTRY_DURATION_MS = 400L;
    static final long EXIT_GEOMETRY_MS = 400L;
    static final long EXIT_FADE_MS = 100L;
    static final long EXIT_DURATION_MS = EXIT_GEOMETRY_MS + EXIT_FADE_MS;
    // 收拢阶段提前发布，让插件在圆点仍缩小时开始绘制并展开。
    static final long SUPER_START_MS = 220L;
    // 锁屏组合模式更早衔接超级岛，减少小圆点的可见停留。
    static final long LOCKSCREEN_SUPER_START_MS = 160L;

    private FaceIslandAppLockMotion() { }

    /** 尺寸和位移分别拟合原生轨迹，避免两次缓动造成前段迟缓。 */
    static float entrySize(float fraction) {
        return springProgress(fraction, ENTRY_DURATION_MS, 0.93, 0.33);
    }

    static float entryPosition(float fraction) {
        return springProgress(fraction, ENTRY_DURATION_MS, 0.90, 0.39);
    }

    /** 系统 SHOW_EASE 使用接近临界阻尼的 0.95 / 0.35 弹簧。 */
    static float exitGeometry(float elapsedMs) {
        return springProgress(elapsedMs / EXIT_GEOMETRY_MS, EXIT_GEOMETRY_MS, 0.95, 0.35);
    }

    /** 小圆点完成收缩后才开始淡出，底板与投影共用此透明度。 */
    static float exitMaterialAlpha(float elapsedMs) {
        float fade = clamp((elapsedMs - EXIT_GEOMETRY_MS) / EXIT_FADE_MS);
        return (1.0f - fade) * (1.0f - fade);
    }

    /** 对应系统内容显隐的 0.95 / 0.15 弹簧，图案自身模糊随之变化。 */
    static float glyphProgress(float fraction, long durationMs) {
        return springProgress(fraction, durationMs, 0.95, 0.15);
    }

    private static float springProgress(float fraction, long durationMs,
                                        double damping, double response) {
        float progress = clamp(fraction);
        if (progress == 0.0f || progress == 1.0f) return progress;
        double seconds = progress * durationMs / 1000.0;
        double end = springValue(durationMs / 1000.0, damping, response);
        return clamp((float) (springValue(seconds, damping, response) / end));
    }

    private static double springValue(double seconds, double damping, double response) {
        double frequency = 2.0 * Math.PI / response;
        double oscillation = Math.sqrt(1.0 - damping * damping);
        double angle = frequency * oscillation * seconds;
        return 1.0 - Math.exp(-damping * frequency * seconds)
                * (Math.cos(angle) + damping / oscillation * Math.sin(angle));
    }

    private static float clamp(float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }
}
