package io.github.hyperisland.faceisland

import android.content.SharedPreferences
import io.github.hyperisland.xposed.ConfigManager

/**
 * 把 HyperIsland 的远程配置包装成 [SharedPreferences]，供移植自 SuperIsland 的人脸岛代码透明读取。
 *
 * 移植过来的 `com.leon.superisland.module.RuntimeSettings` 原本读独立的
 * `super_island_settings` 远程偏好；这里把它的键名翻译成本模块的 `pref_face_unlock_island*`
 * 键，于是那套代码一行不改，配置也统一在 HyperIsland 面板里维护。
 */
class FaceIslandPrefs private constructor() : SharedPreferences {

    private fun boolean(key: String, defValue: Boolean): Boolean = when {
        // 引擎开关：人脸岛总开关 + 原生视图引擎
        key == KEY_MODULE_ENABLED || key == KEY_LOCKSCREEN_ENABLED -> nativeEngineEnabled()
        key == KEY_DIAGNOSTIC_ENABLED -> ConfigManager.getBoolean(KEY_DEBUG_LOG, false)
        // 应用锁（安全中心）、键盘类、中岛深色背景、指纹隐藏都不在本分支范围，固定关闭
        key.startsWith("app_lock") || key.startsWith("lockscreen_pin") -> false
        else -> ConfigManager.getBoolean(key, defValue)
    }

    private fun string(key: String, defValue: String?): String? = when (key) {
        // 固定磨砂超级岛：只在锁屏画超级岛，不铺中岛，不叠半透明模糊
        KEY_FACE_ANIMATION_MODE -> MODE_SUPER_ONLY
        KEY_MATERIAL_STYLE -> MATERIAL_FROST
        KEY_MATERIAL_BACKGROUND_MODE -> "light"
        KEY_LOCK_STYLE -> LOCK_STYLE_CLASSIC
        KEY_COLLAPSE_MODE -> COLLAPSE_DESKTOP
        KEY_SUCCESS_GLYPH_MODE -> ConfigManager.getString(KEY_NATIVE_GLYPH, defValue ?: "")
        else -> ConfigManager.getString(key, defValue ?: "")
    }

    private fun int(key: String, defValue: Int): Int = when (key) {
        // 中岛不显示，尺寸保持默认，避免上游按比例算布局时取到零
        KEY_MIDDLE_SCALE_PERCENT -> 100
        KEY_WIDTH_PERCENT -> ConfigManager.getInt(KEY_NATIVE_WIDTH_PERCENT, defValue)
        else -> ConfigManager.getInt(key, defValue)
    }

    private fun long(key: String, defValue: Long): Long = when (key) {
        KEY_DESKTOP_EXIT_HOLD_MS -> ConfigManager.getInt(KEY_NATIVE_DESKTOP_HOLD_MS, defValue.toInt()).toLong()
        else -> {
            val text = ConfigManager.getString(key, "")
            text.toLongOrNull() ?: ConfigManager.getDouble(key, defValue.toDouble()).toLong()
        }
    }

    /** 默认保留模块自带的解锁岛；只有面板显式选择 `native_super` 才启用本 fork 的磨砂超级岛。 */
    private fun nativeEngineEnabled(): Boolean =
        ConfigManager.getBoolean("pref_face_unlock_island", false) &&
            ConfigManager.getString(KEY_ENGINE, ENGINE_CLASSIC) == ENGINE_NATIVE

    override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()

    override fun getString(key: String, defValue: String?): String? = string(key, defValue)

    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String> =
        defValues ?: mutableSetOf()

    override fun getInt(key: String, defValue: Int): Int = int(key, defValue)

    override fun getLong(key: String, defValue: Long): Long = long(key, defValue)

    override fun getFloat(key: String, defValue: Float): Float = ConfigManager.getFloat(key, defValue)

    override fun getBoolean(key: String, defValue: Boolean): Boolean = boolean(key, defValue)

    override fun contains(key: String): Boolean = when (key) {
        KEY_MODULE_ENABLED, KEY_LOCKSCREEN_ENABLED -> nativeEngineEnabled()
        else -> ConfigManager.contains(key)
    }

    /** Hook 进程只读，写入一律走面板进程。 */
    override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException("read-only")

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    companion object {
        const val ENGINE_CLASSIC = "classic"
        const val ENGINE_NATIVE = "native_super"

        // 呈现方式固定为「仅超级岛」，材质固定磨砂；保留常量给适配层与上游代码对照
        const val MODE_SUPER_ONLY = "super_only"
        const val MATERIAL_FROST = "light_frost"
        const val LOCK_STYLE_CLASSIC = "classic"
        const val COLLAPSE_DESKTOP = "after_desktop"

        // 成功图案
        const val GLYPH_SMILE = "smile"
        const val GLYPH_CHECK = "check"
        const val GLYPH_LOOP = "dynamic_loop"

        const val KEY_ENGINE = "pref_face_unlock_island_engine"
        const val KEY_NATIVE_GLYPH = "pref_face_unlock_island_native_glyph"
        const val KEY_NATIVE_WIDTH_PERCENT = "pref_face_unlock_island_native_width_percent"
        const val KEY_NATIVE_DESKTOP_HOLD_MS = "pref_face_unlock_island_native_desktop_hold_ms"
        const val KEY_DEBUG_LOG = "pref_debug_log"

        // SuperIsland 侧的原始键名
        private const val KEY_MODULE_ENABLED = "module_enabled"
        private const val KEY_LOCKSCREEN_ENABLED = "lockscreen_enabled"
        private const val KEY_DIAGNOSTIC_ENABLED = "diagnostic_enabled"
        private const val KEY_FACE_ANIMATION_MODE = "face_animation_mode"
        private const val KEY_SUCCESS_GLYPH_MODE = "success_glyph_mode"
        private const val KEY_LOCK_STYLE = "lock_style"
        private const val KEY_MATERIAL_STYLE = "island_material_style"
        private const val KEY_MATERIAL_BACKGROUND_MODE = "island_material_background_mode"
        private const val KEY_COLLAPSE_MODE = "lockscreen_collapse_mode"
        private const val KEY_MIDDLE_SCALE_PERCENT = "middle_island_scale_percent"
        private const val KEY_WIDTH_PERCENT = "super_island_width_percent"
        private const val KEY_DESKTOP_EXIT_HOLD_MS = "super_island_desktop_exit_hold_ms"

        @Volatile
        private var instance: FaceIslandPrefs? = null

        @JvmStatic
        fun get(): FaceIslandPrefs = instance ?: synchronized(this) {
            instance ?: FaceIslandPrefs().also { instance = it }
        }

        /** 面板与入口共用的引擎判定：人脸岛开关打开且引擎为原生视图。 */
        @JvmStatic
        fun isNativeEngine(): Boolean = get().nativeEngineEnabled()
    }
}
