package io.github.hyperisland.mimo

import android.content.Context
import android.net.Uri
import android.os.Bundle

/**
 * SystemUI（或任意有 Context 的进程）调用模块 App 侧 [MiMoBrokerProvider] 的入口。
 *
 * 只做两件事：把 prompt 交出去、把端侧模型的文本拿回来；失败返回 null，由调用方回退到默认文本。
 * 不直接接触 `com.xiaomi.aiservice` 的类，避免在 SystemUI 里加载系统私有 SDK。
 */
object MiMoClient {
    private val uri = Uri.parse(MiMoProtocol.URI)

    fun generate(
        context: Context,
        prompt: String,
        maxTokens: Int,
        temperature: Double,
        timeoutMs: Long = MiMoProtocol.DEFAULT_TIMEOUT_MS,
    ): String? {
        if (prompt.isBlank()) return null
        val extras = Bundle().apply {
            putString(MiMoProtocol.KEY_PROMPT, prompt)
            putInt(MiMoProtocol.KEY_MAX_TOKENS, MiMoProtocol.clampTokens(maxTokens))
            putDouble(MiMoProtocol.KEY_TEMPERATURE, temperature)
            putLong(MiMoProtocol.KEY_TIMEOUT_MS, MiMoProtocol.clampTimeout(timeoutMs))
        }
        return try {
            val reply = context.contentResolver.call(uri, MiMoProtocol.METHOD_GENERATE, null, extras)
            if (reply?.getBoolean(MiMoProtocol.KEY_OK, false) == true) {
                reply.getString(MiMoProtocol.KEY_TEXT)?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        } catch (_: Throwable) {
            // provider 不存在（模块未安装/被冻结）或调用超时，交给上层回退
            null
        }
    }

    /** 端侧 worker 是否已就绪；仅在设置页做提示用。 */
    fun ready(context: Context): Boolean = try {
        context.contentResolver.call(uri, MiMoProtocol.METHOD_STATE, null, Bundle())
            ?.getBoolean(MiMoProtocol.KEY_READY, false) == true
    } catch (_: Throwable) {
        false
    }
}
