package io.github.hyperisland.mimo

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 模块 App 进程里的端侧模型桥：把 SystemUI 的请求排给 AI 服务进程里的 [MiMoWorker]。
 *
 * 之所以要多这一层：真正能调用系统 LLMKit 的只有 `com.xiaomi.aiservice` 进程内（Xposed 注入），
 * 而 SystemUI 与它不同进程，中间需要一个中立的地方排队、超时和回传。
 *
 * 通道方向：broker 每次发任务前 `bindService(LLMManagerService)`，Intent 的
 * [MiMoProtocol.KEY_REPLY] 带 [replyMessenger]；注入在 aiservice 的 worker hook 了
 * `LLMManagerService.onBind(Intent)`，拿到 replyMessenger 后用 [MiMoProtocol.MSG_ATTACH_ACK]
 * 的 `Message.replyTo` 把自己的 worker Messenger 回给 broker。
 *
 * 不走 ContentProvider：Android 11+ 的包可见性过滤会让 aiservice 在 ContentResolver.call 时
 * 拿到 `Unknown authority io.github.hyperisland.mimo`。也没让 worker 主动去连 broker：
 * MIUI 的 umms 会频繁回收空闲的模块进程，worker 主动连（广播/绑服务）会让模块进程被反复拉起。
 */
internal object MiMoBroker {
    private const val TAG = "HyperIsland[MiMoBroker]"
    private const val ATTACH_WAIT_MS = 5_000L
    private const val WAIT_STEP_MS = 50L

    private val handler = Handler(Looper.getMainLooper()) { message ->
        when (message.what) {
            MiMoProtocol.MSG_RESULT -> dispatchResult(message)
            MiMoProtocol.MSG_STATE -> workerStage = message.data?.getString(MiMoProtocol.KEY_STAGE)
            MiMoProtocol.MSG_ATTACH_ACK -> onWorkerBound(message)
            else -> Log.w(TAG, "unknown message ${message.what}")
        }
        true
    }
    private val replyMessenger = Messenger(handler)
    private val counter = AtomicLong()

    @Volatile
    private var worker: Messenger? = null

    /** worker 自报的阶段：attached / llmkit / ready / error:...；null 表示从未注册。 */
    @Volatile
    private var workerStage: String? = null

    @Volatile
    private var bindFailure: String? = null

    @Volatile
    private var context: Context? = null

    private val pending = ConcurrentHashMap<String, Pending>()

    @Volatile
    private var aiServiceRequested = false

    private class Pending {
        val latch = CountDownLatch(1)

        @Volatile
        var text: String? = null

        @Volatile
        var error: String? = null
    }

    fun attachContext(value: Context?) {
        if (value != null) {
            context = value.applicationContext ?: value
            Log.i(TAG, "context attached")
        }
    }

    /** worker 在 onBind 后回传自己的 Messenger（放在 `Message.replyTo`）。 */
    private fun onWorkerBound(message: Message) {
        val messenger = message.replyTo
        if (messenger == null) {
            Log.w(TAG, "attach ack without worker messenger")
            return
        }
        worker = messenger
        bindFailure = null
        Log.i(TAG, "worker attached")
    }

    fun state(): Bundle = Bundle().apply {
        val alive = worker?.binder?.isBinderAlive == true
        putBoolean(MiMoProtocol.KEY_READY, alive)
        putString(
            MiMoProtocol.KEY_DETAIL,
            when {
                alive -> workerStage ?: "attached"
                bindFailure != null -> "bind-failed:${bindFailure}"
                else -> "worker-not-attached"
            },
        )
    }

    fun generate(extras: Bundle?): Bundle {
        val prompt = extras?.getString(MiMoProtocol.KEY_PROMPT).orEmpty()
        if (prompt.isBlank()) return failure("empty-prompt")
        val maxTokens = MiMoProtocol.clampTokens(extras?.getInt(MiMoProtocol.KEY_MAX_TOKENS, 64) ?: 64)
        val temperature = extras?.getDouble(MiMoProtocol.KEY_TEMPERATURE, 0.1) ?: 0.1
        val timeout = MiMoProtocol.clampTimeout(
            (extras?.getLong(MiMoProtocol.KEY_TIMEOUT_MS, MiMoProtocol.DEFAULT_TIMEOUT_MS)
                ?: MiMoProtocol.DEFAULT_TIMEOUT_MS),
        )
        val deadline = SystemClock.elapsedRealtime() + timeout
        var lastFailure = "worker-not-attached"

        // worker 进程被系统回收时旧 Messenger 的 isBinderAlive 可能还是 true，直到真正
        // 发消息才抛 DeadObjectException；此时清掉 worker 重新 bind 一次并重发。
        repeat(2) {
            val target = awaitWorker(deadline)
                ?: return failure(
                    if (bindFailure != null) "bind-failed:${bindFailure}" else "worker-not-attached",
                )
            val id = "mimo-" + counter.incrementAndGet()
            val slot = Pending()
            pending[id] = slot
            val job = Bundle().apply {
                putString(MiMoProtocol.KEY_ID, id)
                putString(MiMoProtocol.KEY_PROMPT, prompt)
                putInt(MiMoProtocol.KEY_MAX_TOKENS, maxTokens)
                putDouble(MiMoProtocol.KEY_TEMPERATURE, temperature)
            }
            val message = Message.obtain(null, MiMoProtocol.MSG_JOB).apply { data = job }
            val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
            try {
                target.send(message)
                val delivered = slot.latch.await(remaining, TimeUnit.MILLISECONDS)
                pending.remove(id)
                if (!delivered) return failure("timeout")
                slot.error?.let { return failure(it) }
                return success(slot.text.orEmpty())
            } catch (t: Throwable) {
                pending.remove(id)
                worker = null
                aiServiceRequested = false
                lastFailure = "ipc-failed:${t.javaClass.simpleName}"
            }
        }
        return failure(lastFailure)
    }

