package io.github.hyperisland.mimo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Messenger
import android.util.Log

/**
 * AI 服务进程（[MiMoWorker]）注册自身 [Messenger] 的入口。
 *
 * 为什么是广播而不是 ContentProvider：见 [MiMoProtocol.ACTION_ATTACH]。
 */
class MiMoAttachReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MiMoProtocol.ACTION_ATTACH) return
        @Suppress("DEPRECATION")
        val messenger = intent.getParcelableExtra(MiMoProtocol.KEY_WORKER) as? Messenger
        if (messenger == null) {
            Log.w("HyperIsland[MiMoAttach]", "attach broadcast without worker messenger")
            return
        }
        MiMoBroker.attach(messenger, context)
    }
}
