package com.android.systemui.faceisland;

import android.view.View;

/** 提供超级岛渲染需要的快照、视图身份和用户交互。 */
public interface FaceIslandRenderOwner {
    FaceIslandSnapshot snapshot();
    boolean isCurrent(long cycle);
    long newViewGeneration(long cycle);
    boolean isCheckGlyphMode();

    /** dynamicLoop 档用循环素材自绘图形，超级岛按同一份素材取帧。 */
    default boolean isDynamicLoopGlyphMode() { return false; }
    String lockStyle();
    void registerRenderer(View renderer);
    void onRendererVisible(long cycle, long generation);
    void onRendererFrame(long cycle, long generation, int phase);
    void onSuperIslandClicked(long cycle);
    boolean canSwipeSuper(long cycle);
    void onSuperIslandSwipe(long cycle);
    void pluginRemoved(long cycle);

    /** 真实模板的硬件帧已提交，应用锁据此确认视觉接管。 */
    default void onRendererCommitted(long cycle, long generation, long round, int phase) { }
}
