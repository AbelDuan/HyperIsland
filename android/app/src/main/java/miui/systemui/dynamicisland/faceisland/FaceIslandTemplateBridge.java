package miui.systemui.dynamicisland.faceisland;

import android.content.Context;
import android.content.res.Resources;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/** 仅通过 Android 公共类型和反射接入宿主及原版插件布局。 */
public final class FaceIslandTemplateBridge {
    private static final String KEY = "face_island_unlock";
    private static final String DEBUG_KEY = "face_island_debug_preview";
    private static final String MANAGED_EXTRA = "face_island_managed";
    private static final int REAL_BIG = 0;
    private static final int FAKE_BIG = 1;
    private static final int REAL_SMALL = 2;
    private static final int FAKE_SMALL = 3;
    private static final String[] REAL_AREA_IDS = {"area_left", "area_right", "area_cutout"};
    private static final String[] FAKE_AREA_IDS = {"fake_area_left", "fake_area_right", "fake_area_cutout"};
    private static final String[] REAL_CUTOUT_FALLBACK_IDS = {"area_margin"};
    private static final String[] FAKE_CUTOUT_FALLBACK_IDS = {"area_margin"};

    private static final Map<String, WeakReference<View>[]> ROOTS = new HashMap<>();
    private static final Map<String, WeakReference<Object>[]> HOSTS = new HashMap<>();
    private static final Map<String, Boolean> REMOVAL_NOTIFIED = new HashMap<>();

    private FaceIslandTemplateBridge() { }

    /** 建立本条目的标准资源树，并保留 real/fake 与 big/small 四类根 View。 */
    public static View create(Context pluginContext, Object data, ViewGroup parent,
            boolean fake, boolean small) {
        try {
            if (!isManaged(data)) return null;
            Object host = invoke(data, "getView");
            if (host == null) {

                return null;
            }
            Method method = host.getClass().getMethod("createTopView", Context.class,
                    ViewGroup.class, boolean.class, boolean.class);
            Object result = method.invoke(host, pluginContext, parent, fake, small);
            if (!(result instanceof View)) {

                return null;
            }
            View root = (View) result;
            if (parent != null && root.getParent() == null) parent.addView(root);
            if (parent == null || root.getParent() != parent) {

                return null;
            }
            int slot = slot(fake, small);
            String dataKey = islandKey(data);
            synchronized (ROOTS) {
                WeakReference<View>[] roots = ROOTS.get(dataKey);
                WeakReference<Object>[] hosts = HOSTS.get(dataKey);
                if (roots == null) {
                    roots = new WeakReference[4];
                    ROOTS.put(dataKey, roots);
                }
                if (hosts == null) {
                    hosts = new WeakReference[4];
                    HOSTS.put(dataKey, hosts);
                }
                roots[slot] = new WeakReference<>(root);
                hosts[slot] = new WeakReference<>(host);
                REMOVAL_NOTIFIED.put(dataKey, false);
            }

            return root;
        } catch (Throwable error) {

            return null;
        }
    }

    /** 将插件本次动画给出的左右分区或挖孔宽度应用到本条目的模板。 */
    public static boolean updateWidth(Object data, int width, boolean fake, int part) {
        if (!isManaged(data) || part < 0 || part > 2) return false;
        boolean handled = false;
        int[] slots = {slot(fake, false), slot(fake, true)};
        for (int rootSlot : slots) {
            View root = getRoot(data, rootSlot);
            if (root == null) continue;
            handled = true;
            View area = findArea(root, fake, part);
            if (area == null) continue;
            ViewGroup.LayoutParams params = area.getLayoutParams();
            if (params == null) continue;
            params.width = Math.max(0, width);
            area.setLayoutParams(params);
        }
        return handled;
    }

    /** 检查插件当前正在计算的条目是否由本模块创建。 */
    public static boolean isManagedContent(Object content) {
        try {
            return isManaged(invoke(content, "getCurrentIslandData"));
        } catch (Throwable error) {
            return false;
        }
    }

