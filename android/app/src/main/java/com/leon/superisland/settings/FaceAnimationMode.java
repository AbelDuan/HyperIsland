package com.leon.superisland.settings;

/** 定义人脸解锁动画的显示模式及未知值回退规则。 */
public final class FaceAnimationMode {
    public static final String SUPER_ONLY = "super_only";
    public static final String MIDDLE_PLUS_SUPER = "middle_plus_super";
    public static final String MIDDLE_ONLY = "middle_only";
    public static final String DEFAULT = MIDDLE_PLUS_SUPER;

    private FaceAnimationMode() {
    }

    /** 将远程设置中的未知值回退到默认模式。 */
    public static String normalize(String value) {
        return SUPER_ONLY.equals(value) || MIDDLE_PLUS_SUPER.equals(value) || MIDDLE_ONLY.equals(value)
                ? value : DEFAULT;
    }
    /** 当前模式是否显示中岛。 */
    public static boolean usesMiddle(String value) {
        return !SUPER_ONLY.equals(normalize(value));
    }

    /** 当前模式是否允许显示超级岛。 */
    public static boolean allowsSuper(String value) {
        return !MIDDLE_ONLY.equals(normalize(value));
    }

    /** 只有组合模式支持手动切换。 */
    public static boolean allowsManualSwitch(String value) {
        return MIDDLE_PLUS_SUPER.equals(normalize(value));
    }
}
