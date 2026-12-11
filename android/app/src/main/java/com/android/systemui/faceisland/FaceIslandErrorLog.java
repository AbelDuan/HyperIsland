package com.android.systemui.faceisland;

import android.os.SystemClock;
import java.util.LinkedHashMap;
import java.util.Map;

/** 视图层错误日志入口：同一消息 5 秒内只报一次，避免逐帧回调刷屏。 */
final class FaceIslandErrorLog {
    private static final long WINDOW_MS = 5000L;
    private static final int MAX_KEYS = 32;
    private static final Map<String, Long> RECENT = new LinkedHashMap<String, Long>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > MAX_KEYS;
        }
    };

    private FaceIslandErrorLog() { }

    static void error(String message, Throwable error) {
        report(message, error);
    }

    /** 能力探测：反射找不到成员属于正常结果，不当作错误记录。 */
    static void probe(String message, Throwable error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < 6; depth++) {
            if (current instanceof NoSuchMethodException
                    || current instanceof NoSuchFieldException
                    || current instanceof ClassNotFoundException) return;
            current = current.getCause();
        }
        report(message, error);
    }

    private static void report(String message, Throwable error) {
        long now = SystemClock.uptimeMillis();
        synchronized (RECENT) {
            Long last = RECENT.get(message);
            if (last != null && now - last < WINDOW_MS) return;
            RECENT.put(message, now);
        }
        com.leon.superisland.module.RuntimeSettings.persistError("SuperIsland", message, error);
    }
}