    /** 对本条目切换 real/fake big/small 根 View 的可见性。 */
    public static boolean setVisible(Object data, boolean visible, boolean fake) {
        if (!isManaged(data)) return false;
        int[] slots = fake ? new int[]{FAKE_BIG, FAKE_SMALL} : new int[]{REAL_BIG, REAL_SMALL};
        boolean handled = false;
        for (int slot : slots) {
            View root = getRoot(data, slot);
            if (root != null) {
                root.setVisibility(visible ? View.VISIBLE : View.GONE);
                handled = true;
            }
        }
        if (!handled) return false;

        return true;
    }

    /** 仅本模块条目移除时通知宿主并清除四类根 View 引用。 */
    public static boolean remove(String key) {
        if (!isManagedKey(key)) return false;
        notifyRemoved(key, "PLUGIN_REMOVE");
        synchronized (ROOTS) {
            WeakReference<View>[] roots = ROOTS.remove(key);
            HOSTS.remove(key);
            REMOVAL_NOTIFIED.remove(key);
            if (roots != null) {
                for (WeakReference<View> reference : roots) {
                    View root = reference == null ? null : reference.get();
                    if (root != null && root.getParent() instanceof ViewGroup) {
                        ((ViewGroup) root.getParent()).removeView(root);
                    }
                }
            }
        }

        return true;
    }

    /** 在原版 removeDynamicIslandView 路径通知宿主；同一轮删除只通知一次。 */
    public static void notifyRemoved(String key, String reason) {
        if (!isManagedKey(key)) return;
        Object host = null;
        synchronized (ROOTS) {
            if (Boolean.TRUE.equals(REMOVAL_NOTIFIED.get(key))) return;
            WeakReference<Object>[] hosts = HOSTS.get(key);
            if (hosts != null) {
                for (WeakReference<Object> reference : hosts) {
                    if (reference != null && reference.get() != null) {
                        host = reference.get();
                        break;
                    }
                }
            }
            if (host == null) return;
            REMOVAL_NOTIFIED.put(key, true);
        }
        try {
            host.getClass().getMethod("onPluginRemoved", String.class).invoke(host, reason);

        } catch (NoSuchMethodException error) {

        } catch (Throwable error) {

        }
    }

    /** 检查本模块条目专用 key 和生命周期标记。 */
    public static boolean isManaged(Object data) {
        try {
            if (data == null || !isManagedKey(islandKey(data))) return false;
            Object extras = invoke(data, "getExtras");
            return extras instanceof Bundle && ((Bundle) extras).getBoolean(MANAGED_EXTRA, false);
        } catch (Throwable error) {

            return false;
        }
    }

    /** 为本条目反射创建空区域模板，跳过不必要的 JSON 反序列化。 */
    public static Object createTemplate(Object data, Object controller) {
        if (!isManaged(data)) return null;
        try {
            if (controller == null) throw new IllegalArgumentException("controller is null");
            ClassLoader loader = controller.getClass().getClassLoader();
            Class<?> templateClass = Class.forName(
                    "miui.systemui.dynamicisland.model.IslandTemplate", true, loader);
            Class<?>[] parameterTypes = {
                    Class.forName("miui.systemui.dynamicisland.model.BigIslandArea", true, loader),
                    Class.forName("miui.systemui.dynamicisland.model.SmallIslandArea", true, loader),
                    Class.forName("miui.systemui.dynamicisland.model.ShareData", true, loader),
                    String.class, boolean.class, int.class, String.class,
                    Integer.class, Integer.class, boolean.class, Boolean.class,
                    int.class, Boolean.class, String.class, Boolean.class
            };
            Constructor<?> constructor = templateClass.getConstructor(parameterTypes);
            Object template = constructor.newInstance(
                    null, null, null, islandKey(data), Boolean.FALSE, Integer.valueOf(0), null,
                    Integer.valueOf(0), Integer.valueOf(100), Boolean.TRUE,
                    Boolean.TRUE, Integer.valueOf(0), Boolean.FALSE, "解锁状态",
                    Boolean.FALSE);

            return template;
        } catch (Throwable error) {

            return null;
        }
    }

