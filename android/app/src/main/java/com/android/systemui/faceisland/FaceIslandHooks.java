package com.android.systemui.faceisland;

import android.os.SystemClock;
import android.view.View;

/** 原类只调用这些稳定签名；任何视觉异常都不得影响系统认证。 */
public final class FaceIslandHooks {
    private FaceIslandHooks() {}
    private static final FaceIslandNativeFaceMask NATIVE_FACE_MASK = new FaceIslandNativeFaceMask();
    private static void send(String event, Object owner, int user, int code, boolean flag, String detail) {
        try { FaceIslandController.get().dispatch(event, owner, user, code, flag, detail, SystemClock.elapsedRealtime()); }
        catch (Throwable error) { FaceIslandErrorLog.error("钩子事件转发失败", error); }
    }
    public static void bindRepository(Object owner) { send("BIND_REPOSITORY", owner, -1, 0, false, ""); }
    public static void bindMonitor(Object owner) { send("BIND_MONITOR", owner, -1, 0, false, ""); }
    public static void bindMediator(Object owner) { send("BIND_MEDIATOR", owner, -1, 0, false, ""); }
    public static void bindIsland(Object owner) { send("BIND_ISLAND", owner, -1, 0, false, ""); }
    public static Object wrapFaceCallback(Object callback, int user) {
        try {
            FaceIslandAuthRequest request = new FaceIslandAuthRequest(callback, user);
            send("AUTH_START", request, user, 0, false, "");
            return request;
        } catch (Throwable error) { FaceIslandErrorLog.error("包装人脸认证回调失败", error); return callback; }
    }
    public static void onAuthStopped(Object owner) {
        FaceIslandAuthRequest request = FaceIslandAuthRequest.forOwner(owner);
        if (request == null) return;
        FaceIslandAuthStopReason reason = request.terminalReason;
        if (reason == null) reason = request.failureObserved
                ? FaceIslandAuthStopReason.FAILED : FaceIslandAuthStopReason.STOPPED;
        send("AUTH_STOP", request, request.user, 0, false, reason.name());
    }

    /** 捕获调用开始时的认证身份，返回值仅供配对的结束通知使用。 */
    public static Object captureAuthRequest(Object owner) { return FaceIslandAuthRequest.forOwner(owner); }

    /** 仓库主动取消具有独立语义，不因之前出现过未识别而改成失败。 */
    public static void onAuthCancelled(Object captured) {
        if (!(captured instanceof FaceIslandAuthRequest)) return;
        FaceIslandAuthRequest request = (FaceIslandAuthRequest) captured;
        if (request.terminalReason == null) request.terminalReason = FaceIslandAuthStopReason.CANCELLED;
        send("AUTH_STOP", request, request.user, 0, false, request.terminalReason.name());
    }

    /** 保存原始错误码，系统及用户取消按取消收尾。 */
    static void onAuthError(FaceIslandAuthRequest request, int code) {
        request.terminalReason = FaceIslandAuthStopReason.fromError(code);
        send("AUTH_STOP", request, request.user, code, false, request.terminalReason.name());
    }

    /** 单次未识别仅记录事实，认证继续运行时维持扫描。 */
    static void onFaceAttemptFailed(FaceIslandAuthRequest request) {
        send("FACE_ATTEMPT_FAILED", request, request.user, 0, false, "");
    }
    public static void onDetectionChanged(Object owner) { send("DETECTION", owner, -1, 0, false, ""); }
    public static void onFaceProduced(Object result) {
        try {
            FaceIslandAuthRequest request = FaceIslandAuthRequest.currentCallback();
            FaceIslandAuthRequest.remember(result, request);
            int user = FaceIslandReflect.number(FaceIslandReflect.call(result, "getUserId"), -1);
            send("FACE_PRODUCED", request, user, 0, false, "");
        } catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }
    public static Object enterFaceAcceptance(Object status) {
        try { return FaceIslandAuthRequest.enterAcceptance(status); }
        catch (Throwable error) { FaceIslandErrorLog.probe("读取人脸认证状态失败", error); return null; }
    }
    public static void leaveFaceAcceptance(Object previous) { FaceIslandAuthRequest.leaveAcceptance(previous); }
    public static void onFaceAccepted(Object monitor, int user, boolean strong) {
        send("FACE_ACCEPTED", FaceIslandAuthRequest.accepting(), user, 0, strong, "");
    }

