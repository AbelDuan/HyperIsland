package com.android.systemui.faceisland;

import android.view.View;

/** 仅隐藏密码页面的原生人脸控件，保留原系统的布局与认证处理。 */
public final class FaceIslandNativeFaceVisibility {
    private static final int BOUNCER_FACE_VIEW_ID = 0x7f0b0755;

    private FaceIslandNativeFaceVisibility() {}

    /** 仅把目标控件的可见请求改为不可见，并保留原有布局占位。 */
    public static int resolve(Object owner, int requested, int source) {
        try {
            if (owner instanceof View && ((View) owner).getId() == BOUNCER_FACE_VIEW_ID
                    && requested == View.VISIBLE) {
                return View.INVISIBLE;
            }
        } catch (Throwable error) {
            FaceIslandErrorLog.error("计算原生人脸可见性失败", error);
        }
        return requested;
    }
}
