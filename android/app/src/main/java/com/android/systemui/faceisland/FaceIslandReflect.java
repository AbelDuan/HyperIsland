package com.android.systemui.faceisland;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** 只访问本版本已核对的字段和方法，避免将整份系统实现作为编译依赖。 */
final class FaceIslandReflect {
    private static final Map<Class<?>, Map<String, WeakReference<Field>>> FIELDS =
            new WeakHashMap<Class<?>, Map<String, WeakReference<Field>>>();
    private static final Map<Class<?>, Map<MethodKey, WeakReference<Method>>> METHODS =
            new WeakHashMap<Class<?>, Map<MethodKey, WeakReference<Method>>>();

    /** 以实际参数类的身份区分同名、不同插件加载器里的类型。 */
    private static final class MethodKey {
        final String name;
        final WeakReference<Class<?>>[] types;
        final boolean[] nulls;
        final int hash;
        @SuppressWarnings("unchecked")
        MethodKey(String name, Object[] args) {
            this.name = name;
            types = new WeakReference[args.length];
            nulls = new boolean[args.length];
            int value = name.hashCode();
            for (int i = 0; i < args.length; i++) {
                Class<?> type = args[i] == null ? null : args[i].getClass();
                types[i] = new WeakReference<Class<?>>(type);
                nulls[i] = type == null;
                value = value * 31 + System.identityHashCode(type);
            }
            hash = value;
        }
        public int hashCode() { return hash; }
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof MethodKey)) return false;
            MethodKey key = (MethodKey) other;
            if (!name.equals(key.name) || types.length != key.types.length) return false;
            for (int i = 0; i < types.length; i++) {
                if (nulls[i] != key.nulls[i]) return false;
                if (!nulls[i] && (types[i].get() == null || types[i].get() != key.types[i].get())) return false;
            }
            return true;
        }
    }
    private FaceIslandReflect() {}

    static Object field(Object owner, String name) throws Exception {
        if (owner == null) throw new IllegalStateException("字段所属对象尚未绑定: " + name);
        Class<?> ownerType = owner.getClass();
        Field field;
        synchronized (FIELDS) {
            Map<String, WeakReference<Field>> values = FIELDS.get(ownerType);
            WeakReference<Field> cached = values == null ? null : values.get(name);
            field = cached == null ? null : cached.get();
        }
        if (field == null) {
            for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
                try { field = type.getDeclaredField(name); break; }
                catch (NoSuchFieldException ignored) { /* 继续检查父类。 */ }
            }
            if (field == null) throw new NoSuchFieldException(ownerType.getName() + "#" + name);
            field.setAccessible(true);
            synchronized (FIELDS) {
                Map<String, WeakReference<Field>> values = FIELDS.get(ownerType);
                if (values == null) { values = new HashMap<String, WeakReference<Field>>(); FIELDS.put(ownerType, values); }
                values.put(name, new WeakReference<Field>(field));
            }
        }
        return field.get(owner);
    }

    static Object optionalField(Object owner, String name) {
        try { return field(owner, name); } catch (Exception ignored) { return null; }
    }

    static Object call(Object owner, String name, Object... args) throws Exception {
        if (owner == null) throw new IllegalStateException("方法所属对象尚未绑定: " + name);
        Class<?> ownerType = owner.getClass();
        MethodKey key = new MethodKey(name, args);
        Method found;
        synchronized (METHODS) {
            Map<MethodKey, WeakReference<Method>> values = METHODS.get(ownerType);
            WeakReference<Method> cached = values == null ? null : values.get(key);
            found = cached == null ? null : cached.get();
        }
        if (found == null) {
            for (Class<?> type = owner.getClass(); type != null && found == null; type = type.getSuperclass()) {
                for (Method method : type.getDeclaredMethods()) {
                    if (!method.getName().equals(name) || method.getParameterTypes().length != args.length) continue;
                    Class<?>[] parameters = method.getParameterTypes();
                    boolean compatible = true;
                    for (int i = 0; i < parameters.length; i++) {
                        Class<?> expected = boxed(parameters[i]);
                        if (args[i] == null ? parameters[i].isPrimitive() : !expected.isInstance(args[i])) {
                            compatible = false;
                            break;
                        }
                    }
                    if (compatible) { found = method; break; }
                }
            }
            if (found == null) throw new NoSuchMethodException(ownerType.getName() + "#" + name);
            found.setAccessible(true);
            synchronized (METHODS) {
                Map<MethodKey, WeakReference<Method>> values = METHODS.get(ownerType);
                if (values == null) { values = new HashMap<MethodKey, WeakReference<Method>>(); METHODS.put(ownerType, values); }
                if (values.size() > 128) values.clear();
                values.put(key, new WeakReference<Method>(found));
            }
        }
        try { return found.invoke(owner, args); }
        catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw new IllegalStateException(name, cause);
        }
    }

    static Object flow(Object stateFlow) throws Exception { return call(stateFlow, "getValue"); }
    static boolean bool(Object value) { return Boolean.TRUE.equals(value); }
    static boolean boolField(Object owner, String name) { return bool(optionalField(owner, name)); }
    static int number(Object value, int fallback) { return value instanceof Number ? ((Number) value).intValue() : fallback; }
    private static Class<?> boxed(Class<?> type) {
        if (type == int.class) return Integer.class;
        if (type == boolean.class) return Boolean.class;
        if (type == long.class) return Long.class;
        if (type == float.class) return Float.class;
        if (type == double.class) return Double.class;
        return type;
    }
}
