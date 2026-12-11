package com.leon.superisland.settings;

/** 锁屏超级岛收起方式及兼容默认值。 */
public final class LockscreenCollapseMode {
    public static final String AFTER_RESULT = "after_result";
    public static final String AFTER_DESKTOP = "after_desktop";
    public static final String DEFAULT = AFTER_DESKTOP;
    private LockscreenCollapseMode() { }
    /** 缺失或无法识别的值按原有桌面收起行为处理。 */
    public static String normalize(String value) {
        return AFTER_RESULT.equals(value) ? AFTER_RESULT : AFTER_DESKTOP;
    }
}
