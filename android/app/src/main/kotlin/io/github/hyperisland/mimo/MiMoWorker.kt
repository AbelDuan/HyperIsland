package io.github.hyperisland.mimo

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Message
import android.os.Messenger
import android.util.Log
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 注入到 `com.xiaomi.aiservice` 主进程的端侧模型 worker。
 *
 * 小米 AI 服务把端侧 MiMo 封装在 `com.xiaomi.taiyi.sdk.llm.api.LLMKit` 里，只对系统应用开放
 * （服务端还要校验 appCode），所以在 AI 服务进程内侧直接反射调用是唯一不需要系统签名/密钥的方式：
 *
 * ```
 * LLMKit(context).init(build(AIHost(api), TaskProtocol("init")))
 * LLMKit(context).postChat(ChatRequest(api, [Message("user", text)], null, temp, maxTokens, true, false), cb, settings)
 * ```
 *
 * 任务通过 [MiMoBrokerProvider] 转发：worker 启动后把 [Messenger] 注册给 provider，
 * provider 收到 SystemUI 的 `generate` 请求后把 prompt 发给这里，结果原路回传。
 *
 * 本类不得引用 Compose / 模块界面相关的任何类，避免在 AI 服务进程触发无关初始化。
 */
object MiMoWorker {
    private const val TAG = "HyperIsland[MiMoWorker]"

    /** AIService 在“模型已初始化”时返回的 code。 */
    private const val INIT_ALREADY_INITIALIZED = 10804
    private const val INIT_TIMEOUT_MS = 30_000L
    private const val CHAT_TIMEOUT_MS = 90_000L
    private const val ATTACH_RETRY_MS = 2_000L
    private const val HEARTBEAT_MS = 3_000L

    @Volatile
    private var started = false

