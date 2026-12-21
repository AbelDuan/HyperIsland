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
import android.os.SystemClock
import android.util.Log
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * 模块 App 进程里的端侧模型任务队列：SystemUI 的 generate 入队并同步等待；
 * 注入在 aiservice 的 [MiMoWorker] 通过 provider 的 claim/complete 领取并回填结果。
 *
 * 为什么是「队列 + 领取」而不是 Messenger 双向注册（参考 LocalAiNotif-For-HyperOS）：
 *  - Android 11+ 包可见性过滤：aiservice 的 <queries> 里没有本模块，直接 ContentResolver.call
 *    会抛 Unknown authority。provider 在 onCreate 里 grantUriPermission 给 aiservice 后可见。
 *  - worker 进程会被 MIUI umms 随时杀掉：队列与租约（[MiMoProtocol.LEASE_MS]）让未完成的任务能被
 *    重新领取；等待期间保持 bindService 绑定，进程被杀（onServiceDisconnected）就重新入队并再唤醒。
 */
internal object MiMoBroker {
    private const val TAG = "HyperIsland[MiMoBroker]"
    private const val WAIT_STEP_MS = 40L
    /** worker 联系（claim/complete/workerStatus）的最长静默：超过即认为推理中进程被杀，重排队重唤醒。 */
    private const val WORKER_SILENCE_MS = 2_500L
    /** 任务 PENDING 超过这么久仍没人领取就重新 bind 唤醒（防止旧绑定在服务进程死后失效）。 */
    private const val WAKE_RETRY_MS = 1_500L

    private enum class State { PENDING, RUNNING, DONE, FAILED }

    private class Job(val id: String, val prompt: String, val maxTokens: Int, val temperature: Double) {
        @Volatile
        var state = State.PENDING

        @Volatile
        var token: String? = null

        @Volatile
        var leaseUntil = 0L

        @Volatile
        var text: String? = null

        @Volatile
        var error: String? = null
    }

    private val lock = Any()
    private val jobs = ArrayDeque<Job>()
    private val counter = AtomicLong()
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var context: Context? = null

    @Volatile
    private var workerStage: String? = null

    @Volatile
    private var workerStageAt = 0L

    @Volatile
    private var bindFailure: String? = null

    @Volatile
    private var wakeConnection: ServiceConnection? = null

    @Volatile
    private var lastWorkerAt = 0L

    fun attachContext(value: Context?) {
        if (value != null) context = value.applicationContext ?: value
    }

    // ── SystemUI 侧入口 ──────────────────────────────────────────────────────

    fun state(): Bundle {
        // 设置页进入/「刷新状态」会调这里：主动唤醒一次 worker 做健康检查。
        // worker 收到 onBind 后 claim（没任务也会上报阶段）；若是冷进程，空闲时会 initModel 探活。
        // 这里最多等 STATE_CHECK_MS 直到拿到新鲜的 settled 阶段（ready / error:...）。
        val deadline = SystemClock.elapsedRealtime() + STATE_CHECK_MS
        var lastWake = 0L
        while (SystemClock.elapsedRealtime() < deadline) {
            val stage = workerStage
            val age = SystemClock.elapsedRealtime() - workerStageAt
            if (stage != null && age <= STATE_FRESH_MS && isSettledStage(stage)) break
            val now = SystemClock.elapsedRealtime()
            if (now - lastWake > WAKE_RETRY_MS) {
                val active = synchronized(lock) {
                    jobs.any { it.state == State.PENDING || it.state == State.RUNNING }
                }
                if (!active) dropWake()
                ensureWake()
                lastWake = now
            }
            runCatching { Thread.sleep(60) }
        }
        scheduleReleaseWake()
        val stage = workerStage
        val fresh = stage != null && SystemClock.elapsedRealtime() - workerStageAt <= STATE_FRESH_MS
        return Bundle().apply {
            putBoolean(MiMoProtocol.KEY_READY, fresh && stage == "ready")
            putString(
                MiMoProtocol.KEY_DETAIL,
                when {
                    fresh -> stage
                    bindFailure != null -> "bind-failed:$bindFailure"
                    stage != null -> "stale:$stage"
                    else -> "worker-not-attached"
                },
            )
        }
    }

    private fun isSettledStage(stage: String): Boolean =
        stage == "ready" || stage.startsWith("error") || stage == "unavailable"