    /** 观察原生 PromptIconState，不拦截状态更新或 Lottie 播放。 */
    public static void onPromptIconState(Object state) {
        try {
            Object modality = FaceIslandReflect.optionalField(state, "activeBiometricAuthType");
            boolean face = String.valueOf(modality).toUpperCase(java.util.Locale.ROOT).contains("FACE");
            FaceIslandController.get().onPromptIconState(
                    face,
                    FaceIslandReflect.bool(FaceIslandReflect.optionalField(state, "shouldLoop")),
                    FaceIslandReflect.bool(FaceIslandReflect.optionalField(state, "showingError")),
                    FaceIslandReflect.number(FaceIslandReflect.optionalField(state, "asset"), -1),
                    SystemClock.elapsedRealtime());
        } catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }

    /** 接收人脸 Lottie 正常播放结束，释放组合模式的终态等待门控。 */
    public static void onNativeLottieFinished(Object view) {
        try { FaceIslandController.get().onNativeLottieFinished(view); }
        catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }

    /** 接收目标 ROM 的 MIUI 锁屏成功矢量动画结束。 */
    public static void onNativeFaceAnimationFinished(Object callback, Object drawable) {
        try { FaceIslandController.get().onNativeLottieFinished(callback); }
        catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }

    /** 接收锁屏原生人脸视图的真实可见性变化。 */
    public static void onNativeFaceViewVisibility(Object view, int requested, int applied) {
        try {
            FaceIslandController.get().onNativeFaceViewVisibility(
                    view,
                    requested == View.VISIBLE
                            && applied == View.VISIBLE);
        } catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }

    /** 透明化锁屏独立笑脸视图，但保留 View 的可见状态和动画回调。 */
    public static void maskNativeFaceView(Object view) {
        NATIVE_FACE_MASK.hide(view);
    }

    /** 恢复透明化前的锁屏独立笑脸视图状态。 */
    public static void restoreNativeFaceViewMask(Object view) {
        NATIVE_FACE_MASK.restore(view);
    }

    /** 锁屏接管关闭时恢复已有原生视图，不等待下一次 setVisibility。 */
    public static void restoreNativeFaceViewMasks() { NATIVE_FACE_MASK.restoreAll(); }

    /** 返回当前周期是否需要隐藏锁屏独立笑脸视图。 */
    public static boolean shouldHideNativeFaceView() {
        try { return FaceIslandController.get().shouldHideNativeFaceView(); }
        catch (Throwable error) { FaceIslandErrorLog.probe("读取原生人脸可见性失败", error); return false; }
    }

    /** 供插件进程过滤原生 Face Island 时读取当前周期模式。 */
    public static boolean shouldHideNativeFaceIsland() {
        try { return FaceIslandController.get().shouldHideNativeFaceIsland(); }
        catch (Throwable error) { FaceIslandErrorLog.probe("读取原生人脸可见性失败", error); return false; }
    }

    /** 接收插件原生 DynamicIslandData，保留其原生展开视图和业务生命周期。 */
    public static void onNativeFaceIslandAdded(Object data) {
        try {
            Object key = FaceIslandReflect.optionalField(data, "key");
            if (key == null) key = FaceIslandReflect.call(data, "getKey");
            FaceIslandController.get().onNativeFaceIslandAdded(
                    key == null ? null : String.valueOf(key), data);
        } catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }

    /** 在插件登记或更新原生人脸条目前补齐系统布局 View。 */
    public static void onNativeFaceIslandBeforeUpdate(Object data, Object pluginOwner) {
        try { FaceIslandController.get().prepareNativeFaceData(data, pluginOwner); }
        catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }

    /** 接收插件原生条目移除，作为组合模式的终态兜底。 */
    public static void onNativeFaceIslandRemoved(String key) {
        try { FaceIslandController.get().onNativeFaceIslandRemoved(key); }
        catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }

    /** 标记 FocusNotificationPreHandler 正在播放的原生 face_recognition Lottie。 */
    public static void onNativeFaceLottieView(Object view, String resourceName) {
        try { FaceIslandRuntimeTrace.markFaceLottieView(view, resourceName); }
        catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }

