package io.github.hyperisland.mimo

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 注入到 `com.xiaomi.aiservice` 主进程的端侧模型 worker。
 *
 * 与 broker 的通道参考 LocalAiNotif-For-HyperOS 的做法：
 *  - broker 的 provider 在 onCreate 里 grantUriPermission 让 aiservice 可见（包可见性过滤），
 *    worker 因此可以用 ContentResolver.call 到 `content://io.github.hyperisland.mimo` 主动 claim/complete；
 *  - 任务是一张待领取队列：broker 入队后 bindService(LLMManagerService) 唤醒本进程并保持绑定一段时间；
 *    这里 hook onBind(Intent) 收到唤醒 → 轮询 claim → 推理 → complete，不需要双向 Messenger；
 *  - 模型初始化/推理仍旧反射 [LLMKit]（见下面 ensureKit/initModel/generate）。
 *
 * 本类不得引用 Compose / 模块界面相关的任何类，避免在 AI 服务进程触发无关初始化。
 */
object MiMoWorker {
    private const val TAG = "HyperIsland[MiMoWorker]"

    /** AIService 在“模型已初始化”时返回的 code。 */
    private const val INIT_ALREADY_INITIALIZED = 10804
    private const val INIT_TIMEOUT_MS = 30_000L
    private const val CHAT_TIMEOUT_MS = 90_000L
    private const val LLM_SERVICE_CLASS = "com.xiaomi.aiservice.llmmanager.LLMManagerService"
    private const val ACTIVE_WINDOW_MS = 20_000L
    private const val POLL_MIN_MS = 150L
    private const val POLL_MAX_MS = 1_500L
    private const val BUSY_HEARTBEAT_MS = 600L
    private const val PROBE_BACKOFF_MS = 10_000L

    @Volatile
    private var started = false

