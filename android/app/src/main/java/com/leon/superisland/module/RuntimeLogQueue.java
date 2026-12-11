package com.leon.superisland.module;

import android.util.Log;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import io.github.libxposed.api.XposedModule;

/** 将运行时日志投递到有界后台队列，避免阻塞系统界面线程。 */
final class RuntimeLogQueue {
    private static final String TAG = "SuperIslandLog";
    private static final int ERROR_CAPACITY = 128;
    private static final int EVENT_CAPACITY = 512;
    private static final ArrayBlockingQueue<Entry> ERRORS = new ArrayBlockingQueue<>(ERROR_CAPACITY);
    private static final ArrayBlockingQueue<Entry> EVENTS = new ArrayBlockingQueue<>(EVENT_CAPACITY);
    private static final AtomicLong DROPPED = new AtomicLong();
    private static final AtomicLong FAILURES = new AtomicLong();
    static {
        Thread worker = new Thread(RuntimeLogQueue::run, "SuperIsland-log");
        worker.setDaemon(true);
        worker.start();
    }
    private RuntimeLogQueue() { }

    static void offer(XposedModule module, int priority, String tag, String message, Throwable error) {
        if (module == null) {
            Log.w(TAG, "模块日志不可用：模块尚未绑定");
            return;
        }
        Entry entry = new Entry(module, priority, tag, message, error);
        boolean isError = priority >= Log.ERROR;
        ArrayBlockingQueue<Entry> queue = isError ? ERRORS : EVENTS;
        if (queue.offer(entry)) return;
        if (isError && queue.poll() != null && queue.offer(entry)) return;
        long count = DROPPED.incrementAndGet();
        if ((count & (count - 1)) == 0) Log.w(TAG, "模块日志队列已满，丢失 " + count + " 条待记录事件");
    }

    private static void run() {
        while (true) {
            try {
                Entry entry = ERRORS.poll();
                if (entry == null) entry = EVENTS.poll();
                if (entry == null) {
                    java.util.concurrent.locks.LockSupport.parkNanos(20_000_000L);
                    continue;
                }
                write(entry);
            } catch (Throwable error) {
                Log.e(TAG, "模块日志后台线程异常", error);
            }
        }
    }

    private static void write(Entry entry) {
        long dropped = DROPPED.getAndSet(0);
        long failures = FAILURES.getAndSet(0);
        try {
            if (dropped > 0 || failures > 0) {
                entry.module.log(Log.WARN, TAG, "模块日志记录不完整：队列溢出 " + dropped + " 条，写入失败 " + failures + " 条", null);
            }
            entry.module.log(entry.priority, entry.tag, entry.message, entry.error);
        } catch (Throwable error) {
            DROPPED.addAndGet(dropped);
            FAILURES.addAndGet(failures + 1);
            Log.e(TAG, "写入 LSPosed 模块日志失败", error);
        }
    }

    private static final class Entry {
        final XposedModule module;
        final int priority;
        final String tag, message;
        final Throwable error;
        Entry(XposedModule module, int priority, String tag, String message, Throwable error) {
            this.module = module; this.priority = priority; this.tag = tag; this.message = message; this.error = error;
        }
    }
}
