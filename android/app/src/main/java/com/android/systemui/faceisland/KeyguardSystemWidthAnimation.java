package com.android.systemui.faceisland;

import java.lang.reflect.Array;
import java.lang.reflect.Method;

/** 使用系统 Folme 和锁屏状态栏原有曲线驱动独立的宽度数值。 */
final class KeyguardSystemWidthAnimation {
    interface Listener { void onWidth(float value); }

    private final Value value;
    private final Object state;
    private final Object ease;
    private final Object target;
    private final Object emptyProperties;
    private final Method to;
    private final Method cancel;
    private final Method isRunning;
    private final float destination;

    private KeyguardSystemWidthAnimation(Value value, Object state, Object ease, Object target,
                                         Object emptyProperties, Method to, Method cancel,
                                         Method isRunning, float destination) {
        this.value = value;
        this.state = state;
        this.ease = ease;
        this.target = target;
        this.emptyProperties = emptyProperties;
        this.to = to;
        this.cancel = cancel;
        this.isRunning = isRunning;
        this.destination = destination;
    }

    /** 用独立目标隔离动画，防止取消系统视图上的其他属性。 */
    static KeyguardSystemWidthAnimation create(ClassLoader loader, Object ease, float from,
                                                float destination, Listener listener) {
        if (loader == null || ease == null || listener == null) return null;
        try {
            Class<?> easeType = Class.forName("miuix.animation.utils.EaseManager$EaseStyle", false, loader);
            if (!easeType.isInstance(ease)) return null;
            Class<?> folme = Class.forName("miuix.animation.Folme", false, loader);
            Class<?> stateType = Class.forName("miuix.animation.FolmeStyle", false, loader);
            Class<?> targetType = Class.forName("miuix.animation.IAnimTarget", false, loader);
            Class<?> propertyType = Class.forName("miuix.animation.property.FloatProperty", false, loader);
            Value value = new Value(from, listener);
            Object state = folme.getMethod("useValue", Object[].class)
                    .invoke(null, (Object) new Object[]{value});
            if (state == null || !stateType.isInstance(state)) return null;
            Object target = stateType.getMethod("getTarget").invoke(state);
            Object properties = Array.newInstance(propertyType, 0);
            return new KeyguardSystemWidthAnimation(value, state, ease, target, properties,
                    stateType.getMethod("to", Object[].class),
                    stateType.getMethod("cancel", String[].class),
                    targetType.getMethod("isAnimRunning", properties.getClass()), destination);
        } catch (Throwable ignored) { return null; }
    }

    boolean start() {
        try {
            to.invoke(state, (Object) new Object[]{"superIslandWidth", destination, ease});
            return true;
        } catch (Throwable ignored) { return false; }
    }

    boolean isRunning() {
        try { return Boolean.TRUE.equals(isRunning.invoke(target, emptyProperties)); }
        catch (Throwable ignored) { return false; }
    }

    void detach() { value.listener = null; }

    void cancel() {
        detach();
        try { cancel.invoke(state, (Object) new String[]{"superIslandWidth"}); }
        catch (Throwable error) { FaceIslandErrorLog.error("锁屏宽度动画取消失败", error); }
    }

    /** Folme 通过公开的 getter 和 setter 读写，不直接控制系统视图。 */
    public static final class Value {
        private volatile float current;
        private volatile Listener listener;
        Value(float current, Listener listener) { this.current = current; this.listener = listener; }
        public float getSuperIslandWidth() { return current; }
        public void setSuperIslandWidth(float next) {
            if (Float.isNaN(next) || Float.isInfinite(next)) return;
            current = next;
            Listener callback = listener;
            if (callback != null) callback.onWidth(next);
        }
    }
}