    fun generate(extras: Bundle?): Bundle {
        val prompt = extras?.getString(MiMoProtocol.KEY_PROMPT).orEmpty()
        if (prompt.isBlank()) return failure("empty-prompt")
        val maxTokens = MiMoProtocol.clampTokens(extras?.getInt(MiMoProtocol.KEY_MAX_TOKENS, 64) ?: 64)
        val temperature = extras?.getDouble(MiMoProtocol.KEY_TEMPERATURE, 0.1) ?: 0.1
        val timeout = MiMoProtocol.clampTimeout(
            extras?.getLong(MiMoProtocol.KEY_TIMEOUT_MS, MiMoProtocol.DEFAULT_TIMEOUT_MS)
                ?: MiMoProtocol.DEFAULT_TIMEOUT_MS,
        )
        val deadline = SystemClock.elapsedRealtime() + timeout
        if (context == null) return failure("context-unavailable")

        val job = Job("mimo-" + counter.incrementAndGet(), prompt, maxTokens, temperature)
        synchronized(lock) { jobs.addLast(job) }
        var lastWakeAt = 0L
        try {
            while (true) {
                when (job.state) {
                    State.DONE -> return success(job.text.orEmpty())
                    State.FAILED -> return failure(job.error ?: "worker-error")
                    else -> Unit
                }
                val now = SystemClock.elapsedRealtime()
                if (now >= deadline) return failure("timeout")
                val stateNow: State
                synchronized(lock) {
                    // worker 静默（推理中进程被 umms 杀，且 onNullBinding 绑定收不到断连回调）
                    // 或租约过期 → 退回 PENDING 让重新唤醒的 worker 再领取。
                    if (job.state == State.RUNNING &&
                        (now - lastWorkerAt > WORKER_SILENCE_MS || now > job.leaseUntil)
                    ) {
                        job.state = State.PENDING
                        job.token = null
                    }
                    stateNow = job.state
                }
                // PENDING 超过 WAKE_RETRY_MS 还没人领取 → 丢弃旧绑定重新 bind 唤醒
                if (stateNow == State.PENDING && now - lastWakeAt > WAKE_RETRY_MS) {
                    dropWake()
                    ensureWake()
                    lastWakeAt = now
                }
                runCatching { Thread.sleep(WAIT_STEP_MS) }
            }
        } finally {
            synchronized(lock) { jobs.remove(job) }
            scheduleReleaseWake()
        }
    }

    /** 释放当前唤醒绑定（之后再 ensureWake 会以新的唯一 data 重新 bind，触发一次 onBind）。 */
    private fun dropWake() {
        val ctx = context ?: return
        val connection: ServiceConnection?
        synchronized(lock) {
            connection = wakeConnection
            wakeConnection = null
        }
        if (connection != null) runCatching { ctx.unbindService(connection) }
    }

    // ── worker 侧入口（由 MiMoBrokerProvider.call 转发）──────────────────────

