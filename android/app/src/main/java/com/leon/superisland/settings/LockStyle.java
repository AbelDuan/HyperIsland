package com.leon.superisland.settings;

/** 定义锁头样式及旧配置的回退规则。 */
public final class LockStyle {
    public static final String CLASSIC = "classic";
    public static final String ROUNDED = "rounded";
    public static final String DEFAULT = CLASSIC;

    private LockStyle() { }

    /** 未知或空值回退到经典样式。 */
    public static String normalize(String value) {
        return ROUNDED.equals(value) ? ROUNDED : CLASSIC;
    }
}
