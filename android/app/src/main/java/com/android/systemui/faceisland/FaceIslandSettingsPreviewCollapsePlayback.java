package com.android.systemui.faceisland;

import android.os.Handler;
import android.os.Looper;
import java.util.function.BiConsumer;

/** 与认证控制器隔离的收起方式演示时间线。 */
final class FaceIslandSettingsPreviewCollapsePlayback {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final boolean desktop, middleOnly;
    private final int holdMs, resultHoldMs;
    private final BiConsumer<String, String> listener;
    private boolean success, disposed, waiting, manual, enteredDesktop, awaitingResult, collapsing;
    private long generation, collapseGeneration;

    FaceIslandSettingsPreviewCollapsePlayback(boolean success, boolean desktop, int holdMs,
            boolean middleOnly, BiConsumer<String, String> listener) {
        this(success, desktop, holdMs, 0, middleOnly, listener);
    }
    FaceIslandSettingsPreviewCollapsePlayback(boolean success, boolean desktop, int holdMs,
            int resultHoldMs, boolean middleOnly, BiConsumer<String, String> listener) {
        this.success = success; this.desktop = desktop; this.holdMs = Math.max(0, Math.min(5000, holdMs));
        this.resultHoldMs = Math.max(0, Math.min(5000, resultHoldMs));
        this.middleOnly = middleOnly; this.listener = listener;
    }
    void start() { scan(); }
    long generation() { return generation; }
    boolean awaitingResult(long run) { return !disposed && run == generation && awaitingResult; }
    private void emit(String phase, String label) { if (!disposed) listener.accept(phase, label); }
    private void later(long run, Runnable action, long delay) {
        handler.postDelayed(() -> { if (!disposed && run == generation) action.run(); }, delay);
    }
    private void scan() {
        long run = ++generation;
        waiting = false;
        manual = false;
        enteredDesktop = false;
        awaitingResult = false;
        collapsing = false;
        emit("scanning", "正在识别");
        later(run, () -> {
            awaitingResult = true;
            // 回调缺失时有界结束，正常流程以真实播放完成事件为准。
            later(run, () -> resultComplete(run), 16000L);
            emit(success ? "success" : "failure", success ? "识别成功" : "识别失败");
        }, 1250L);
    }
    void resultComplete(long run) {
        if (disposed || run != generation || !awaitingResult) return;
        awaitingResult = false;
        if (desktop && success) {
            emit("desktop_exit", "退出锁屏");
            later(run, () -> {
                enteredDesktop = true;
                emit("desktop_entered", "已进入桌面");
                later(run, this::collapse, holdMs);
            }, 600L);
        } else if (!desktop) {
            if (resultHoldMs > 0) later(run, this::collapse, resultHoldMs);
            else collapse();
        }
        else {
            waiting = true;
            emit("failure_wait", retryLabel());
        }
    }
    private String retryLabel() { return middleOnly ? "点击挖孔重新识别" : "点击超级岛重新识别"; }
    private void collapse() {
        long run = generation;
        collapsing = true;
        long attempt = ++collapseGeneration;
        later(run, () -> {
            if (attempt == collapseGeneration) collapseComplete(run);
        }, 3000L);
        emit("collapsing", "正在收起");
    }
    void collapseComplete(long run) {
        if (disposed || run != generation || !collapsing) return;
        collapsing = false;
        if (enteredDesktop) { emit("desktop_entered", "已进入桌面"); return; }
        waiting = true;
        emit(success ? "collapsed" : "waiting_retry", success ? "已收起" : "点击挖孔重新识别");
    }
    void swipe() {
        if (middleOnly || desktop || enteredDesktop) return;
        if (manual) { manual = false; collapse(); return; }
        if (!waiting) return;
        waiting = false; manual = true; emit("manual_open", "已展开当前结果");
    }
    void tap() {
        if (success || enteredDesktop || (!waiting && !manual)) return;
        handler.removeCallbacksAndMessages(null);
        success = true; scan();
    }
    void dispose() { disposed = true; generation++; handler.removeCallbacksAndMessages(null); }
}
