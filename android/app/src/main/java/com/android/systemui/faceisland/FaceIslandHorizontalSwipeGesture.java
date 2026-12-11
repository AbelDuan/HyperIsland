package com.android.systemui.faceisland;

/** 区分超级岛的左右滑动、轻点和取消，单次手势只产生一次结果。 */
final class FaceIslandHorizontalSwipeGesture {
    enum Result { NONE, TAP, SWIPE }
    private final float threshold, tapSlop;
    private boolean tracking, moved;
    private float startX, startY;

    FaceIslandHorizontalSwipeGesture(float threshold, float tapSlop) {
        this.threshold = Math.max(1, threshold);
        this.tapSlop = Math.max(1, tapSlop);
    }

    void down(float x, float y) { startX = x; startY = y; tracking = true; moved = false; }
    void cancel() { tracking = false; }
    void move(float x, float y) {
        moved |= Math.abs(x - startX) > tapSlop || Math.abs(y - startY) > tapSlop;
    }
    Result up(float x, float y) {
        if (!tracking) return Result.NONE;
        move(x, y);
        cancel();
        float distance = Math.abs(x - startX);
        if (distance >= threshold && distance > Math.abs(y - startY) * 1.2f) return Result.SWIPE;
        return moved ? Result.NONE : Result.TAP;
    }
}
