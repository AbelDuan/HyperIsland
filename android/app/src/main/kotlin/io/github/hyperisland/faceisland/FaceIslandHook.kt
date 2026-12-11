package io.github.hyperisland.faceisland

import io.github.hyperisland.xposed.ConfigManager
import io.github.hyperisland.xposed.log
import io.github.hyperisland.xposed.logError
import io.github.hyperisland.xposed.utils.ParamCompat
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam

/**
 * 人脸解锁岛的端口：把移植自 SuperIsland 的视图级实现挂到 HyperIsland 的模块入口上。
 *
 * 与旧的「通知 + 岛模板」实现二选一：
 *  - `classic` 走 [io.github.hyperisland.xposed.hook.SystemUI.extensions.FaceUnlockStateHook]
 *  - `native_super`（默认）走这里，直接在锁屏上绘制超级岛/中岛解锁动画
 */
object FaceIslandHook {

    private const val TAG = "HyperIsland[FaceIsland]"

    /** 只在这两个目标里注册；插件通常被 SystemUI 以类加载器方式载入，入口另由 HookRegistrar 处理。 */
    fun install(module: XposedModule, param: PackageLoadedParam) {
        val classLoader = ParamCompat.defaultClassLoaderOrNull(param) ?: return
        try {
            com.leon.superisland.module.RuntimeSettings.bind(module)
            com.leon.superisland.module.HookRegistrar.register(
                module,
                param.packageName,
                classLoader,
            )
            module.log { "$TAG: native engine registered for ${param.packageName}" }
        } catch (throwable: Throwable) {
            module.logError("$TAG: register failed: ${throwable.message}")
        }
    }

    /** 当前是否启用原生视图引擎（面板写入，SystemUI 与插件进程共用）。 */
    fun isNativeEngine(): Boolean = FaceIslandPrefs.isNativeEngine()

    /** 人脸岛总开关。 */
    fun isEnabled(): Boolean = ConfigManager.getBoolean("pref_face_unlock_island", false)
}
