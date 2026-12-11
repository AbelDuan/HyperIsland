package com.android.systemui.faceisland;

/** 判断挖孔区域的轻点或横滑，已经划走的手势不能变回轻点。 */
final class FaceIslandHoleRetryGesture {
    static final int NONE = 0, TAP = 1, SWIPE = 2;
    private final float slop;
    private final long maximumDuration;
    private final boolean swipeEnabled;
    private float startX, startY;
    private long startedAt;
    private boolean tracking, moved, vertical, swiping;

    FaceIslandHoleRetryGesture(float slop, long maximumDuration) {
        this(slop, maximumDuration, false);
    }

    FaceIslandHoleRetryGesture(float slop, long maximumDuration, boolean swipeEnabled) {
        this.slop = Float.isFinite(slop) ? Math.max(1, slop) : 1;
        this.maximumDuration = Math.max(1, maximumDuration);
        this.swipeEnabled = swipeEnabled;
    }

    void down(float x, float y, long at) {
        startX = x;
        startY = y;
        startedAt = at;
        moved = false;
        vertical = false;
        swiping = false;
        tracking = Float.isFinite(x) && Float.isFinite(y) && at >= 0;
    }

    void move(float x, float y) {
        move(x, y, Integer.MAX_VALUE, Integer.MAX_VALUE);
    }

    void move(float x, float y, int width, int height) {
        if (!tracking) return;
        if (!Float.isFinite(x) || !Float.isFinite(y)) { cancel(); return; }
        float dx = Math.abs(x - startX), dy = Math.abs(y - startY);
        if (dx > slop || dy > slop || x < 0 || y < 0 || x >= width || y >= height) moved = true;
        if (dy > slop && dy > dx) { vertical = true; tracking = false; return; }
        if (!swipeEnabled && moved) cancel();
    }

    /** 用事件时间区分先长按再移动与已经开始的正常横滑。 */
    void move(float x, float y, long at, int width, int height) {
        move(x, y, width, height);
        if (!tracking) return;
        if (at < startedAt || (!swiping && at - startedAt >= maximumDuration)) {
            cancel();
            return;
        }
        float dx = Math.abs(x - startX), dy = Math.abs(y - startY);
        if (swipeEnabled && dx > slop && dx > dy) swiping = true;
    }

    boolean isVertical() { return vertical; }

    int finish(float x, float y, long at, int width, int height) {
        move(x, y, at, width, height);
        int result = NONE;
        if (tracking) {
            float dx = Math.abs(x - startX), dy = Math.abs(y - startY);
            if (swipeEnabled && dx >= slop * 3 && dx > dy) result = SWIPE;
            else if (!moved && x >= 0 && y >= 0 && x < width && y < height) result = TAP;
        }
        cancel();
        return result;
    }

    boolean up(float x, float y, long at, int width, int height) {
        return finish(x, y, at, width, height) == TAP;
    }

    void cancel() { tracking = false; }
}
