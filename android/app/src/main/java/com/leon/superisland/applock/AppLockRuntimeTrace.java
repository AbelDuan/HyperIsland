package com.leon.superisland.applock;

import android.util.Log;
import com.leon.superisland.module.RuntimeSettings;

/** 输出应用锁来源日志，避免在安全中心初始化锁屏控制器。 */
public final class AppLockRuntimeTrace {
    private AppLockRuntimeTrace() { }

    public static void event(String name, long session, long attempt, String detail) {
        if (RuntimeSettings.diagnosticEnabled()) {
            String message = "APPLOCK " + name + " session=" + session + " attempt=" + attempt + " " + detail;
            Log.i("SuperIsland", message);
            RuntimeSettings.persistLog(Log.INFO, "SuperIsland", message, null);
        }
    }

    public static void error(String name, Throwable error) {
        Log.w("SuperIsland", "APPLOCK " + name, error);
        RuntimeSettings.persistError("SuperIsland", "APPLOCK " + name, error);
    }
}