    private var loader: ClassLoader? = null
    private var handler: Handler? = null
    private var appContext: Context? = null
    private var broker: Messenger? = null
    private var replyTo: Messenger? = null
    private val inference = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "HyperIsland-MiMo-Infer").apply { isDaemon = true }
    }

    private var kit: Any? = null
    private var host: Any? = null
    private var settings: Any? = null
    private var initialized = false

    @Volatile
    private var status = "starting"

    @Volatile
    private var lastError: String? = null

    fun install(classLoader: ClassLoader) {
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
        handler = Handler(thread.looper) { message ->
            when (message.what) {
                MiMoProtocol.MSG_JOB -> onJob(message)
                MiMoProtocol.MSG_ATTACH_ACK -> onAttachAck(message)
                else -> Log.w(TAG, "unexpected message ${message.what}")
            }
            true
        }
        broker = Messenger(handler)
        Log.i(TAG, "worker installed in AIService process")
        handler?.post { awaitContext() }
        // provider 进程可能随时被回收，worker 定期重新注册（幂等），保证状态与回传通道可用
        handler?.postDelayed(heartbeat, HEARTBEAT_MS)
    }

    // ── 与 provider 的桥 ──────────────────────────────────────────────────────

    private fun awaitContext() {
        val context = currentApplication()
        if (context == null) {
            handler?.postDelayed({ awaitContext() }, 500L)
            return
        }
        appContext = context.applicationContext ?: context
        handler?.post { attach() }
    }

    private val attachRetry = object : Runnable {
        override fun run() {
            if (replyTo != null) return
            attach()
            handler?.postDelayed(this, ATTACH_RETRY_MS)
        }
    }

    /**
     * 通过显式广播把 worker 的 Messenger 注册给模块 App 进程。
     *
     * 原来走 `ContentResolver.call(content://io.github.hyperisland.mimo)`；Android 11+ 的
     * 包可见性过滤让 aiservice（它的 `<queries>` 里只有自家与 aicr）对模块 provider 抛
     * `Unknown authority io.github.hyperisland.mimo`，worker 永远注册不上。
     * broker 收到广播后用 `Message.replyTo` 回传它的回传通道（见 [onAttachAck]）。
     */
    private fun attach() {
        if (replyTo != null) return
        val context = appContext ?: return
        val messenger = broker ?: return
        handler?.removeCallbacks(attachRetry)
        val intent = Intent(MiMoProtocol.ACTION_ATTACH).apply {
            setClassName(MiMoProtocol.BROKER_PACKAGE, MiMoProtocol.ATTACH_RECEIVER)
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            putExtra(MiMoProtocol.KEY_WORKER, messenger)
        }
        runCatching { context.sendBroadcast(intent) }
            .onFailure { Log.w(TAG, "attach broadcast failed: ${it.javaClass.simpleName}: ${it.message}") }
        status = "waiting-broker"
        handler?.postDelayed(attachRetry, ATTACH_RETRY_MS)
    }

    private fun onAttachAck(message: Message) {
        val reply = message.replyTo
        if (reply == null) {
            Log.w(TAG, "attach ack without reply channel")
            return
        }
        replyTo = reply
        status = "attached"
        handler?.removeCallbacks(attachRetry)
        Log.i(TAG, "attached to broker")
        report("installed")
    }

    private fun currentApplication(): Context? = runCatching {
        val activityThread = Class.forName("android.app.ActivityThread")
        val method = activityThread.getDeclaredMethod("currentApplication")
        method.isAccessible = true
        method.invoke(null) as? Context
    }.getOrNull()

    private val heartbeat = object : Runnable {
        override fun run() {
            val target = replyTo
            if (target == null || broker == null) {
                attach()
            } else {
                // 真发一条消息探测：对端进程已死时 isBinderAlive 可能仍是 true（没做过事务），
                // 只有实际 send 才会抛 DeadObjectException。失败就重新广播注册。
                val probe = Message.obtain(null, MiMoProtocol.MSG_STATE).apply {
                    data = Bundle().apply { putString(MiMoProtocol.KEY_STAGE, status) }
                }
                try {
                    target.send(probe)
                } catch (t: Throwable) {
                    Log.w(TAG, "broker probe failed (${t.javaClass.simpleName}), re-attaching")
                    replyTo = null
                    attach()
                }
            }
            handler?.postDelayed(this, HEARTBEAT_MS)
        }
    }

    private fun onJob(msg: Message) {
        val data = msg.data ?: return
        val id = data.getString(MiMoProtocol.KEY_ID) ?: return
        val prompt = data.getString(MiMoProtocol.KEY_PROMPT).orEmpty()
        val maxTokens = data.getInt(MiMoProtocol.KEY_MAX_TOKENS, 64)
        val temperature = data.getDouble(MiMoProtocol.KEY_TEMPERATURE, 0.1).toFloat().toDouble()
        inference.execute { runJob(id, prompt, maxTokens, temperature) }
    }

    private fun runJob(id: String, prompt: String, maxTokens: Int, temperature: Double) {
        val handlerRef = handler ?: return
        val result = runCatching {
            ensureKit()
            if (!initialized) initModel()
            generate(prompt, maxTokens, temperature)
        }
        val bundle = Bundle().apply {
            putString(MiMoProtocol.KEY_ID, id)
            putBoolean(MiMoProtocol.KEY_OK, result.isSuccess)
            if (result.isSuccess) {
                putString(MiMoProtocol.KEY_TEXT, result.getOrNull().orEmpty())
            } else {
                putString(MiMoProtocol.KEY_ERROR, describe(result.exceptionOrNull()))
            }
        }
        if (result.isFailure) report("error:${describe(result.exceptionOrNull())}")
        val message = Message.obtain(null, MiMoProtocol.MSG_RESULT).apply { data = bundle }
        handlerRef.post {
            val target = replyTo ?: run {
                Log.w(TAG, "no reply channel, re-attaching")
                replyTo = null
                attach()
                return@post
            }
            try {
                target.send(message)
            } catch (t: Throwable) {
                Log.w(TAG, "reply failed: ${t.javaClass.simpleName}")
                // provider 进程可能重启过，重新注册
                replyTo = null
                attach()
            }
        }
    }

    // ── 反射：小米 LLMKit ──────────────────────────────────────────────────────

    private fun report(stage: String) {
        val handlerRef = handler ?: return
        val target = replyTo ?: return
        val message = Message.obtain(null, MiMoProtocol.MSG_STATE).apply {
            data = Bundle().apply { putString(MiMoProtocol.KEY_STAGE, stage) }
        }
        handlerRef.post {
            runCatching { target.send(message) }
                .onFailure { Log.w(TAG, "report($stage) failed: ${it.javaClass.simpleName}") }
        }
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
        lastError = message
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
