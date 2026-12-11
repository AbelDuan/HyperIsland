package com.android.systemui.faceisland;

import android.view.View;
import java.util.Map;
import java.util.WeakHashMap;

/** 保存模块隐藏前的透明度，关闭锁屏接管时恢复原生视图。 */
final class FaceIslandNativeFaceMask {
    private final Map<View, Float> originalAlpha = new WeakHashMap<>();

    /** 重复隐藏保留首次记录，不干预系统自身的可见状态。 */
    void hide(Object value) {
        if (!(value instanceof View)) return;
        View view = (View) value;
        synchronized (originalAlpha) {
            if (!originalAlpha.containsKey(view)) originalAlpha.put(view, view.getAlpha());
        }
        view.setAlpha(0f);
    }

    /** 只撤销模块仍持有的透明度，保留系统后来写入的新值。 */
    void restore(Object value) {
        if (!(value instanceof View)) return;
        View view = (View) value;
        Float alpha;
        synchronized (originalAlpha) { alpha = originalAlpha.remove(view); }
        if (alpha != null && view.getAlpha() == 0f) view.setAlpha(alpha);
    }

    /** 无需等待下一次认证或可见性回调，恢复所有已隐藏的视图。 */
    void restoreAll() {
        View[] views;
        synchronized (originalAlpha) { views = originalAlpha.keySet().toArray(new View[0]); }
        for (View view : views) restore(view);
    }
}
