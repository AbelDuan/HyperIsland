package com.leon.superisland.settings;

/** 中岛大小的保存范围与默认值。 */
public final class MiddleIslandSize {
    public static final int DEFAULT_PERCENT = 100;
    public static final int MIN_PERCENT = 80;
    public static final int MAX_PERCENT = 140;
    public static final int STEP_PERCENT = 5;

    private MiddleIslandSize() { }

    /** 限制持久值范围，不改变范围内的整数。 */
    public static int normalize(int percent) {
        return Math.max(MIN_PERCENT, Math.min(MAX_PERCENT, percent));
    }
}
