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
data class MiMoOutcome(val ok: Boolean, val text: String?, val error: String?)

data class MiMoState(val ready: Boolean, val detail: String)

object MiMoClient {
    private val uri = Uri.parse(MiMoProtocol.URI)

    fun generate(
        context: Context,
        prompt: String,
        maxTokens: Int,
        temperature: Double,
        timeoutMs: Long = MiMoProtocol.DEFAULT_TIMEOUT_MS,
    ): String? = request(context, prompt, maxTokens, temperature, timeoutMs).text

    /** 与 [generate] 相同，但保留失败原因，供设置页展示。 */
    fun request(
        context: Context,
        prompt: String,
        maxTokens: Int,
        temperature: Double,
        timeoutMs: Long = MiMoProtocol.DEFAULT_TIMEOUT_MS,
    ): MiMoOutcome {
        if (prompt.isBlank()) return MiMoOutcome(false, null, "blank-prompt")
        val extras = Bundle().apply {
            putString(MiMoProtocol.KEY_PROMPT, prompt)
            putInt(MiMoProtocol.KEY_MAX_TOKENS, MiMoProtocol.clampTokens(maxTokens))
            putDouble(MiMoProtocol.KEY_TEMPERATURE, temperature)
            putLong(MiMoProtocol.KEY_TIMEOUT_MS, MiMoProtocol.clampTimeout(timeoutMs))
        }
        return try {
            val reply = context.contentResolver.call(uri, MiMoProtocol.METHOD_GENERATE, null, extras)
                ?: return MiMoOutcome(false, null, "provider-null")
            val ok = reply.getBoolean(MiMoProtocol.KEY_OK, false)
            val text = reply.getString(MiMoProtocol.KEY_TEXT)
            if (ok && !text.isNullOrBlank()) {
                MiMoOutcome(true, text, null)
            } else {
                MiMoOutcome(false, null, reply.getString(MiMoProtocol.KEY_ERROR) ?: "unknown")
            }
        } catch (t: Throwable) {
            // provider 不存在（模块未安装/被冻结）或调用被系统拒绝
            MiMoOutcome(false, null, "ipc:${t.javaClass.simpleName}")
        }
    }

    /** 端侧 worker 状态：ready=false 时 detail 说明卡在哪一层。 */
    fun state(context: Context): MiMoState = try {
        val reply = context.contentResolver.call(uri, MiMoProtocol.METHOD_STATE, null, Bundle())
        MiMoState(
            ready = reply?.getBoolean(MiMoProtocol.KEY_READY, false) == true,
            detail = reply?.getString(MiMoProtocol.KEY_DETAIL) ?: "provider-empty",
        )
    } catch (t: Throwable) {
        MiMoState(false, "ipc:${t.javaClass.simpleName}")
    }

    fun ready(context: Context): Boolean = state(context).ready
}
