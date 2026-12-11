package com.android.systemui.faceisland;

/** 单指上滑判定，轻点、横滑、多指和取消均不触发切换。 */
final class FaceIslandSwipeGesture {
    private final float threshold;
    private boolean tracking;
    private float startX, startY;

    FaceIslandSwipeGesture(float threshold) { this.threshold = Math.max(1, threshold); }
    void down(float x, float y) { startX = x; startY = y; tracking = true; }
    void cancel() { tracking = false; }
    boolean up(float x, float y) {
        boolean active = tracking;
        cancel();
        float rise = startY - y;
        return active && rise >= threshold && rise > Math.abs(x - startX) * 1.2f;
    }
}
