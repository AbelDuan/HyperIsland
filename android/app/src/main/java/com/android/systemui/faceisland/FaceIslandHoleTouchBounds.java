package com.android.systemui.faceisland;

/** 将真实挖孔边界扩展成有限的可触摸屏幕区域，不猜测缺失位置。 */
final class FaceIslandHoleTouchBounds {
    private FaceIslandHoleTouchBounds() { }

    static int[] resolve(int screenWidth, int screenHeight, int left, int top, int right, int bottom,
                         int minimumEdge, int padding) {
        if (screenWidth <= 0 || screenHeight <= 0 || minimumEdge <= 0 || padding < 0
                || left < 0 || top < 0 || right > screenWidth || bottom > screenHeight
                || right <= left || bottom <= top) return null;
        long cutWidth = (long) right - left, cutHeight = (long) bottom - top;
        if (cutWidth > screenWidth / 3 || cutHeight > screenHeight / 3) return null;
        // 横屏挖孔可以位于左右边缘，屏幕内部的未知矩形不能作为入口。
        if (top > screenHeight / 4 && left > padding && right < screenWidth - padding) return null;
        int width = (int) Math.min(screenWidth, Math.max((long) minimumEdge, cutWidth + 2L * padding));
        int height = (int) Math.min(screenHeight, Math.max((long) minimumEdge, cutHeight + 2L * padding));
        int x = Math.max(0, Math.min(screenWidth - width, left + (right - left) / 2 - width / 2));
        int y = Math.max(0, Math.min(screenHeight - height, top + (bottom - top) / 2 - height / 2));
        return new int[]{x, y, x + width, y + height};
    }
}
