package com.android.systemui.faceisland;

import android.os.Bundle;

/** 通过插件原生模板创建、更新和移除 face_recognition 条目。 */
public final class FaceIslandNativeFaceBridge {
    public static final String KEY = "face_recognition";

    private FaceIslandNativeFaceBridge() {
    }

    /** 使用插件自己的 DynamicIslandData 发布人脸扫描态。 */
    public static Object publish(Object content, long cycle, int user) throws Exception {
        return publish(content, cycle, user, false);
    }

    /** 发布一次诊断用条目，并用 extras 标记，避免进入认证状态机。 */
    public static Object publishPreview(Object content, long cycle, int user) throws Exception {
        return publish(content, cycle, user, true);
    }

    private static Object publish(Object content, long cycle, int user, boolean preview)
            throws Exception {
        if (content == null) return null;
        ClassLoader loader = content.getClass().getClassLoader();
        Class<?> dataType = Class.forName(
                "com.android.systemui.plugins.miui.dynamicisland.DynamicIslandData",
                true,
                loader);
        Object data = dataType.getDeclaredConstructor().newInstance();
        FaceIslandReflect.call(data, "setKey", KEY);
        FaceIslandReflect.call(data, "setProperties", Integer.valueOf(0));
        FaceIslandReflect.call(data, "setPriority", Integer.valueOf(100));
        FaceIslandReflect.call(data, "setExtras", extras(cycle, user, preview));
        FaceIslandReflect.call(data, "setTickerData", ticker(
                "face_recognition", "face_recognition_small", true));
        FaceIslandReflect.call(content, "addDynamicIslandView", data, Boolean.FALSE);
        return data;
    }

    /** 只替换原生条目的资源名，让插件重新播放自己的成功或失败 Lottie。 */
    public static boolean update(Object content, Object data, boolean success) {
        if (content == null || data == null) return false;
        try {
            FaceIslandReflect.call(data, "setTickerData", ticker(
                    success ? "face_recognition_success" : "face_recognition_failed",
                    success ? "face_recognition_success_small" : "face_recognition_failed_small",
                    false));
            FaceIslandReflect.call(content, "updateDynamicIslandView", data, Boolean.FALSE);
            return true;
        } catch (Throwable error) {
            FaceIslandErrorLog.error("原生人脸桥接调用失败", error);
            return false;
        }
    }

    /** 只移除本桥接创建的业务键，不触碰其他 DynamicIsland 条目。 */
    public static boolean remove(Object content, Object data) {
        if (content == null) return false;
        String key = KEY;
        try {
            Object value = FaceIslandReflect.call(data, "getKey");
            if (value != null) key = String.valueOf(value);
        } catch (Throwable ignored) {
        }
        try {
            FaceIslandReflect.call(content, "removeDynamicIslandView", key);
            return true;
        } catch (Throwable ignored) {
            try {
                FaceIslandReflect.call(content, "removeDynamicIslandView", key, Boolean.TRUE);
                return true;
            } catch (Throwable ignoredAgain) {
                return false;
            }
        }
    }

    /** 判断条目是否由设置页的原生中岛诊断按钮创建。 */
    public static boolean isPreviewData(Object data) {
        if (data == null) return false;
        try {
            Object extras = FaceIslandReflect.call(data, "getExtras");
            return extras instanceof Bundle
                    && ((Bundle) extras).getBoolean("face_island_native_preview", false);
        } catch (Throwable error) {
            FaceIslandErrorLog.error("原生人脸桥接调用失败", error);
            return false;
        }
    }

    private static Bundle extras(long cycle, int user, boolean preview) {
        Bundle extras = new Bundle();
        extras.putBoolean("extra_status_bar_window_visible", true);
        extras.putBoolean("face_island_native", true);
        extras.putBoolean("face_island_native_preview", preview);
        extras.putLong("face_island_cycle", cycle);
        extras.putInt("miui.user.id", user);
        extras.putString("packageName", "com.android.systemui");
        extras.putString("miui.pkg.name", "com.android.systemui");
        return extras;
    }

    private static String ticker(String bigPic, String smallPic, boolean autoplay) {
        return "{\"business\":\"face_recognition\","
                + "\"bigIslandArea\":{\"picInfo\":{"
                + "\"type\":7,\"pic\":\"" + bigPic + "\","
                + "\"number\":0,\"loop\":true,\"autoplay\":" + autoplay + "}},"
                + "\"smallIslandArea\":{\"picInfo\":{"
                + "\"type\":2,\"pic\":\"" + smallPic + "\","
                + "\"number\":0,\"loop\":true,\"autoplay\":" + autoplay + "}},"
                + "\"islandProperty\":0,\"islandPriority\":100,"
                + "\"islandTimeout\":0,\"dismissIsland\":false,"
                + "\"islandOrder\":true,\"expandedTime\":0,\"maxSize\":false,"
                + "\"clickDirectIntent\":false,\"appContentDescription\":\"人脸识别\"}";
    }
}
