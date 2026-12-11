package com.leon.superisland.settings;

/** 定义中岛背景的固定明暗选择，与系统主题独立保存。 */
public final class MaterialBackgroundMode {
    public static final String LIGHT = "light";
    public static final String DARK = "dark";
    public static final String DEFAULT = LIGHT;

    private MaterialBackgroundMode() { }

    /** 旧配置及未知值统一使用亮色背景。 */
    public static String normalize(String value) {
        return DARK.equals(value) ? DARK : LIGHT;
    }
}
