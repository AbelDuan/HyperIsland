package com.android.systemui.faceisland;

import android.content.res.Resources;
import android.util.Log;
import android.view.View;

import com.leon.superisland.module.RuntimeSettings;

import java.util.Map;
import java.util.WeakHashMap;

/** 记录 0.5 阶段一的只读运行时事实，不改变原方法行为。 */
public final class FaceIslandRuntimeTrace {
    private static final String TAG = "SuperIslandFaceTrace";
    private static final long DUPLICATE_WINDOW_MS = 1000L;
    private static final int DUPLICATE_KEYS = 64;
    private static final Map<String, Long> RECENT = new java.util.LinkedHashMap<String, Long>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > DUPLICATE_KEYS;
        }
    };
    private static final Map<Object, Boolean> FACE_LOTTIE_VIEWS =
            new WeakHashMap<Object, Boolean>();
    private static final Map<Object, String> FACE_LOTTIE_NAMES =
            new WeakHashMap<Object, String>();
    private static final Map<Object, Boolean> PLUGIN_FACE_LOTTIE_VIEWS =
            new WeakHashMap<Object, Boolean>();

    private FaceIslandRuntimeTrace() {
    }

    /** 记录认证事件及其处理后的模块状态。 */
    public static void event(
            String name,
            Object owner,
            int user,
            int code,
            boolean flag,
            String detail,
            long occurredAt) {
        if (!enabled()) return;
        FaceIslandController controller = FaceIslandController.get();
        FaceIslandState state = controller.state;
        String ownerName = owner == null ? "null" : owner.getClass().getName();
        write(
                "event=" + safe(name)
                        + " at=" + occurredAt
                        + " owner=" + ownerName
                        + " user=" + user
                        + " code=" + code
                        + " flag=" + flag
                        + " detail=" + safe(detail)
                        + " cycle=" + state.cycle
                        + " round=" + state.round
                        + " request=" + state.authRequest
                        + " active=" + state.active
                        + " authRunning=" + state.authRunning
                        + " success=" + state.successLatched
                        + " goingAwayMs=" + state.goingAwayMs
                        + " closeAtMs=" + state.closeAtMs
                        + " mode=" + safe(controller.animationMode())
                        + " source=" + safe(state.source),
                occurredAt);
    }

    /** 记录 PromptIconState 的字段快照；缺失字段时只记录可取得的部分。 */
    public static void promptIconState(Object state) {
        if (!enabled() || state == null) return;
        Object modality = FaceIslandReflect.optionalField(state, "activeBiometricAuthType");
        int asset = FaceIslandReflect.number(FaceIslandReflect.optionalField(state, "asset"), -1);
        boolean animate = FaceIslandReflect.bool(FaceIslandReflect.optionalField(state, "shouldAnimate"));
        boolean loop = FaceIslandReflect.bool(FaceIslandReflect.optionalField(state, "shouldLoop"));
        boolean error = FaceIslandReflect.bool(FaceIslandReflect.optionalField(state, "showingError"));
        String key = "prompt|" + modality + "|" + asset + "|" + animate + "|" + loop + "|" + error;
        write(
                "promptIcon modality=" + safe(String.valueOf(modality))
                        + " asset=" + asset
                        + " shouldAnimate=" + animate
                        + " shouldLoop=" + loop
                        + " showingError=" + error,
                SystemClockHolder.now(),
                key);
    }

    /** 只记录人脸相关 Lottie 资源选择，不拦截动画设置。 */
    public static void lottieAnimation(Object view, Object animation) {
        if (view == null || animation == null) return;
        String resource = animationResource(view, animation);
        if (!isFaceResource(resource)) return;
        synchronized (FACE_LOTTIE_VIEWS) {
            FACE_LOTTIE_VIEWS.put(view, Boolean.TRUE);
        }
        if (!enabled()) return;
        write(
                "lottie resource=" + safe(resource)
                        + " view=" + view.getClass().getName(),
                SystemClockHolder.now());
    }

    /** 标记人脸 Lottie 视图，供结束监听代理判断是否需要接管。 */
    public static boolean isFaceLottieView(Object view) {
        synchronized (FACE_LOTTIE_VIEWS) {
            return Boolean.TRUE.equals(FACE_LOTTIE_VIEWS.get(view));
        }
    }

    /** 由原生 FocusNotificationPreHandler 直接标记其 Lottie View。 */
    public static void markFaceLottieView(Object view, String resourceName) {
        if (view == null) return;
        synchronized (FACE_LOTTIE_VIEWS) {
            FACE_LOTTIE_VIEWS.put(view, Boolean.TRUE);
            FACE_LOTTIE_NAMES.put(view, resourceName);
            String name = resourceName == null ? "" : resourceName.toLowerCase(
                    java.util.Locale.ROOT);
            boolean plugin = name.contains("face_recognition")
                    || (view.getClass().getClassLoader() != null
                    && String.valueOf(view.getClass().getClassLoader()).contains(
                            "miui.systemui.plugin"));
            if (plugin) PLUGIN_FACE_LOTTIE_VIEWS.put(view, Boolean.TRUE);
        }
        if (enabled()) {
            write("nativeFaceLottie resource=" + safe(resourceName)
                    + " view=" + view.getClass().getName(), SystemClockHolder.now());
        }
    }

    /** 判断结束回调是否来自插件自己的 face_recognition 中岛。 */
    public static boolean isPluginFaceLottieView(Object view) {
        synchronized (FACE_LOTTIE_VIEWS) {
            return Boolean.TRUE.equals(PLUGIN_FACE_LOTTIE_VIEWS.get(view));
        }
    }

    /** 记录 Lottie 正常结束或取消结束。 */
    public static void lottieEnd(Object view, boolean cancelled) {
        if (!enabled() || view == null || !isFaceLottieView(view)) return;
        write(
                "lottieEnd cancelled=" + cancelled
                        + " view=" + view.getClass().getName(),
                SystemClockHolder.now());
    }

    /** 记录 MIUI 锁屏人脸成功矢量动画结束。 */
    public static void nativeFaceAnimationEnd(Object callback, Object drawable) {
        if (!enabled()) return;
        write(
                "nativeFaceAnimationEnd callback="
                        + (callback == null ? "null" : callback.getClass().getName())
                        + " drawable="
                        + (drawable == null ? "null" : drawable.getClass().getName()),
                SystemClockHolder.now());
    }

    /** 记录原生锁屏人脸视图的可见性请求和实际转发值。 */
    public static void nativeFaceVisibility(Object view, int requested, int applied) {
        if (!enabled()) return;
        write(
                "nativeFaceVisibility view=" + (view == null ? "null" : view.getClass().getName())
                        + " requested=" + requested
                        + " applied=" + applied,
                SystemClockHolder.now());
    }

    /** 记录插件 DynamicIsland 条目的增删，只提取稳定的业务键和 ticker 文本。 */
    public static void pluginData(String action, Object data, Object expanded) {
        if (!enabled() || data == null) return;
        Object key = optionalCall(data, "getKey");
        Object ticker = optionalCall(data, "getTickerData");
        write(
                "plugin action=" + safe(action)
                        + " key=" + safe(String.valueOf(key))
                        + " expanded=" + safe(String.valueOf(expanded))
                        + " ticker=" + digest(String.valueOf(ticker)),
                SystemClockHolder.now());
    }

    /** ticker 文本可能包含通知内容，只保留长度与哈希用于比对。 */
    private static String digest(String value) {
        String text = value == null ? "" : value;
        return "len=" + text.length() + " hash=" + Integer.toHexString(text.hashCode());
    }

    /** 记录插件条目按键的清理，不依赖插件内部数据类的 getter。 */
    public static void pluginRemoved(Object key, Object reason) {
        if (!enabled()) return;
        write(
                "plugin action=REMOVE key=" + safe(String.valueOf(key))
                        + " reason=" + safe(String.valueOf(reason)),
                SystemClockHolder.now());
    }

    /** 记录插件人脸过滤是否命中。 */
    public static void pluginFaceFilter(boolean face, Object content) {
        if (!enabled()) return;
        write(
                "pluginFaceFilter face=" + face
                        + " content=" + (content == null ? "null" : content.getClass().getName()),
                SystemClockHolder.now());
    }

    /** 记录原生人脸桥接的资源、View 和 DynamicIslandData 绑定结果。 */
    public static void nativeFaceBridge(
            String stage,
            Object data,
            Object view,
            Object fakeView,
            String detail) {
        if (!enabled()) return;
        Object dataView = optionalCall(data, "getView");
        Object dataFakeView = optionalCall(data, "getFakeView");
        write(
                "nativeFaceBridge stage=" + safe(stage)
                        + " view=" + className(view)
                        + " fakeView=" + className(fakeView)
                        + " dataView=" + className(dataView)
                        + " dataFakeView=" + className(dataFakeView)
                        + " detail=" + safe(detail),
                SystemClockHolder.now());
    }

    /** 记录唤醒认证事件缓存、容错和回放结果。 */
    public static void wakeBuffer(String stage, String detail) {
        if (!enabled()) return;
        write("wakeBuffer stage=" + safe(stage) + " detail=" + safe(detail),
                SystemClockHolder.now());
    }

    private static boolean enabled() {
        try {
            return RuntimeSettings.diagnosticEnabled();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object optionalCall(Object owner, String method) {
        try {
            return FaceIslandReflect.call(owner, method);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String animationResource(Object view, Object animation) {
        if (animation instanceof Number && view instanceof View) {
            try {
                Resources resources = ((View) view).getResources();
                return resources.getResourceName(((Number) animation).intValue());
            } catch (Throwable ignored) {
                return String.valueOf(animation);
            }
        }
        String value = String.valueOf(animation);
        if (value.length() > 180) {
            String lower = value.toLowerCase(java.util.Locale.ROOT);
            int index = lower.indexOf("face_dialog");
            if (index >= 0) {
                int end = Math.min(value.length(), index + 80);
                return "json:" + value.substring(index, end);
            }
            return value.substring(0, 180);
        }
        return value;
    }

    private static boolean isFaceResource(String resource) {
        String value = resource == null ? "" : resource.toLowerCase(java.util.Locale.ROOT);
        return value.contains("face_dialog") || value.contains("face_unlock")
                || value.contains("biometricprompt_face") || value.contains("face_recognition");
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\n', ' ').replace('\r', ' ');
    }

    private static String className(Object value) {
        return value == null ? "null" : value.getClass().getName();
    }

    private static void write(String message, long at) {
        write(message, at, message);
    }

    private static synchronized void write(String message, long at, String dedupeKey) {
        if (dedupeKey != null) {
            Long previous = RECENT.get(dedupeKey);
            RECENT.put(dedupeKey, at);
            if (previous != null && at - previous < DUPLICATE_WINDOW_MS) return;
        }
        Log.i(TAG, "face-baseline " + message);
        RuntimeSettings.persistLog(Log.INFO, TAG, "face-baseline " + message, null);
    }

    /** 通过独立方法隔离单调时钟调用，避免追踪器影响系统流程。 */
    private static final class SystemClockHolder {
        static long now() {
            return android.os.SystemClock.elapsedRealtime();
        }
    }
}