    /**
     * 等 worker 注册：先 `bindService` 拉起（或连上）aiservice 的 LLMManagerService，
     * worker 的 onBind hook 会把回复通道收到并把 worker Messenger 回给 [onWorkerBound]。
     */
    private fun awaitWorker(overallDeadline: Long): Messenger? {
        worker?.takeIf { it.binder.isBinderAlive }?.let { return it }
        Log.i(TAG, "await worker (not attached)")
        // 上一轮绑定的服务可能已被系统回收；每次等待都允许重新 bind
        aiServiceRequested = false
        requestAiServiceStart()
        val attachDeadline = minOf(overallDeadline, SystemClock.elapsedRealtime() + ATTACH_WAIT_MS)
        while (true) {
            worker?.takeIf { it.binder.isBinderAlive }?.let { return it }
            val remaining = attachDeadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) return null
            runCatching { Thread.sleep(minOf(WAIT_STEP_MS, remaining)) }
        }
    }

    /** AI 服务进程没起来时 Hook 不会加载；bind 一次把服务进程拉起，并把回复通道交给 worker。 */
    private fun requestAiServiceStart() {
        if (aiServiceRequested) {
            Log.i(TAG, "bind skipped: already requested")
            return
        }
        val ctx = context
        if (ctx == null) {
            Log.w(TAG, "bind skipped: context is null")
            return
        }
        aiServiceRequested = true
        // 每次 bind 用不同的 data 生成新的 Intent filter key：AMS 对同一个 key 复用旧的
        // IntentBindRecord（received=true、binder 可能已随服务进程死亡变 null），不会再调
        // 服务 onBind，worker 就拿不到这次的回传通道（onNullBinding）。
        val intent = Intent("com.xiaomi.aiservice.LLM_MANAGER").apply {
            component = ComponentName(
                MiMoProtocol.AI_SERVICE_PACKAGE,
                "com.xiaomi.aiservice.llmmanager.LLMManagerService",
            )
            data = Uri.parse("hyperisland-mimo://bind/${SystemClock.elapsedRealtimeNanos()}")
            putExtra(MiMoProtocol.KEY_REPLY, replyMessenger)
        }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                Log.i(TAG, "aiservice bound")
                runCatching { ctx.unbindService(this) }
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit

            override fun onNullBinding(name: ComponentName?) {
                Log.w(TAG, "aiservice returned null binder")
                runCatching { ctx.unbindService(this) }
            }
        }
        val bound = runCatching { ctx.bindService(intent, connection, Context.BIND_AUTO_CREATE) }
            .getOrElse {
                bindFailure = it.javaClass.simpleName
                Log.w(TAG, "bind aiservice failed: ${it.javaClass.simpleName}")
                false
            }
        if (!bound) {
            if (bindFailure == null) bindFailure = "bind-returned-false"
            Log.w(TAG, "bind aiservice returned false")
            aiServiceRequested = false
        }
    }

    fun dispatchResult(message: Message) {
        val data = message.data ?: return
        val id = data.getString(MiMoProtocol.KEY_ID) ?: return
        val slot = pending[id] ?: return
        if (data.getBoolean(MiMoProtocol.KEY_OK, false)) {
            slot.text = data.getString(MiMoProtocol.KEY_TEXT).orEmpty()
        } else {
            slot.error = data.getString(MiMoProtocol.KEY_ERROR).orEmpty().ifEmpty { "worker-error" }
        }
        slot.latch.countDown()
    }

    private fun success(text: String): Bundle = Bundle().apply {
        putBoolean(MiMoProtocol.KEY_OK, true)
        putString(MiMoProtocol.KEY_TEXT, text)
    }

    private fun failure(reason: String): Bundle = Bundle().apply {
        putBoolean(MiMoProtocol.KEY_OK, false)
        putString(MiMoProtocol.KEY_ERROR, reason)
    }
}
