package com.android.systemui.faceisland;

import android.view.View;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** 只隐藏插件原生 face_recognition 内容，保留业务登记和清理流程。 */
public final class FaceIslandPluginFaceFilter {
    private static final String[] VIEW_METHODS = {
            "getRealView",
            "getFakeView",
            "getBigIslandView",
            "getSmallIslandView",
            "getExpandedView",
            "getExpandedLottieView"
    };
    private static final Map<Object, Map<View, Integer>> HIDDEN =
            new WeakHashMap<Object, Map<View, Integer>>();

    private FaceIslandPluginFaceFilter() {
    }

    /** 在插件完成本次数据更新后隐藏人脸业务对应的真实/伪造视图。 */
    public static void apply(Object content) {
        if (content == null) return;
        boolean face = isFaceRecognition(content);
        boolean preview = face && isNativePreview(content);
        boolean hideFace = face && !preview && FaceIslandHooks.shouldHideNativeFaceIsland();
        Map<View, Integer> originalVisibility;
        synchronized (HIDDEN) {
            originalVisibility = HIDDEN.get(content);
            if (hideFace && originalVisibility == null) {
                originalVisibility = new IdentityHashMap<View, Integer>();
                HIDDEN.put(content, originalVisibility);
            }
        }
        if (!face && originalVisibility == null) return;
        for (String method : VIEW_METHODS) {
            Object value = optionalCall(content, method);
            if (value instanceof View) {
                View view = (View) value;
                if (hideFace) {
                    synchronized (HIDDEN) {
                        if (!originalVisibility.containsKey(view)) {
                            originalVisibility.put(view, view.getVisibility());
                        }
                    }
                    view.setVisibility(View.INVISIBLE);
                } else if (originalVisibility != null) {
                    Integer visibility = originalVisibility.get(view);
                    if (visibility != null && view.getVisibility() == View.INVISIBLE) {
                        view.setVisibility(visibility.intValue());
                    }
                }
            }
        }
        if ((!face || !hideFace) && originalVisibility != null) {
            synchronized (HIDDEN) { HIDDEN.remove(content); }
        }
        FaceIslandRuntimeTrace.pluginFaceFilter(hideFace, content);
    }

    /** 恢复模块仍在隐藏的原生视图，保留系统之后自行修改的状态。 */
    public static void restoreAll() {
        Map<View, Integer> snapshot = new IdentityHashMap<View, Integer>();
        synchronized (HIDDEN) {
            for (Map<View, Integer> views : HIDDEN.values()) {
                snapshot.putAll(views);
            }
            HIDDEN.clear();
        }
        for (Map.Entry<View, Integer> entry : snapshot.entrySet()) {
            View view = entry.getKey();
            if (view.getVisibility() == View.INVISIBLE) {
                view.setVisibility(entry.getValue().intValue());
            }
        }
    }

    private static boolean isFaceRecognition(Object content) {
        try {
            return FaceIslandReflect.bool(FaceIslandReflect.call(content, "isFaceRecognition"));
        } catch (Throwable error) {
            FaceIslandErrorLog.error("读取插件人脸识别状态失败", error);
            return false;
        }
    }

    /** 诊断按钮创建的条目必须保留可见，不能被正式模式过滤器隐藏。 */
    private static boolean isNativePreview(Object content) {
        try {
            return FaceIslandNativeFaceBridge.isPreviewData(
                    FaceIslandReflect.call(content, "getCurrentIslandData"));
        } catch (Throwable error) {
            FaceIslandErrorLog.error("读取插件人脸识别状态失败", error);
            return false;
        }
    }

    private static Object optionalCall(Object owner, String method) {
        try {
            return FaceIslandReflect.call(owner, method);
        } catch (Throwable error) {
            FaceIslandErrorLog.error("读取插件内容字段失败", error);
            return null;
        }
    }
}