    /** 标记插件 IslandIconViewHolder 中由原生 face_recognition 创建的大小岛 Lottie。 */
    public static void onNativeFaceIconHolderBound(Object holder, Object template, Object data) {
        try {
            String business = String.valueOf(FaceIslandReflect.optionalField(template, "business"));
            if (business == null || !business.contains("face_recognition")) {
                Object value = FaceIslandReflect.optionalField(template, "business");
                if (value == null || !"face_recognition".equals(String.valueOf(value))) return;
            }
            if (!FaceIslandController.isNativeFaceData(data)) return;
            FaceIslandRuntimeTrace.markFaceLottieView(
                    FaceIslandReflect.optionalField(holder, "lottieBigView"),
                    "face_recognition");
            FaceIslandRuntimeTrace.markFaceLottieView(
                    FaceIslandReflect.optionalField(holder, "lottieView"),
                    "face_recognition_small");
        } catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }
    /** 从协程对象取出当前认证状态，保持成功结果与本次回调一一对应。 */
    public static Object enterFaceAcceptanceFromCoroutine(Object coroutine) {
        try {
            return enterFaceAcceptance(FaceIslandReflect.optionalField(coroutine, "L$0"));
        } catch (Throwable error) {
            FaceIslandErrorLog.probe("读取协程认证状态失败", error);
            return null;
        }
    }
    /** 在原指纹流程进入前保存息屏来源，之后的唤醒不能改写本次结果。 */
    public static Object enterFingerprintOrigin() {
        return FaceIslandFingerprintFlow.enterOrigin(FaceIslandController.get().isNonInteractiveFingerprintContext());
    }

    /** 释放本次原始指纹调用的显示状态快照。 */
    public static void leaveFingerprintOrigin(Object previous) {
        FaceIslandFingerprintFlow.leaveOrigin(previous);
    }

