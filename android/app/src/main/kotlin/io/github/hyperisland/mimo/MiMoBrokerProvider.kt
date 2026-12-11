package io.github.hyperisland.mimo

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Messenger
import android.util.Log

/**
 * SystemUI 与 AI 服务进程之间的端侧模型桥（App 侧）。
 *
 * 只支持 `call()`：
 *  - `attach`：AI 服务进程里的 worker 注册 [Messenger]；
 *  - `generate`：同步等待一次端侧推理结果（SystemUI 侧带超时调用）；
 *  - `state`：查询 worker 是否在线，设置页用来提示是否需要重开作用域。
 *
 * 该 provider 需要 `exported=true` 才能被 SystemUI（uid 1000）访问；内容只有模型输出，
 * 不涉及账号或通知正文以外的数据。请求方仍需知道 authority 才会调用。
 */
class MiMoBrokerProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        MiMoBroker.attachContext(context)
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = when (method) {
        MiMoProtocol.METHOD_ATTACH -> {
            @Suppress("DEPRECATION")
            val messenger = extras?.getParcelable(MiMoProtocol.KEY_WORKER) as? Messenger
            MiMoBroker.attach(messenger)
            Bundle().apply {
                putBoolean(MiMoProtocol.KEY_OK, messenger != null)
                // 把 provider 自己的回传通道交给 worker，否则结果发不回来
                putParcelable(MiMoProtocol.KEY_REPLY, MiMoBroker.replyMessenger())
            }
        }

        MiMoProtocol.METHOD_GENERATE -> MiMoBroker.generate(extras)

        MiMoProtocol.METHOD_STATE -> MiMoBroker.state()

        else -> {
            Log.w("HyperIsland[MiMoProvider]", "unknown method $method")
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
}
