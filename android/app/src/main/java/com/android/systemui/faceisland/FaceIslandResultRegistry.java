package com.android.systemui.faceisland;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

/** 以原始结果对象身份关联认证请求，弱引用且限制历史数量。 */
final class FaceIslandResultRegistry<T> {
    private static final int MAX_RESULTS = 16;
    private final ArrayList<Binding<T>> entries = new ArrayList<Binding<T>>();

    private static final class Binding<T> {
        final WeakReference<Object> result;
        final T request;
        Binding(Object result, T request) {
            this.result = new WeakReference<Object>(result);
            this.request = request;
        }
    }

    synchronized void remember(Object result, T request) {
        if (result == null || request == null) return;
        for (int i = entries.size() - 1; i >= 0; i--) {
            Object stored = entries.get(i).result.get();
            if (stored == null || stored == result) entries.remove(i);
        }
        if (entries.size() >= MAX_RESULTS) entries.remove(0);
        entries.add(new Binding<T>(result, request));
    }

    synchronized T find(Object result) {
        if (result == null) return null;
        for (int i = entries.size() - 1; i >= 0; i--) {
            Binding<T> binding = entries.get(i);
            Object stored = binding.result.get();
            if (stored == null) entries.remove(i);
            else if (stored == result) return binding.request;
        }
        return null;
    }
}