    /** 取消本条目的默认延时删除，交给宿主的显示和状态清理决定生命周期。 */
    public static boolean cancelManagedTimeout(Object windowController, Object data) {
        if (!isManaged(data)) return false;
        try {
            Object safeguards = field(windowController, "dynamicIslandSafeguardsController");
            if (safeguards == null) return false;
            String key = String.valueOf(invoke(data, "getKey"));
            Method method = findMethod(safeguards.getClass(), "cancelDelayDeleted", 1);
            if (method == null) return false;
            method.invoke(safeguards, key);
            return true;
        } catch (Throwable error) {
            return false;
        }
    }

    /** 接管原版窗口点击入口，避免空模板被展开，并转交宿主重试。 */
    public static boolean onIslandClick(Object content) {
        Object data;
        try {
            data = invoke(content, "getCurrentIslandData");
        } catch (Throwable error) {

            return false;
        }
        if (!isManaged(data)) return false;
        if (DEBUG_KEY.equals(islandKey(data))) return true;
        try {
            Object host = invoke(data, "getView");
            if (host == null) {

                return true;
            }
            host.getClass().getMethod("retry").invoke(host);

        } catch (NoSuchMethodException error) {

        } catch (Throwable error) {

        }
        return true;
    }

    /** 本条目自己处理点击时，不让宿主继续把空模板当成普通内容展开。 */
    public static Object onInterceptTouchEvent(Object content) {
        try {
            Object data = invoke(content, "getCurrentIslandData");
            return isManaged(data) ? Boolean.FALSE : null;
        } catch (Throwable error) {
            return null;
        }
    }

    private static View findArea(View root, boolean fake, int part) {
        String[] names = fake ? FAKE_AREA_IDS : REAL_AREA_IDS;
        View area = findByName(root, names[part]);
        if (area != null || part != 2) return area;
        String[] fallback = fake ? FAKE_CUTOUT_FALLBACK_IDS : REAL_CUTOUT_FALLBACK_IDS;
        for (String name : fallback) {
            area = findByName(root, name);
            if (area != null) return area;
        }
        return null;
    }

    private static View findByName(View root, String name) {
        Resources resources = root.getResources();
        String packageName = root.getContext().getPackageName();
        int id = resources.getIdentifier(name, "id", packageName);
        return id == 0 ? null : root.findViewById(id);
    }

    private static Object invoke(Object target, String method) throws Exception {
        return target.getClass().getMethod(method).invoke(target);
    }

    private static Object field(Object target, String name) throws Exception {
        for (Class<?> type = target == null ? null : target.getClass(); type != null;
                type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                // 继续检查父类。
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Method findMethod(Class<?> type, String name, int parameterCount) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (name.equals(method.getName())
                        && method.getParameterTypes().length == parameterCount) {
                    method.setAccessible(true);
                    return method;
                }
            }
        }
        return null;
    }

    private static int slot(boolean fake, boolean small) {
        if (small) return fake ? FAKE_SMALL : REAL_SMALL;
        return fake ? FAKE_BIG : REAL_BIG;
    }

    private static View getRoot(Object data, int slot) {
        Object currentHost;
        try {
            currentHost = invoke(data, "getView");
        } catch (Throwable error) {

            return null;
        }
        String dataKey = islandKey(data);
        if (!isManagedKey(dataKey)) return null;
        synchronized (ROOTS) {
            WeakReference<View>[] roots = ROOTS.get(dataKey);
            WeakReference<Object>[] hosts = HOSTS.get(dataKey);
            Object storedHost = hosts == null || hosts[slot] == null
                    ? null : hosts[slot].get();
            if (storedHost == null || storedHost != currentHost) {

                return null;
            }
            return roots == null || roots[slot] == null ? null : roots[slot].get();
        }
    }

    private static String islandKey(Object data) {
        try {
            Object value = invoke(data, "getKey");
            return value == null ? null : String.valueOf(value);
        } catch (Throwable error) {
            return null;
        }
    }

    private static boolean isManagedKey(String key) {
        return KEY.equals(key) || DEBUG_KEY.equals(key) || "face_island_applock".equals(key);
    }
}
