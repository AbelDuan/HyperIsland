package com.android.systemui.faceisland;

import android.os.SystemClock;
import android.view.View;
import com.leon.superisland.settings.LockStyle;
import java.util.ArrayList;

/** 设置预览专用的绘制快照，复用正式渲染器而不进入认证控制器。 */
final class FaceIslandSettingsPreviewOwner implements FaceIslandRenderOwner {
    private final ArrayList<View> renderers = new ArrayList<>();
    private final long created = SystemClock.elapsedRealtime();
    private long started;
    private final boolean check;
    private final boolean dynamicLoop;
    private final boolean reduceMotion;
    private final String lockStyle;
    private long generation, round = 1L;
    private boolean active = true;
    private boolean controlled, failure;
    private long resultAt = -1L;

    FaceIslandSettingsPreviewOwner(boolean check, boolean dynamicLoop, boolean reduceMotion, String lockStyle,
            boolean waitForVisible) {
        this.check = check;
        this.dynamicLoop = dynamicLoop;
        this.reduceMotion = reduceMotion;
        this.lockStyle = LockStyle.normalize(lockStyle);
        started = waitForVisible ? -1L : SystemClock.elapsedRealtime();
    }

    public FaceIslandSnapshot snapshot() {
        long now = SystemClock.elapsedRealtime();
        // 预览宿主是 fake 视图，不会被要求上报可见，用创建时间当循环相位起点。
        long scanStart = started >= 0L ? started : created;
        if (reduceMotion) now = scanStart + 1250L + FaceIslandMotion.SUCCESS_TOTAL_MS;
        long successStart = controlled ? resultAt : scanStart + 1250L;
        int phase = successStart < 0L || now < successStart ? FaceIslandMotion.PHASE_SCANNING
                : now < successStart + FaceIslandMotion.SUCCESS_TOTAL_MS
                ? FaceIslandMotion.PHASE_SUCCESS_TRANSITION : FaceIslandMotion.PHASE_SUCCESS_HOLD;
        if (controlled && reduceMotion && resultAt < 0L) {
            return new FaceIslandSnapshot(1L, round, generation, now, scanStart, -1L, -1L,
                    FaceIslandMotion.PHASE_IDLE, false, "FACE",
                    FaceIslandMotion.sample(FaceIslandMotion.PHASE_IDLE, false, scanStart, -1L, now));
        }
        if (controlled && failure && resultAt >= 0L) {
            phase = FaceIslandMotion.PHASE_RETURNING;
            FaceIslandMotion.Frame origin = FaceIslandMotion.sampleScan(scanStart, resultAt);
            FaceIslandMotion.Frame next = FaceIslandMotion.sampleScan(scanStart, resultAt + 16L);
            return new FaceIslandSnapshot(1L, round, generation, now, scanStart, -1L, resultAt,
                    phase, false, "FACE", FaceIslandMotion.sampleReturn(origin, next, resultAt, now));
        }
        return new FaceIslandSnapshot(1L, round, generation, now, scanStart, successStart, -1L,
                phase, true, "FACE", FaceIslandMotion.sample(phase, true, scanStart, successStart, now));
    }

    /** 由预览时间线切换模拟结果，重试重新开始扫描。 */
    void previewPhase(String phase) {
        controlled = true;
        if ("scanning".equals(phase)) {
            round++;
            started = SystemClock.elapsedRealtime();
            resultAt = -1L;
            failure = false;
        } else if ("success".equals(phase) || "failure".equals(phase)) {
            resultAt = SystemClock.elapsedRealtime();
            failure = "failure".equals(phase);
        }
        refreshRenderers();
    }

    /** 容器重新可见后恢复绘制器的自刷新。 */
    void refreshRenderers() {
        if (!active) return;
        for (View renderer : renderers) renderer.postInvalidateOnAnimation();
    }

    void dispose() { active = false; renderers.clear(); }
    public boolean isCurrent(long cycle) { return active && cycle == 1L; }
    public long newViewGeneration(long cycle) { return ++generation; }
    public boolean isCheckGlyphMode() { return check; }
    @Override public boolean isDynamicLoopGlyphMode() { return dynamicLoop; }
    public String lockStyle() { return lockStyle; }
    public void registerRenderer(View view) { renderers.add(view); }
    public void onRendererVisible(long cycle, long viewGeneration) {
        if (!isCurrent(cycle) || viewGeneration != generation || started >= 0L) return;
        started = SystemClock.elapsedRealtime();
        for (View renderer : renderers) renderer.postInvalidateOnAnimation();
    }
    public void onRendererFrame(long cycle, long viewGeneration, int phase) { }
    public void onSuperIslandClicked(long cycle) { }
    public boolean canSwipeSuper(long cycle) { return false; }
    public void onSuperIslandSwipe(long cycle) { }
    public void pluginRemoved(long cycle) { }
}
