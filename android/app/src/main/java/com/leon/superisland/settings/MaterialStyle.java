package com.leon.superisland.settings;

/** 定义自定义人脸中岛的系统材质风格。 */
public final class MaterialStyle {
    public static final String SOFT_GLASS = "soft_glass";
    public static final String LIGHT_FROST = "light_frost";
    public static final String DEFAULT = SOFT_GLASS;

    private MaterialStyle() {
    }

    /** 将未知值回退到柔光玻璃。 */
    public static String normalize(String value) {
        return LIGHT_FROST.equals(value) ? LIGHT_FROST : SOFT_GLASS;
    }
}
