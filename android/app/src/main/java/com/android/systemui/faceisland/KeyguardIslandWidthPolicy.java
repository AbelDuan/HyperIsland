package com.android.systemui.faceisland;

/** 根据岛的位置计算锁屏文字可以使用的宽度。 */
public final class KeyguardIslandWidthPolicy {
    private KeyguardIslandWidthPolicy() {}

    /** 返回可用宽度；参数或原始布局计算溢出时返回 -1。 */
    public static int availableWidth(int frameLeft, int frameWidth, int islandLeft,
            int islandRight, int padding, int islandTranslation, boolean rtl) {
        if (frameLeft < 0 || frameWidth <= 0 || islandLeft < 0
                || islandRight <= islandLeft || padding < 0) {
            return -1;
        }

        long frameRight = (long) frameLeft + frameWidth;
        if (!fitsInt(frameRight)) {
            return -1;
        }
        long edge = rtl ? frameRight - frameWidth : frameRight + padding;
        if (!fitsInt(edge)) {
            return -1;
        }
        if (rtl) {
            edge -= padding;
            if (!fitsInt(edge)) {
                return -1;
            }
        }
        edge -= islandTranslation;
        if (!fitsInt(edge)) {
            return -1;
        }

        long available = rtl
                ? frameRight - islandRight - padding - (long) islandTranslation
                : (long) islandLeft - frameLeft - padding + islandTranslation;
        return (int) Math.max(0L, Math.min((long) frameWidth, available));
    }

    private static boolean fitsInt(long value) {
        return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE;
    }
}
