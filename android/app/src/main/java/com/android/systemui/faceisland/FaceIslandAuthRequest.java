package com.android.systemui.faceisland;

import android.hardware.face.FaceManager;
import android.os.SystemClock;
import java.util.concurrent.atomic.AtomicLong;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** 每次真实 authenticate 单独创建回调，原回调仍照常执行。 */
final class FaceIslandAuthRequest extends FaceManager.AuthenticationCallback {
    private static final AtomicLong SEQUENCE = new AtomicLong();
    private static final ThreadLocal<FaceIslandAuthRequest> CALLBACK = new ThreadLocal<FaceIslandAuthRequest>();
    private static final ThreadLocal<FaceIslandAuthRequest> ACCEPTING = new ThreadLocal<FaceIslandAuthRequest>();
    private static final FaceIslandResultRegistry<FaceIslandAuthRequest> RESULTS =
            new FaceIslandResultRegistry<FaceIslandAuthRequest>();
    private static final WeakHashMap<Object, WeakReference<FaceIslandAuthRequest>> ACTIVE = new WeakHashMap<>();
    final long id = SEQUENCE.incrementAndGet();
    final long startedAt = SystemClock.elapsedRealtime();
    final long screenBoundary = FaceIslandController.get().screenBoundary();
    final long showRequest = FaceIslandController.get().showRequestIdentity();
    final int user;
    final Object repository;
    private final FaceManager.AuthenticationCallback original;
    volatile boolean failureObserved;
    volatile FaceIslandAuthStopReason terminalReason;

    FaceIslandAuthRequest(Object callback, int user) throws Exception {
        original = (FaceManager.AuthenticationCallback) callback;
        repository = FaceIslandReflect.field(callback, "this$0");
        this.user = user;
        synchronized (ACTIVE) { ACTIVE.put(repository, new WeakReference<>(this)); }
    }

    /** 在系统取消或完成调用开始前锁定请求，防止调用期间重试替换身份。 */
    static FaceIslandAuthRequest forOwner(Object owner) {
        if (owner instanceof FaceIslandAuthRequest) return (FaceIslandAuthRequest) owner;
        FaceIslandAuthRequest callback = CALLBACK.get();
        if (callback != null && callback.repository == owner) return callback;
        synchronized (ACTIVE) {
            WeakReference<FaceIslandAuthRequest> reference = ACTIVE.get(owner);
            return reference == null ? null : reference.get();
        }
    }
    static FaceIslandAuthRequest currentCallback() { return CALLBACK.get(); }
    static FaceIslandAuthRequest accepting() { return ACCEPTING.get(); }
    static synchronized void remember(Object result, FaceIslandAuthRequest request) {
        RESULTS.remember(result, request);
    }
    static synchronized Object enterAcceptance(Object status) throws Exception {
        FaceIslandAuthRequest previous = ACCEPTING.get();
        Object result = FaceIslandReflect.field(status, "successResult");
        FaceIslandAuthRequest request = RESULTS.find(result);
        ACCEPTING.set(request);
        return previous;
    }
    static void leaveAcceptance(Object previous) {
        if (previous instanceof FaceIslandAuthRequest) ACCEPTING.set((FaceIslandAuthRequest) previous);
        else ACCEPTING.remove();
    }
    private FaceIslandAuthRequest enter() {
        FaceIslandAuthRequest previous = CALLBACK.get();
        CALLBACK.set(this);
        return previous;
    }
    private void leave(FaceIslandAuthRequest previous) {
        if (previous == null) CALLBACK.remove(); else CALLBACK.set(previous);
    }
    public void onAuthenticationAcquired(int code) {
        FaceIslandAuthRequest previous = enter();
        try {
            FaceIslandHooks.onDetectionChanged(this);
            original.onAuthenticationAcquired(code);
        } finally { leave(previous); }
    }
    public void onAuthenticationError(int code, CharSequence text) {
        FaceIslandAuthRequest previous = enter();
        try {
            FaceIslandHooks.onAuthError(this, code);
            original.onAuthenticationError(code, text);
        } finally { leave(previous); }
    }
    public void onAuthenticationFailed() {
        FaceIslandAuthRequest previous = enter();
        try {
            failureObserved = true;
            FaceIslandHooks.onFaceAttemptFailed(this);
            FaceIslandHooks.onDetectionChanged(this);
            original.onAuthenticationFailed();
        } finally { leave(previous); }
    }
    public void onAuthenticationHelp(int code, CharSequence text) {
        FaceIslandAuthRequest previous = enter();
        try {
            FaceIslandHooks.onDetectionChanged(this);
            original.onAuthenticationHelp(code, text);
        } finally { leave(previous); }
    }
    public void onAuthenticationSucceeded(FaceManager.AuthenticationResult result) {
        FaceIslandAuthRequest previous = enter();
        try {
            FaceIslandHooks.onFaceProduced(result);
            original.onAuthenticationSucceeded(result);
        } finally { leave(previous); }
    }
}