    private var loader: ClassLoader? = null
    private var handler: Handler? = null
    @Volatile
    private var appContext: Context? = null
    private val inference = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "HyperIsland-MiMo-Infer").apply { isDaemon = true }
    }

    private var kit: Any? = null
    private var host: Any? = null
    private var settings: Any? = null
    private var initialized = false

    @Volatile
    private var status = "starting"

    /** 唤醒后的活跃窗口结束时刻；窗口内才轮询 claim，空闲后不再去碰 provider 以免拉起模块进程。 */
    private var activeUntil = 0L
    private var pollScheduled = false
    private var pollDelayMs = POLL_MIN_MS
    private var busy = false
    private var nextProbeAt = 0L

    private val pollTask = Runnable { poll() }

    fun install(module: XposedModule, classLoader: ClassLoader) {
        val process = runCatching { Application.getProcessName() }.getOrNull()
        if (process != MiMoProtocol.AI_SERVICE_PACKAGE) {
            Log.i(TAG, "skip: process=$process")
            return
        }
        synchronized(this) {
            if (started) return
            started = true
        }
        loader = classLoader
        val thread = HandlerThread("HyperIsland-MiMo").apply { start() }
        handler = Handler(thread.looper)
        Log.i(TAG, "worker installed in AIService process")
        handler?.post { awaitContext() }
        hookLlmServiceBind(module, classLoader)
    }

    /** broker 入队后会 bindService(LLMManagerService)：onBind 被调用就代表“可能来活了”，立刻去 claim。 */
    private fun hookLlmServiceBind(module: XposedModule, classLoader: ClassLoader) {
        runCatching {
            val service = Class.forName(LLM_SERVICE_CLASS, false, classLoader)
            val onBind = service.declaredMethods.firstOrNull {
                it.name == "onBind" && it.parameterCount == 1
            } ?: throw NoSuchMethodException("$LLM_SERVICE_CLASS.onBind(Intent)")
            onBind.isAccessible = true
            module.hook(onBind).intercept { chain ->
                wake()
                chain.proceed()
            }
            Log.i(TAG, "LLMManagerService.onBind hooked")
        }.onFailure {
            Log.w(TAG, "hook LLMManagerService.onBind failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun wake() {
        handler?.post {
            activeUntil = SystemClock.elapsedRealtime() + ACTIVE_WINDOW_MS
            pollDelayMs = POLL_MIN_MS
            schedulePoll(0L)
        }
    }

    private fun schedulePoll(delayMs: Long) {
        if (pollScheduled) return
        val h = handler ?: return
        pollScheduled = true
        h.postDelayed(pollTask, delayMs)
    }

    private fun poll() {
        pollScheduled = false
        val h = handler ?: return
        val ctx = appContext
        if (ctx == null) {
            schedulePoll(250L)
            return
        }
        if (busy) {
            // 推理进行中：继续给 broker 心跳，让它知道 worker 还活着（没被 umms 杀），
            // 否则 broker 会在静默 2.5s 后把任务重新排队并重新唤醒。
            brokerCall(ctx, MiMoProtocol.METHOD_WORKER_STATUS, Bundle().apply {
                putString(MiMoProtocol.KEY_STAGE, status)
            })
            schedulePoll(BUSY_HEARTBEAT_MS)
            return
        }
        if (SystemClock.elapsedRealtime() > activeUntil) return
        val claimed = brokerCall(ctx, MiMoProtocol.METHOD_CLAIM, Bundle().apply {
            putString(MiMoProtocol.KEY_STAGE, status)
        })
        val id = claimed?.getString(MiMoProtocol.KEY_ID)
        if (claimed == null || id == null) {
            val now = SystemClock.elapsedRealtime()
            if (!initialized && now >= nextProbeAt) {
                // 空闲探活：模型没初始化过就 init 一次并上报阶段（设置页「刷新状态」靠它看到 ready）。
                // 失败也退避 10s，避免每次 claim 都重复 init。
                nextProbeAt = now + PROBE_BACKOFF_MS
                busy = true
                inference.execute {
                    val r = runCatching {
                        awaitAppContext()
                        ensureKit()
                        if (!initialized) initModel()
                    }
                    if (r.isFailure) report("error:" + describe(r.exceptionOrNull()))
                    busy = false
                    h.post {
                        activeUntil = SystemClock.elapsedRealtime() + ACTIVE_WINDOW_MS
                        pollDelayMs = POLL_MIN_MS
                        schedulePoll(0L)
                    }
                }
                return
            }
            pollDelayMs = (pollDelayMs * 2).coerceAtMost(POLL_MAX_MS)
            schedulePoll(pollDelayMs)
            return
        }
        val token = claimed.getString(MiMoProtocol.KEY_TOKEN).orEmpty()
        val prompt = claimed.getString(MiMoProtocol.KEY_PROMPT).orEmpty()
        val maxTokens = claimed.getInt(MiMoProtocol.KEY_MAX_TOKENS, 64)
        val temperature = claimed.getDouble(MiMoProtocol.KEY_TEMPERATURE, 0.1)
        busy = true
        inference.execute {
            val result = runCatching {
                awaitAppContext()
                ensureKit()
                if (!initialized) initModel()
                generate(prompt, maxTokens, temperature)
            }
            val extras = Bundle().apply {
                putString(MiMoProtocol.KEY_ID, id)
                putString(MiMoProtocol.KEY_TOKEN, token)
                putBoolean(MiMoProtocol.KEY_OK, result.isSuccess)
                if (result.isSuccess) {
                    putString(MiMoProtocol.KEY_TEXT, result.getOrNull().orEmpty())
                } else {
                    val reason = describe(result.exceptionOrNull())
                    putString(MiMoProtocol.KEY_ERROR, reason)
                    report("error:$reason")
                }
            }
            val done = brokerCall(ctx, MiMoProtocol.METHOD_COMPLETE, extras)
            if (done?.getBoolean(MiMoProtocol.KEY_OK) != true) {
                Log.w(TAG, "complete rejected for $id: ${done?.getString(MiMoProtocol.KEY_ERROR)}")
            }
            busy = false
            h.post {
                activeUntil = SystemClock.elapsedRealtime() + ACTIVE_WINDOW_MS
                pollDelayMs = POLL_MIN_MS
                schedulePoll(0L)
            }
        }
    }

    private fun brokerCall(context: Context, method: String, extras: Bundle): Bundle? = try {
        context.contentResolver.call(Uri.parse(MiMoProtocol.URI), method, null, extras)
    } catch (t: Throwable) {
        Log.w(TAG, "broker call $method failed: ${t.javaClass.simpleName}: ${t.message}")
        null
    }

    private fun awaitContext() {
        val context = currentApplication()
        if (context == null) {
            handler?.postDelayed({ awaitContext() }, 200L)
            return
        }
        appContext = context.applicationContext ?: context
    }

    /** 首次推理前确保 Application 已创建（onPackageLoaded 早于 Application.onCreate）。 */
    private fun awaitAppContext() {
        if (appContext != null) return
        var waited = 0L
        while (waited < 5_000L) {
            currentApplication()?.let { appContext = it.applicationContext ?: it }
            if (appContext != null) return
            Thread.sleep(100L)
            waited += 100L
        }
        throw IllegalStateException("context-unavailable")
    }

    private fun currentApplication(): Context? = runCatching {
        val activityThread = Class.forName("android.app.ActivityThread")
        val method = activityThread.getDeclaredMethod("currentApplication")
        method.isAccessible = true
        method.invoke(null) as? Context
    }.getOrNull()

    // ── 反射：小米 LLMKit ──────────────────────────────────────────────────────

    /** 阶段上报给 broker（供设置页「状态」行显示）。 */
    private fun report(stage: String) {
        status = stage
        val ctx = appContext ?: return
        runCatching {
            brokerCall(ctx, MiMoProtocol.METHOD_WORKER_STATUS, Bundle().apply {
                putString(MiMoProtocol.KEY_STAGE, stage)
            })
        }.onFailure { Log.w(TAG, "report($stage) failed: ${it.javaClass.simpleName}") }
    }

    private fun cls(name: String): Class<*> = Class.forName(name, true, loader)

    private fun ensureKit() {
        if (kit != null) return
        val hostClass = cls("com.xiaomi.taiyi.sdk.base.data.AIHost")
        host = hostClass
            .getConstructor(String::class.java, String::class.java, String::class.java)
            .newInstance(MiMoProtocol.API, null, null)

        val protocolClass = cls("com.xiaomi.taiyi.sdk.llm.data.TaskProtocol")
        val protocol = protocolClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        protocol.setInt("setSwitch", 1)
        protocol.setInt("setRetry", 1)
        protocol.setInt("setAppMode", 1)
        protocol.setInt("setPriority", 255)
        protocol.setInt("setSync", 1)
        protocol.setInt("setDuration", 2)
        protocol.setInt("setFrequency", 2)
        protocol.setInt("setVolume", 0)
        protocol.setInt("setMaxRetryNum", 3)
        protocol.setLong("setRetryInterval", 500L)
        protocol.setLong("setTimeout", 600_000L)
        protocol.setInt("setLevel", 1)
        protocol.call("setMethod", String::class.java to "postChat")

        settings = cls("com.xiaomi.taiyi.sdk.llm.data.LLMSettings")
            .getConstructor(
                hostClass,
                protocolClass,
                Integer::class.java,
                String::class.java,
            )
            .newInstance(host, protocol, Integer.valueOf(-1), "NLSearch")

        kit = cls("com.xiaomi.taiyi.sdk.llm.api.LLMKit")
            .getConstructor(Context::class.java)
            .newInstance(appContext)
        Log.i(TAG, "LLMKit reflected")
        report("llmkit")
    }

    private fun initModel() {
        val kitRef = kit ?: throw IllegalStateException("kit-unavailable")
        val protocolClass = cls("com.xiaomi.taiyi.sdk.llm.data.TaskProtocol")
        val protocol = protocolClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        protocol.setInt("setPriority", 50)
        protocol.call("setMethod", String::class.java to "init")

        val hostClass = cls("com.xiaomi.taiyi.sdk.base.data.AIHost")
        val taskClass = cls("com.xiaomi.taiyi.sdk.llm.data.LLMTask")
        val callbackClass = cls("com.xiaomi.taiyi.sdk.llm.api.TaskCallback")

        val task = kitRef.call("build", hostClass to host, protocolClass to protocol)
            ?: throw IllegalStateException("build-task-failed")
        val latch = CountDownLatch(1)
        var statusCode = -1
        var code = -1
        var nestedCode = -1
        var specCode = -1

        val callback = newCallback(callbackClass) { response ->
            statusCode = (response.call("getStatus") as? Int) ?: -1
            code = (response.call("getCode") as? Int) ?: -1
            val complete = response.call("isComplete") as? Boolean ?: false
            if (statusCode == 7 && code == INIT_ALREADY_INITIALIZED) {
                val ai = response.call("getResponse")
                if (ai != null) {
                    nestedCode = (ai.call("getCode") as? Int) ?: -1
                    val body = ai.call("getBody")
                    specCode = (body?.call("getSpecCode") as? Int) ?: -1
                }
            }
            if (complete) latch.countDown()
        }
        task.call("setCallback\$llm_release", callbackClass to callback)
        kitRef.call("init", taskClass to task)

        if (!latch.await(INIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            throw IllegalStateException("init-timeout")
        }
        val cold = statusCode == 7 && code == 0
        val warm = statusCode == 7 && code == INIT_ALREADY_INITIALIZED &&
            nestedCode == INIT_ALREADY_INITIALIZED && specCode == 0
        if (!cold && !warm) {
            throw IllegalStateException("init-failed:status=$statusCode,code=$code")
        }
        initialized = true
        status = "ready"
        Log.i(TAG, "model ready (${if (warm) "warm" else "cold"})")
        report("ready")
    }

    private fun generate(prompt: String, maxTokens: Int, temperature: Double): String {
        val kitRef = kit ?: throw IllegalStateException("kit-unavailable")
        val messageClass = cls("com.xiaomi.taiyi.sdk.llm.data.ChatRequest\$Message")
        val requestClass = cls("com.xiaomi.taiyi.sdk.llm.data.ChatRequest")
        val callbackClass = cls("com.xiaomi.taiyi.sdk.llm.api.TaskCallback")
        val settingsClass = cls("com.xiaomi.taiyi.sdk.llm.data.LLMSettings")

        val message = messageClass.getConstructor(String::class.java, String::class.java)
            .newInstance("user", prompt)
        val request = requestClass.getConstructor(
            String::class.java,
            List::class.java,
            List::class.java,
            java.lang.Double.TYPE,
            Integer::class.java,
            java.lang.Boolean.TYPE,
            java.lang.Boolean.TYPE,
        ).newInstance(
            MiMoProtocol.API,
            listOf(message),
            null,
            temperature,
            Integer.valueOf(MiMoProtocol.clampTokens(maxTokens)),
            true,
            false,
        )

        val latch = CountDownLatch(1)
        val builder = StringBuilder()
        var failure: String? = null

        val callback = newCallback(callbackClass) { response ->
            val complete = response.call("isComplete") as? Boolean ?: false
            val ok = response.call("isOK") as? Boolean ?: false
            val taskStatus = (response.call("getStatus") as? Int) ?: -1
            val body = response.call("getResponse")?.call("getBody")
            if (body != null) {
                val fragment = body.call(
                    "getString",
                    String::class.java to "ans",
                    String::class.java to "",
                ) as? String
                if (!fragment.isNullOrEmpty()) {
                    if (taskStatus > 6) {
                        builder.setLength(0)
                        builder.append(fragment)
                    } else {
                        builder.append(fragment)
                    }
                }
            }
            if (complete) {
                if (!ok) failure = "chat-failed:status=$taskStatus"
                latch.countDown()
            }
        }

        kitRef.call(
            "postChat",
            requestClass to request,
            callbackClass to callback,
            settingsClass to settings,
        )
        if (!latch.await(CHAT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            runCatching { kitRef.call("cancel", String::class.java to MiMoProtocol.API) }
            throw IllegalStateException("chat-timeout")
        }
        failure?.let { throw IllegalStateException(it) }
        val text = clean(builder.toString())
        if (text.isEmpty()) throw IllegalStateException("empty-result")
        return text
    }

    private fun newCallback(callbackClass: Class<*>, onResponse: (Any) -> Unit): Any =
        Proxy.newProxyInstance(callbackClass.classLoader, arrayOf(callbackClass)) { proxy, method, args ->
            when (method.name) {
                "onChange" -> {
                    val response = args?.firstOrNull()
                    if (response != null) {
                        runCatching { onResponse(response) }
                            .onFailure { Log.w(TAG, "callback failed: ${it.javaClass.simpleName}") }
                    }
                    null
                }
                "toString" -> "HyperIslandMiMoCallback"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                else -> null
            }
        }

    private fun clean(value: String): String {
        var text = value.trim()
        while (text.endsWith("<|im_end|>")) {
            text = text.removeSuffix("<|im_end|>").trim()
        }
        return text
    }

    private fun describe(error: Throwable?): String {
        val root = generateSequence(error) { it.cause }.lastOrNull() ?: return "unknown"
        val message = "${root.javaClass.simpleName}: ${root.message.orEmpty()}".trim()
        status = "error"
        Log.w(TAG, "job failed — $message")
        return message
    }

    // ── 反射小工具 ────────────────────────────────────────────────────────────

    private fun Any.call(name: String, vararg args: Pair<Class<*>, Any?>): Any? {
        val types = args.map { it.first }.toTypedArray()
        val values = args.map { it.second }.toTypedArray()
        val method = javaClass.methods.firstOrNull {
            it.name == name && it.parameterCount == types.size &&
                it.parameterTypes.indices.all { index -> it.parameterTypes[index].isAssignableFrom(types[index]) }
        } ?: error("no method $name/${types.size} on ${javaClass.name}")
        method.isAccessible = true
        return method.invoke(this, *values)
    }

    private fun Any.setInt(name: String, value: Int) {
        call(name, Int::class.javaPrimitiveType!! to value)
    }

    private fun Any.setLong(name: String, value: Long) {
        call(name, Long::class.javaPrimitiveType!! to value)
    }
}
