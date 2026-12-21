package io.github.hyperisland.mimo

/**
 * 端侧 MiMo（玄戒 O3）调用链的公共常量。
 *
 * 三个进程共用：
 *  - 模块 App 进程：ContentProvider（[io.github.hyperisland.mimo.MiMoBrokerProvider]）持有任务队列；
 *  - 小米 AI 服务进程（com.xiaomi.aiservice）：注入的 [MiMoWorker] 领取任务并反射 LLMKit 推理；
 *  - SystemUI 进程：只通过 [MiMoClient] 调 provider 的 `generate` / `state`。
 *
 * 注册/回传不靠 Messenger：broker 的 provider 用 grantUriPermission 让 aiservice 可见后，
 * worker 直接 `claim` / `complete`（参考 LocalAiNotif-For-HyperOS 的队列+租约思路）。
 */
object MiMoProtocol {
    /** 小米 AI 服务包名，同时是 Xposed 作用域里的目标进程。 */
    const val AI_SERVICE_PACKAGE = "com.xiaomi.aiservice"

    /** 系统端侧模型 API 名，来自小米 AI 服务 4.2.x 的 mimo LoRA 插件。 */
    const val API = "mimo_lora_offline_xiaoai"

    /** 模块 App 内的桥接 provider。导出给 SystemUI（uid 1000）与 aiservice 调用。 */
    const val AUTHORITY = "io.github.hyperisland.mimo"
    const val URI = "content://$AUTHORITY"

    /**
     * 给 aiservice 的可见性授权落点。broker 的 provider onCreate 里
     * `grantUriPermission(com.xiaomi.aiservice, content://AUTHORITY/_mimo_visibility, FLAG_GRANT_READ_URI_PERMISSION)`，
     * Android 11+ 的包可见性过滤之后 aiservice 才能解析到本 provider 的 authority。
     * 这个路径本身没有数据，仅用于授权可见性。
     */
    const val VISIBILITY_URI = "$URI/_mimo_visibility"

    const val METHOD_GENERATE = "generate"
    const val METHOD_STATE = "state"
    /** worker → broker：领取一条待处理任务（返回任务字段；没有则返回 null）。 */
    const val METHOD_CLAIM = "claim"
    /** worker → broker：提交推理结果（KEY_ID + KEY_TOKEN + KEY_OK/KEY_TEXT/KEY_ERROR）。 */
    const val METHOD_COMPLETE = "complete"
    /** worker → broker：上报阶段（attached / llmkit / ready / error:...）。 */
    const val METHOD_WORKER_STATUS = "workerStatus"

    const val KEY_ID = "id"
    const val KEY_TOKEN = "leaseToken"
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

    const val MIN_TOKENS = 16
    const val MAX_TOKENS = 512

    const val DEFAULT_TIMEOUT_MS = 20_000L
    const val MAX_TIMEOUT_MS = 90_000L

    /** 任务租约：worker claim 后多久没完成可被重新领取（worker 进程被 umms 杀掉时靠它恢复）。 */
    const val LEASE_MS = 25_000L
    /** 唤醒绑定保留时长：broker bindService 拉起 aiservice 后保持这么久，避免进程立刻掉成 cached。 */
    const val WAKE_HOLD_MS = 15_000L

    /** AI 摘要引擎：在线 OpenAI 兼容接口。 */
    const val ENGINE_ONLINE = "online"

    /** AI 摘要引擎：玄戒设备系统端侧 MiMo（无需 URL / Key / 模型名）。 */
    const val ENGINE_LOCAL = "local"

    fun clampTokens(value: Int): Int = value.coerceIn(MIN_TOKENS, MAX_TOKENS)

    fun clampTimeout(value: Long): Long = value.coerceIn(2_000L, MAX_TIMEOUT_MS)
}
