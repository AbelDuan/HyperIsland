package io.github.hyperisland.mimo

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.util.Log

/**
 * SystemUI 与 AI 服务进程之间的端侧模型桥（App 侧）。
 *
 * 只支持 `call()`：
 *  - `generate`：入队并同步等待一次端侧推理结果（SystemUI 侧带超时调用）；
 *  - `state`：查询 worker 阶段，设置页用来提示是否需要重开作用域；
 *  - `claim` / `complete` / `workerStatus`：注入 aiservice 的 worker 领取任务、提交结果、上报阶段。
 *
 * 该 provider 需要 `exported=true` 才能被 SystemUI（uid 1000）访问。aiservice 默认因
 * Android 11+ 包可见性过滤解析不到本 authority；onCreate 里给 aiservice
 * grantUriPermission(`content://.../_mimo_visibility`) 后它才可见（LocalAiNotif 做法）。
 * 内容只有模型输入输出与阶段，不涉及账号。
 */
class MiMoBrokerProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        val ctx = context
        MiMoBroker.attachContext(ctx)
        if (ctx != null) {
            try {
                ctx.grantUriPermission(
                    MiMoProtocol.AI_SERVICE_PACKAGE,
                    Uri.parse(MiMoProtocol.VISIBILITY_URI),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                Log.i(TAG, "granted provider visibility to ${MiMoProtocol.AI_SERVICE_PACKAGE}")
            } catch (t: Throwable) {
                Log.w(TAG, "grant visibility failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
        Log.i(TAG, "onCreate")
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = when (method) {
        MiMoProtocol.METHOD_GENERATE -> MiMoBroker.generate(extras)

        MiMoProtocol.METHOD_STATE -> MiMoBroker.state()

        MiMoProtocol.METHOD_CLAIM -> MiMoBroker.claim(extras)

        MiMoProtocol.METHOD_COMPLETE -> MiMoBroker.complete(extras)

        MiMoProtocol.METHOD_WORKER_STATUS -> MiMoBroker.workerStatus(extras)

        else -> {
            Log.w(TAG, "unknown method $method")
            null
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    private companion object {
        const val TAG = "HyperIsland[MiMoProvider]"
    }
}
