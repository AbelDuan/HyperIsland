package io.github.hyperisland.mimo

/**
 * 端侧 MiMo（玄戒 O3）调用链的公共常量。
 *
 * 两个进程共用：
 *  - 模块 App 进程：ContentProvider（[io.github.hyperisland.mimo.MiMoBrokerProvider]）负责排队与回传；
 *  - 小米 AI 服务进程（com.xiaomi.aiservice）：注入的 [MiMoWorker] 负责真正调用系统 LLMKit。
 *  - SystemUI 进程：只通过 [MiMoClient] 走 provider，不直接碰系统类。
 */
object MiMoProtocol {
    /** 小米 AI 服务包名，同时是 Xposed 作用域里的目标进程。 */
    const val AI_SERVICE_PACKAGE = "com.xiaomi.aiservice"

    /** 系统端侧模型 API 名，来自小米 AI 服务 4.2.x 的 mimo LoRA 插件。 */
    const val API = "mimo_lora_offline_xiaoai"

    /** 模块 App 内的桥接 provider。导出给 SystemUI（uid 1000）调用。 */
    const val AUTHORITY = "io.github.hyperisland.mimo"
    const val URI = "content://$AUTHORITY"

    const val METHOD_ATTACH = "attach"
    const val METHOD_GENERATE = "generate"
    const val METHOD_STATE = "state"

    const val KEY_WORKER = "worker"
    const val KEY_REPLY = "reply"
    const val KEY_ID = "id"
    const val KEY_PROMPT = "prompt"
    const val KEY_TIMEOUT_MS = "timeoutMs"
    const val KEY_MAX_TOKENS = "maxTokens"
    const val KEY_TEMPERATURE = "temperature"
    const val KEY_OK = "ok"
    const val KEY_TEXT = "text"
    const val KEY_ERROR = "error"
    const val KEY_READY = "ready"
    const val KEY_DETAIL = "detail"
    const val KEY_STAGE = "stage"

    const val MSG_JOB = 1
    const val MSG_RESULT = 2
    const val MSG_STATE = 3
    const val MSG_ATTACH_ACK = 4

    /**
     * worker → broker 的注册通道。
     *
     * 不用 ContentProvider 注册：Android 11+ 的包可见性过滤会让 com.xiaomi.aiservice
     * （其 <queries> 里没有本模块）在 ContentResolver.call 时抛
     * IllegalArgumentException: Unknown authority io.github.hyperisland.mimo。
     * 指向具体组件的显式广播不受这层过滤影响。
     */
    const val BROKER_PACKAGE = "io.github.hyperisland"
    const val ATTACH_RECEIVER = "io.github.hyperisland.mimo.MiMoAttachReceiver"
    const val ACTION_ATTACH = "io.github.hyperisland.mimo.action.ATTACH"

    const val MIN_TOKENS = 16
    const val MAX_TOKENS = 512

    const val DEFAULT_TIMEOUT_MS = 20_000L
    const val MAX_TIMEOUT_MS = 90_000L

    /** AI 摘要引擎：在线 OpenAI 兼容接口。 */
    const val ENGINE_ONLINE = "online"

    /** AI 摘要引擎：玄戒设备系统端侧 MiMo（无需 URL / Key / 模型名）。 */
    const val ENGINE_LOCAL = "local"

    fun clampTokens(value: Int): Int = value.coerceIn(MIN_TOKENS, MAX_TOKENS)

    fun clampTimeout(value: Long): Long = value.coerceIn(2_000L, MAX_TIMEOUT_MS)
}
