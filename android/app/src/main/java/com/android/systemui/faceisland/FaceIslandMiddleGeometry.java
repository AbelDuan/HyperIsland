package com.android.systemui.faceisland;

import com.leon.superisland.settings.MiddleIslandSize;

/** 按屏幕密度和保存比例计算正式中岛与预览共用的几何。 */
public final class FaceIslandMiddleGeometry {
    public final int expandedSize, expandedTop, dotSize, dotTop, shadowPadding;
    public final float expandedCornerRadius, shadowElevation;

    public FaceIslandMiddleGeometry(float density, int percent) {
        float scale = MiddleIslandSize.normalize(percent) / 100f;
        expandedSize = Math.max(1, Math.round(112f * density * scale));
        expandedTop = Math.max(1, Math.round(53f * density));
        dotSize = Math.max(1, Math.round(23f * density));
        dotTop = Math.max(1, Math.round(16f * density));
        shadowPadding = Math.max(1, Math.round(12f * density * scale));
        expandedCornerRadius = Math.max(1, Math.round(22f * density * scale));
        shadowElevation = Math.max(1, Math.round(10f * density * scale));
    }

    /** 圆角不能大于当前边长的一半。 */
    public float cornerRadiusFor(int width) {
        return Math.min(Math.max(0, width) / 2f, expandedCornerRadius);
    }
}
