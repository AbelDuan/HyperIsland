package com.android.systemui.faceisland;

import android.content.Context;
import android.os.Bundle;

/** 按同一组件契约创建模块管理的超级岛数据及宿主。 */
final class FaceIslandDataFactory {
    private FaceIslandDataFactory() { }

    static Object create(Context context, ClassLoader loader, String key, int user,
            long cycle, FaceIslandRenderOwner owner, boolean debug) throws Exception {
        Class<?> type = Class.forName("com.android.systemui.plugins.miui.dynamicisland.DynamicIslandData", true, loader);
        Object data = type.getDeclaredConstructor().newInstance();
        FaceIslandReflect.call(data, "setKey", key);
        FaceIslandReflect.call(data, "setProperties", 0);
        FaceIslandReflect.call(data, "setPriority", 100);
        Bundle extras = new Bundle();
        extras.putBoolean("face_island_managed", true);
        extras.putBoolean("face_island_debug_preview", debug);
        extras.putBoolean("extra_status_bar_window_visible", true);
        extras.putLong("face_island_cycle", cycle);
        extras.putString("packageName", "com.android.systemui");
        extras.putString("miui.pkg.name", "com.android.systemui");
        extras.putInt("miui.user.id", user);
        FaceIslandReflect.call(data, "setExtras", extras);
        FaceIslandReflect.call(data, "setTickerData", "{\"business\":\"" + key + "\",\"bigIslandArea\":{},"
                + "\"smallIslandArea\":{},\"islandProperty\":0,\"islandPriority\":100,"
                + "\"islandTimeout\":0,\"dismissIsland\":false,\"islandOrder\":true,"
                + "\"expandedTime\":0,\"maxSize\":false,\"clickDirectIntent\":false,"
                + "\"appContentDescription\":\"解锁状态\"}");
        FaceIslandReflect.call(data, "setView", new FaceIslandHostView(context, owner, cycle, debug));
        return data;
    }
}
