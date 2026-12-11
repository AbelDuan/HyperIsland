package com.android.systemui.faceisland;

import android.content.Context;

/** 提供中岛调度所需的上下文与当前认证窗口回调。 */
public interface FaceIslandMiddleOwner {
    Context systemUiContext();
    boolean isCheckGlyphMode();
    void onLocalFaceEntryExpanded(FaceIslandVisualSession.Ticket ticket);
    void onLocalFaceResult(FaceIslandVisualSession.Ticket ticket, boolean success);
    void onLocalFaceExitStarted(FaceIslandVisualSession.Ticket ticket);
    void onLocalFaceSuperReady(FaceIslandVisualSession.Ticket ticket);
    void onLocalFaceAnimationFinished(FaceIslandVisualSession.Ticket ticket);
    void onMiddleSwipe(long cycle, long request);
    void onMiddleSuperReady(long cycle, long request);
    void onMiddleHidden(long cycle, long request);
    void onMiddleRestored(long cycle, long request);
    boolean shouldHoldMiddle();

    /** 宿主决定失败中岛是否在收拢期间提前交接超级岛。 */
    default boolean shouldHandoffFailedMiddle() { return false; }

    /** 当前认证来源，dynamicLoop 档据此选择人脸或指纹素材。 */
    default String authSource() { return FaceIslandMiddleSnapshot.SOURCE_FACE; }

    /** 本轮扫描起点，dynamicLoop 档用它把中岛和超级岛的相位对齐。 */
    default long scanStartMs() { return -1L; }

    /** 返回当前宿主开始展开超级岛的收拢时点。 */
    default long middleSuperStartMs() { return FaceIslandAppLockMotion.SUPER_START_MS; }

    /** 当前中岛的真实硬件首帧已经提交。 */
    default void onLocalFaceFrameCommitted(FaceIslandVisualSession.Ticket ticket) { }
}