    /** 在系统登记指纹结果后建立候选，不把硬件匹配当成最终放行。 */
    public static void onFingerprintProduced(Object monitor, int user, boolean strong) {
        try {
            FaceIslandController controller = FaceIslandController.get();
            FaceIslandFingerprintFlow.Token token = FaceIslandFingerprintFlow.produced(monitor, user, strong,
                    controller.screenBoundary(), controller.showRequestIdentity(), SystemClock.elapsedRealtime());
            send("FINGERPRINT_PRODUCED", token, user, 0, strong, "");
        } catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }
    public static Object enterFingerprintPolicy(Object injector, int user, Object source, boolean strong) {
        try {
            FaceIslandController controller = FaceIslandController.get();
            return FaceIslandFingerprintFlow.enter(FaceIslandReflect.field(injector, "keyguardUpdateMonitor"),
                    user, strong, "FINGERPRINT".equals(String.valueOf(source)), controller.screenBoundary(),
                    controller.showRequestIdentity(), SystemClock.elapsedRealtime());
        } catch (Throwable ignored) { return null; }
    }
    /** 读取系统成功标记，用于区分认证成功和提前返回。 */
    public static boolean isBiometricAuthenticated(Object injector) {
        return FaceIslandReflect.boolField(injector, "biometricAuthenticated");
    }
    /** 在系统认证方法进入前确认当前调用属于锁屏或直达唤醒上下文。 */
    public static boolean isFingerprintUnlockContext(Object injector) {
        Object mediator = FaceIslandReflect.optionalField(injector, "keyguardViewMediator");
        return FaceIslandReflect.boolField(mediator, "mShowing")
                || !FaceIslandReflect.boolField(mediator, "mDeviceInteractive")
                || FaceIslandReflect.boolField(mediator, "mPendingLock");
    }
    /** 在生物识别成功方法返回后补交指纹结果，覆盖系统直达唤醒分支。 */
    public static void onFingerprintBiometricAuthenticated(Object injector, int user,
                                                           Object source, boolean strong,
                                                           boolean wasAuthenticated,
                                                           boolean unlockContext) {
        if (!"FINGERPRINT".equals(String.valueOf(source))) return;
        try {
            if (wasAuthenticated || !unlockContext) return;
            if (!FaceIslandReflect.boolField(injector, "biometricAuthenticated")) return;
            FaceIslandController controller = FaceIslandController.get();
            Object monitor = FaceIslandReflect.field(injector, "keyguardUpdateMonitor");
            FaceIslandFingerprintFlow.Token token = FaceIslandFingerprintFlow.acceptAuthenticated(
                    monitor, user, strong, controller.screenBoundary(),
                    controller.showRequestIdentity(), SystemClock.elapsedRealtime());
            if (token != null) {
                send("FINGERPRINT_DIRECT_ACCEPTED", token, user, 0, strong, "");
            }
        } catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }
    public static void leaveFingerprintPolicy(Object previous, Object injector) {
        boolean pending = false;
        FaceIslandFingerprintFlow.Token token = FaceIslandFingerprintFlow.current();
        try {
            if (token != null) {
                Object controller = FaceIslandReflect.call(FaceIslandReflect.field(injector, "biometricUnlockController"), "get");
                Object item = FaceIslandReflect.optionalField(controller, "mPendingAuthenticated");
                pending = item != null && FaceIslandReflect.number(FaceIslandReflect.optionalField(item, "userId"), -1) == token.user
                        && "FINGERPRINT".equals(String.valueOf(FaceIslandReflect.optionalField(item, "biometricSourceType")))
                        && FaceIslandReflect.boolField(item, "isStrongBiometric") == token.strong;
            }
        } catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
        finally {
            if (token != null) send("FINGERPRINT_POLICY_END", token, token.user, 0, token.strong, "");
            FaceIslandFingerprintFlow.leave(previous, pending);
        }
    }
    /** 仅在原版实际调用 notifyKeyguardAuthenticated 后接收对应政策栈内的指纹。 */
    public static void onFingerprintUnlockBranch(Object biometricController) {
        try {
            FaceIslandFingerprintFlow.Token token = FaceIslandFingerprintFlow.current();
            if (token == null) return;
            FaceIslandController controller = FaceIslandController.get();
            Object monitor = FaceIslandReflect.field(biometricController, "mUpdateMonitor");
            Object tracker = FaceIslandReflect.field(monitor, "mStrongAuthTracker");
            int strongAuth = FaceIslandReflect.number(FaceIslandReflect.call(tracker, "getStrongAuthForUser", token.user), -1);
            boolean allowed = monitor == token.monitor && strongAuth >= 0 && (strongAuth & 4096) == 0
                    && !FaceIslandReflect.bool(FaceIslandReflect.call(monitor, "isSimPinSecure"))
                    && FaceIslandReflect.bool(FaceIslandReflect.call(monitor, "isUnlockingWithBiometricAllowed", token.strong));
            int mode = FaceIslandReflect.number(FaceIslandReflect.field(biometricController, "mMode"), -1);
            FaceIslandFingerprintFlow.Token accepted = allowed ? FaceIslandFingerprintFlow.accept(monitor, mode,
                    controller.screenBoundary(), controller.showRequestIdentity(), SystemClock.elapsedRealtime()) : null;
            send("FINGERPRINT_ACCEPTED", accepted, token.user, mode, token.strong, "");
        } catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }
    public static void onCredentialChecked(Object controller, int user, int kind) { send("CREDENTIAL_CHECKED", controller, user, kind, false, ""); }
    public static void onCredentialRejected(Object controller, int user) { send("CREDENTIAL_REJECTED", controller, user, 0, false, ""); }
    public static Object beginCredentialFinish(Object container, int user) {
        try { return FaceIslandController.get().prepareCredential(container, user); }
        catch (Throwable error) { FaceIslandErrorLog.probe("读取人脸认证状态失败", error); return null; }
    }
    /** 从安全页面的内部回调对象找到外层控制器，再建立凭据事务。 */
    public static Object beginCredentialFinishFromCallback(Object callback, int user) {
        return beginCredentialFinish(outerObject(callback), user);
    }
    public static Object enterCredentialRequest(Object token) { return FaceIslandCredentialFlow.enterRequest(token); }
    public static void leaveCredentialRequest(Object previous) { FaceIslandCredentialFlow.leaveRequest(previous); }
    public static void onDoneRequest(Object mediator, int user) {
        try {
            FaceIslandCredentialFlow.requested(outerObject(mediator), user);
        }
        catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }
    /** 接收 KeyguardViewMediator$5 的 keyguardDone 请求。 */
    public static void onDoneRequestFromCallback(Object callback, int user) {
        onDoneRequest(outerObject(callback), user);
    }
    public static void onCredentialPending(Object mediator, int user, Object token, Object callback) {
        try {
            FaceIslandCredentialFlow.pending(outerObject(mediator), user, token, callback);
        }
        catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }
    public static void onExitAnimationCreated(Object callback, Object mediator, int user) {
        try { FaceIslandCredentialFlow.bindCallback(callback, mediator, user); }
        catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
        try {
            Object request = FaceIslandReflect.optionalField(mediator, "mLastShowRequest");
            long showRequest = request instanceof Number ? ((Number) request).longValue() : -1;
            FaceIslandExitCallback.bind(callback, mediator, user, FaceIslandController.get().screenBoundary(),
                    showRequest, SystemClock.elapsedRealtime());
        } catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }
    public static Object enterExitCallback(Object callback) { return FaceIslandCredentialFlow.enterCallback(callback); }
    public static void leaveExitCallback(Object previous) { FaceIslandCredentialFlow.leaveCallback(previous); }
    public static void onMediatorDone(Object mediator) {
        try { send("MEDIATOR_DONE", FaceIslandCredentialFlow.consume(mediator), -1, 0, false, ""); }
        catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }
    public static void onHide(Object mediator) { send("HIDE", mediator, -1, 0, false, ""); }
    /** 锁屏退出动画完成；此时才允许开始桌面保留计时。 */
    public static void onHideAnimationFinished(Object callback) {
        send("HIDE_ANIMATION_FINISHED", callback, -1, 0, false, "");
    }
    public static void onHideCancelled(Object mediator) {
        try { FaceIslandExitCallback.cancel(mediator); }
        catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
        send("HIDE_CANCELLED", mediator, -1, 0, false, "");
    }
    /** 在原版熄屏流程开始时作废认证，画面可独立收缩。 */
    public static void onSleepStarted(Object mediator) {
        try {
            FaceIslandController.get().recordSleepStarted(SystemClock.elapsedRealtime());
            send("SLEEP_BEGIN", mediator, -1, 0, false, "");
        } catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }
    public static void onSleepFinished(Object mediator) { send("SLEEP_FINISHED", mediator, -1, 0, false, ""); }
    public static void onWakeStarted(Object mediator) { send("WAKE_BEGIN", mediator, -1, 0, false, ""); }
    /** 从 KeyguardService 的回调对象找到实际的 KeyguardViewMediator。 */
    public static void onSleepStartedFromService(Object callback) {
        Object mediator = mediatorFromServiceCallback(callback);
        if (mediator != null) onSleepStarted(mediator);
    }
    public static void onSleepFinishedFromService(Object callback) {
        Object mediator = mediatorFromServiceCallback(callback);
        if (mediator != null) onSleepFinished(mediator);
    }
    public static void onWakeStartedFromService(Object callback) {
        Object mediator = mediatorFromServiceCallback(callback);
        if (mediator != null) onWakeStarted(mediator);
    }
    public static void onKeyguardStateFromService(Object callback) {
        Object mediator = mediatorFromServiceCallback(callback);
        if (mediator != null) onKeyguardState(mediator);
    }
    public static void onKeyguardState(Object mediator) {
        try {
            boolean invalid = !FaceIslandReflect.boolField(mediator, "mDeviceInteractive")
                    || FaceIslandReflect.boolField(mediator, "mGoingToSleep")
                    || FaceIslandReflect.boolField(mediator, "mDozing")
                    || FaceIslandReflect.boolField(mediator, "mAodShowing");
            FaceIslandController.get().recordSystemSnapshot(invalid, SystemClock.elapsedRealtime());
            send(invalid ? "SYSTEM_SLEEP" : "SYSTEM_STATE", mediator, -1, 0, false, "");
        } catch (Throwable error) { FaceIslandErrorLog.error("钩子状态读取失败", error); }
    }
    /** 隐藏锁屏原生人脸图标，保留占位和原版认证点击链。 */
    public static void hideNativeFaceIcon(Object container, Object faceView) {
        try {
            if (container instanceof View) {
                ((View) container).setVisibility(View.INVISIBLE);
            }
            if (faceView != null) {
                FaceIslandReflect.call(faceView, "setVisibilityDirect", Integer.valueOf(View.INVISIBLE));
            }

        } catch (Throwable error) {
            FaceIslandErrorLog.error("隐藏原生人脸图标失败", error);
        }
    }

    /** 只把原生人脸图标从可见改为占位隐藏，保留 GONE 和原始布局行为。 */
    public static int normalizeNativeFaceVisibility(int requested) {
        // 不再改写 visibility；直接改为透明，避免中断系统 AnimatedVectorDrawable 回调。
        return requested;
    }

    private static Object mediatorFromServiceCallback(Object callback) {
        Object service = outerObject(callback);
        return FaceIslandReflect.optionalField(service, "mKeyguardViewMediator");
    }

    private static Object outerObject(Object owner) {
        Object outer = FaceIslandReflect.optionalField(owner, "this$0");
        return outer == null ? owner : outer;
    }
}
