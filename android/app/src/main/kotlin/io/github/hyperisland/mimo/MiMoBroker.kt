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
 */
internal object MiMoBroker {
    private const val TAG = "HyperIsland[MiMoBroker]"
    private const val ATTACH_WAIT_MS = 5_000L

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

    private var attachLatch = CountDownLatch(1)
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

    fun attach(messenger: Messenger?) {
        if (messenger == null) return
        worker = messenger
        attachLatch.countDown()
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
            worker = null
            attachLatch = CountDownLatch(1)
            failure("ipc-failed:${t.javaClass.simpleName}")
        } finally {
            pending.remove(id)
        }
    }

    private fun awaitWorker(timeout: Long): Messenger? {
        worker?.takeIf { it.binder.isBinderAlive }?.let { return it }
        requestAiServiceStart()
        val wait = minOf(ATTACH_WAIT_MS, timeout)
        runCatching { attachLatch.await(wait, TimeUnit.MILLISECONDS) }
        return worker?.takeIf { it.binder.isBinderAlive }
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
                runCatching { ctx.unbindService(this) }
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        runCatching { ctx.bindService(intent, connection, Context.BIND_AUTO_CREATE) }
            .onFailure {
                bindFailure = it.javaClass.simpleName
                Log.w(TAG, "bind aiservice failed: ${it.javaClass.simpleName}")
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