    /** 领取下一个可执行任务：PENDING，或 RUNNING 但租约已过期。 */
    fun claim(extras: Bundle?): Bundle? {
        lastWorkerAt = SystemClock.elapsedRealtime()
        extras?.getString(MiMoProtocol.KEY_STAGE)?.let(::recordStage)
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            val job = jobs.firstOrNull {
                it.state == State.PENDING || (it.state == State.RUNNING && now > it.leaseUntil)
            } ?: return null
            val token = UUID.randomUUID().toString()
            job.state = State.RUNNING
            job.token = token
            job.leaseUntil = now + MiMoProtocol.LEASE_MS
            return Bundle().apply {
                putString(MiMoProtocol.KEY_ID, job.id)
                putString(MiMoProtocol.KEY_TOKEN, token)
                putString(MiMoProtocol.KEY_PROMPT, job.prompt)
                putInt(MiMoProtocol.KEY_MAX_TOKENS, job.maxTokens)
                putDouble(MiMoProtocol.KEY_TEMPERATURE, job.temperature)
            }
        }
    }

    /** worker 提交结果；KEY_ID + KEY_TOKEN 必须与当前租约一致（过期后旧 worker 的结果被丢弃）。 */
    fun complete(extras: Bundle?): Bundle {
        lastWorkerAt = SystemClock.elapsedRealtime()
        val id = extras?.getString(MiMoProtocol.KEY_ID) ?: return failure("missing-id")
        val token = extras?.getString(MiMoProtocol.KEY_TOKEN).orEmpty()
        synchronized(lock) {
            val job = jobs.firstOrNull { it.id == id } ?: return failure("unknown-job")
            if (job.state != State.RUNNING || job.token != token) return failure("lease-lost")
            if (extras.getBoolean(MiMoProtocol.KEY_OK, false)) {
                job.text = extras.getString(MiMoProtocol.KEY_TEXT).orEmpty()
                job.state = State.DONE
            } else {
                job.error = extras.getString(MiMoProtocol.KEY_ERROR).orEmpty().ifEmpty { "worker-error" }
                job.state = State.FAILED
            }
            return Bundle().apply { putBoolean(MiMoProtocol.KEY_OK, true) }
        }
    }

    fun workerStatus(extras: Bundle?): Bundle {
        lastWorkerAt = SystemClock.elapsedRealtime()
        extras?.getString(MiMoProtocol.KEY_STAGE)?.let(::recordStage)
        return Bundle().apply { putBoolean(MiMoProtocol.KEY_OK, true) }
    }

    private fun recordStage(stage: String) {
        workerStage = stage
        workerStageAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "worker stage: $stage")
    }

    // ── 唤醒 worker（bindService 拉起 aiservice 并保持一段时间绑定）────────────

    private fun ensureWake() {
        val ctx = context ?: return
        synchronized(lock) {
            if (wakeConnection != null) return
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    Log.i(TAG, "aiservice bound")
                    if (service == null) Log.w(TAG, "aiservice returned null binder")
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    val self = this
                    Log.w(TAG, "aiservice disconnected; requeue running jobs")
                    synchronized(lock) {
                        for (job in jobs) {
                            if (job.state == State.RUNNING) {
                                job.state = State.PENDING
                                job.token = null
                            }
                        }
                        if (wakeConnection === self) {
                            runCatching { ctx.unbindService(self) }
                            wakeConnection = null
                        }
                    }
                }

                override fun onNullBinding(name: ComponentName?) {
                    // LLMManagerService.onBind 原生返回 null；onBind 调用本身已经唤醒 worker
                    Log.i(TAG, "aiservice onNullBinding (expected)")
                }
            }
            val intent = Intent("com.xiaomi.aiservice.LLM_MANAGER").apply {
                component = ComponentName(
                    MiMoProtocol.AI_SERVICE_PACKAGE,
                    "com.xiaomi.aiservice.llmmanager.LLMManagerService",
                )
                // 唯一 data：AMS 按 Intent.filterEquals 缓存 IntentBindRecord，同 key 的旧记录
                // （binder=null 且 received=true）不会再调服务 onBind，worker 就收不到唤醒。
                data = Uri.parse("hyperisland-mimo://bind/${SystemClock.elapsedRealtimeNanos()}")
            }
            val bound = runCatching { ctx.bindService(intent, connection, Context.BIND_AUTO_CREATE) }
                .getOrElse {
                    bindFailure = it.javaClass.simpleName
                    Log.w(TAG, "bind aiservice failed: ${it.javaClass.simpleName}")
                    false
                }
            if (bound) {
                bindFailure = null
                wakeConnection = connection
            } else {
                if (bindFailure == null) bindFailure = "bind-returned-false"
                Log.w(TAG, "bind aiservice returned false")
            }
        }
    }

    /** 没有待处理/运行中的任务时（延迟 15s）释放唤醒绑定，避免长期占着 aiservice。 */
    private fun scheduleReleaseWake() {
        handler.removeCallbacks(releaseWakeTask)
        handler.postDelayed(releaseWakeTask, MiMoProtocol.WAKE_HOLD_MS)
    }

    private val releaseWakeTask = Runnable {
        val ctx = context ?: return@Runnable
        synchronized(lock) {
            val active = jobs.any { it.state == State.PENDING || it.state == State.RUNNING }
            val connection = wakeConnection
            if (!active && connection != null) {
                runCatching { ctx.unbindService(connection) }
                wakeConnection = null
                Log.i(TAG, "wake binding released")
            }
        }
    }

    private fun success(text: String): Bundle = Bundle().apply {
        putBoolean(MiMoProtocol.KEY_OK, true)
        putString(MiMoProtocol.KEY_TEXT, text)
    }

    private fun failure(reason: String): Bundle = Bundle().apply {
        putBoolean(MiMoProtocol.KEY_OK, false)
        putString(MiMoProtocol.KEY_ERROR, reason)
    }

    private const val STATE_FRESH_MS = 60_000L
    private const val STATE_CHECK_MS = 6_000L
}
