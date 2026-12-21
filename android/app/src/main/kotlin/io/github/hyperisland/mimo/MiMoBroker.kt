package io.github.hyperisland.mimo

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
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
 * worker 用显式广播（[MiMoAttachReceiver]）注册自己的 Messenger；[attach] 收到后用
 * `Message.replyTo` 把 [replyMessenger] 交还给 worker。不能用 ContentProvider 注册：
 * Android 11+ 的包可见性过滤会让 aiservice 在 ContentResolver.call 时拿到
 * `Unknown authority io.github.hyperisland.mimo`（aiservice 的 `<queries>` 里没有本模块）。
 */
internal object MiMoBroker {
    private const val TAG = "HyperIsland[MiMoBroker]"
    private const val ATTACH_WAIT_MS = 5_000L
    private const val WAIT_STEP_MS = 50L

    private val handler = Handler(Looper.getMainLooper()) { message ->
        when (message.what) {
            MiMoProtocol.MSG_RESULT -> dispatchResult(message)
            MiMoProtocol.MSG_STATE -> workerStage = message.data?.getString(MiMoProtocol.KEY_STAGE)
            else -> Log.w(TAG, "unknown message ${message.what}")
        }
        true
    }
    private val replyMessenger = Messenger(handler)
    private val counter = AtomicLong()

    @Volatile
    private var worker: Messenger? = null

    /** worker 自报的阶段：installed / llmkit / ready / error:...；null 表示从未注册。 */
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
        if (value != null) context = value.applicationContext ?: value
    }

    /**
     * 记录 worker 的 Messenger，并把 broker 的回传通道（[replyMessenger]）放进 ack 的
     * `Message.replyTo` 交还给 worker。
     */
    fun attach(messenger: Messenger?, from: Context? = null) {
        if (from != null && context == null) attachContext(from)
        if (messenger == null) return
        worker = messenger
        bindFailure = null
        val ack = Message.obtain(null, MiMoProtocol.MSG_ATTACH_ACK).apply {
            replyTo = replyMessenger
        }
        try {
            messenger.send(ack)
            Log.i(TAG, "worker attached")
        } catch (t: Throwable) {
            Log.w(TAG, "attach ack failed: ${t.javaClass.simpleName}")
            worker = null
        }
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

        val target = awaitWorker(timeout)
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
        return try {
            target.send(message)
            if (!slot.latch.await(timeout, TimeUnit.MILLISECONDS)) {
                failure("timeout")
            } else {
                slot.error?.let { failure(it) } ?: success(slot.text.orEmpty())
            }
        } catch (t: Throwable) {
            // worker 进程死掉时旧 Messenger 的 isBinderAlive 可能还是 true，直到真正发消息才抛
            worker = null
            aiServiceRequested = false
            failure("ipc-failed:${t.javaClass.simpleName}")
        } finally {
            pending.remove(id)
        }
    }

    /**
     * AI 服务进程没起来时 Hook 不会加载：bind 一次把进程拉起来，然后等 worker 通过广播
     * 注册回来。worker 注册是异步的，所以这里轮询 [ATTACH_WAIT_MS]（不再用一次性 latch，
     * 否则首次超时之后 latch 永远停在 0，后续请求不会等待）。
     */
    private fun awaitWorker(timeout: Long): Messenger? {
        worker?.takeIf { it.binder.isBinderAlive }?.let { return it }
        // 上一轮绑定的服务可能已经被系统回收；每次都允许重新 bind 拉起 aiservice
        aiServiceRequested = false
        requestAiServiceStart()
        val deadline = SystemClock.elapsedRealtime() + minOf(ATTACH_WAIT_MS, timeout)
        while (true) {
            worker?.takeIf { it.binder.isBinderAlive }?.let { return it }
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) return null
            runCatching { Thread.sleep(minOf(WAIT_STEP_MS, remaining)) }
        }
    }

    /** AI 服务进程没起来时 Hook 不会加载，绑定一次把进程拉起来（没有 request extra 时 onBind 返回 null，不影响）。 */
    private fun requestAiServiceStart() {
        if (aiServiceRequested) return
        val ctx = context ?: return
        aiServiceRequested = true
        val intent = Intent("com.xiaomi.aiservice.LLM_MANAGER").apply {
            component = ComponentName(
                MiMoProtocol.AI_SERVICE_PACKAGE,
                "com.xiaomi.aiservice.llmmanager.LLMManagerService",
            )
        }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                Log.i(TAG, "aiservice bound")
                runCatching { ctx.unbindService(this) }
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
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

    fun replyMessenger(): Messenger = replyMessenger

    private fun success(text: String): Bundle = Bundle().apply {
        putBoolean(MiMoProtocol.KEY_OK, true)
        putString(MiMoProtocol.KEY_TEXT, text)
    }

    private fun failure(reason: String): Bundle = Bundle().apply {
        putBoolean(MiMoProtocol.KEY_OK, false)
        putString(MiMoProtocol.KEY_ERROR, reason)
    }
}
