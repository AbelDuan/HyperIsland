package com.android.systemui.faceisland;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.SystemClock;
import android.view.SurfaceControlViewHost;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.graphics.PixelFormat;
import com.leon.superisland.module.RuntimeSettings;
import com.leon.superisland.preview.SettingsPreviewProtocol;

/** SystemUI 内独立的预览宿主，仅接受模块应用身份确认后的请求。 */
final class FaceIslandSettingsPreviewHost {
    private static final FaceIslandSettingsPreviewHost INSTANCE = new FaceIslandSettingsPreviewHost();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Context context;
    private SurfaceControlViewHost host;
    private FaceIslandSettingsPreviewContent content;
    private Messenger callback;
    private IBinder.DeathRecipient death;
    private long request, revision, leaseUntil;
    private int ownerUid = -1;
    private boolean surfaceDelivered;
    private String sceneStatus;
    private final Runnable expiry = this::expire;

    static void bind(Context context) { INSTANCE.register(context); }
    static void cancelForAuthentication() { INSTANCE.main.post(() -> INSTANCE.release("真实认证开始，预览已结束")); }

    private void register(Context base) {
        if (context != null || android.os.Build.VERSION.SDK_INT < 34) return;
        Context app = base.getApplicationContext();
        if (app == null) app = base;
        final Context receiverContext = app;
        try {
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context ignored, Intent intent) {
                    int uid = getSentFromUid();
                    try {
                        if (!SettingsPreviewProtocol.MODULE.equals(getSentFromPackage())
                                || receiverContext.getPackageManager().getPackageUid(SettingsPreviewProtocol.MODULE, 0) != uid) return;
                        handle(uid, intent.getExtras());
                    } catch (Throwable error) {
                        RuntimeSettings.persistError("SuperIslandPreview", "预览创建失败", error);
                        if (ownerUid == uid) release(null);
                        respond(intent.getExtras(), "预览创建失败，" + error.getClass().getSimpleName(), true);
                    }
                }
            }, new IntentFilter(SettingsPreviewProtocol.ACTION), null, main, Context.RECEIVER_EXPORTED);
            android.hardware.display.DisplayManager displays = app.getSystemService(android.hardware.display.DisplayManager.class);
            context = app.createDisplayContext(displays.getDisplay(android.view.Display.DEFAULT_DISPLAY));
        } catch (Throwable error) {
            android.util.Log.w("SuperIslandPreview", "预览接收器初始化失败", error);
            RuntimeSettings.persistError("SuperIslandPreview", "预览接收器初始化失败", error);
        }
    }

    private void handle(int uid, Bundle data) throws Exception {
        if (data == null) return;
        int operation = data.getInt("operation");
        long id = data.getLong("request");
        long incomingRevision = data.getLong("revision");
        if (operation == SettingsPreviewProtocol.TOUCH) {
            if (uid == ownerUid && id == request && incomingRevision == revision && host != null && content != null
                    && SystemClock.uptimeMillis() < leaseUntil && RuntimeSettings.moduleEnabled()
                    && FaceIslandController.get().canStartSettingsPreview() && !FaceIslandAppLockController.get().isActive()) {
                content.forwardTouch(data, incomingRevision);
            }
            return;
        }
        if (operation == SettingsPreviewProtocol.KEEP || operation == SettingsPreviewProtocol.CLOSE) {
            if (uid != ownerUid || id != request) return;
            if (operation == SettingsPreviewProtocol.KEEP) leaseUntil = SystemClock.uptimeMillis() + 4500L;
            else release(null);
            return;
        }
        if (operation != SettingsPreviewProtocol.OPEN && operation != SettingsPreviewProtocol.UPDATE) return;
        boolean available = RuntimeSettings.moduleEnabled() && FaceIslandController.get().canStartSettingsPreview()
                && !FaceIslandAppLockController.get().isActive();
        if (!available) {
            if (uid == ownerUid && id == request) release(null);
            respond(data, "当前无法预览，请结束认证并确认总开关已开启", true);
            return;
        }
        if (operation == SettingsPreviewProtocol.UPDATE) {
            if (uid != ownerUid || id != request || host == null || content == null) {
                respond(data, "预览会话已结束", true);
                return;
            }
            if (incomingRevision <= revision) return;
            revision = incomingRevision;
            leaseUntil = SystemClock.uptimeMillis() + 4500L;
            try {
                // 先确认请求，再让场景的材质状态覆盖通用连接提示。
                sendStatus("原生组件已连接", false, false);
                content.update(data, incomingRevision, text -> sendSceneStatus(id, incomingRevision, text));
                sendTouchState();
            } catch (Throwable error) {
                // 新前景构造失败时保留已经显示的画面。
                sendStatus("预览更新失败，" + error.getClass().getSimpleName(), false, false);
            }
            return;
        }
        int width = data.getInt("width"), height = data.getInt("height");
        if (width <= 0 || width > 1600 || height <= 0 || height > 2200) {
            respond(data, "预览尺寸不可用", true);
            return;
        }
        if (uid == ownerUid && id == request && host != null && incomingRevision <= revision) return;
        release("预览已结束");
        request = id;
        revision = incomingRevision;
        ownerUid = uid;
        callback = data.getParcelable("callback", Messenger.class);
        IBinder token = data.getBinder("hostToken");
        if (callback == null || token == null) throw new IllegalArgumentException("缺少画面连接参数");
        death = () -> main.post(() -> { if (request == id) release(null); });
        callback.getBinder().linkToDeath(death, 0);
        host = new SurfaceControlViewHost(context, context.getDisplay(), token);
        content = new FaceIslandSettingsPreviewContent(context, data, width, height, incomingRevision,
                text -> sendSceneStatus(id, incomingRevision, text));
        content.setPhaseCallback((sceneRevision, phase, label) -> {
            if (request == id && revision == sceneRevision && host != null) sendPhase(phase, label);
        });
        FaceIslandSettingsPreviewContent openingContent = content;
        SurfaceControlViewHost openingHost = host;
        ViewTreeObserver.OnPreDrawListener firstFrame = new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                openingContent.getViewTreeObserver().removeOnPreDrawListener(this);
                Runnable deliver = () -> {
                    if (request == id && host == openingHost && content == openingContent) {
                        surfaceDelivered = true;
                        sendStatus(sceneStatus != null ? sceneStatus : "原生组件已连接", true, false);
                    }
                };
                // 硬件绘制等待提交；软件绘制在本帧完成后的下一帧交付。
                if (openingContent.isHardwareAccelerated()) {
                    openingContent.getViewTreeObserver().registerFrameCommitCallback(() -> main.post(deliver));
                } else {
                    openingContent.postOnAnimation(deliver);
                }
                return true;
            }
        };
        content.getViewTreeObserver().addOnPreDrawListener(firstFrame);
        attachNonInteractiveHost(content, width, height);
        leaseUntil = SystemClock.uptimeMillis() + 4500L;
        main.postDelayed(expiry, 1000L);
    }

    /** 优先使用系统内部窗口参数，避免嵌入窗口抢走输入与返回键。 */
    private void attachNonInteractiveHost(View view, int width, int height) throws Exception {
        try {
            java.lang.reflect.Method method = SurfaceControlViewHost.class.getDeclaredMethod(
                    "setView", View.class, WindowManager.LayoutParams.class);
            method.setAccessible(true);
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(width, height,
                    WindowManager.LayoutParams.TYPE_APPLICATION,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT);
            method.invoke(host, view, params);
        } catch (NoSuchMethodException missing) {
            // 部分系统隐藏或移除旧重载；保留画面，但嵌入前景不处理触摸。
            host.setView(view, width, height);
        }
    }

    private void sendSceneStatus(long id, long sceneRevision, String text) {
        if (request != id || revision != sceneRevision || host == null) return;
        sceneStatus = text;
        if (surfaceDelivered) sendStatus(text, false, false);
    }

    private void expire() {
        if (host == null) return;
        if (!RuntimeSettings.moduleEnabled() || !FaceIslandController.get().canStartSettingsPreview()
                || FaceIslandAppLockController.get().isActive()
                || SystemClock.uptimeMillis() >= leaseUntil) release("预览已结束");
        else main.postDelayed(expiry, 1000L);
    }

    private void sendStatus(String status, boolean includeSurface, boolean closed) {
        if (callback == null) return;
        SurfaceControlViewHost.SurfacePackage surface = null;
        try {
            Message message = Message.obtain();
            message.what = SettingsPreviewProtocol.RESULT;
            message.getData().putLong("request", request);
            message.getData().putLong("revision", revision);
            message.getData().putBoolean("closed", closed);
            message.getData().putString("status", status);
            if (content != null && !closed) content.putTouchState(message.getData(), revision);
            if (includeSurface && host != null) {
                surface = host.getSurfacePackage();
                message.getData().putParcelable("surface", surface);
            }
            callback.send(message);
        } catch (Throwable error) {
            FaceIslandErrorLog.error("预览状态回传失败", error);
            if (!closed) release(null);
        } finally { if (surface != null) surface.release(); }
    }

    private void sendTouchState() {
        if (callback == null || content == null) return;
        try {
            Message message = Message.obtain();
            message.what = SettingsPreviewProtocol.RESULT;
            message.getData().putLong("request", request);
            message.getData().putLong("revision", revision);
            content.putTouchState(message.getData(), revision);
            callback.send(message);
        } catch (Throwable error) { FaceIslandErrorLog.error("预览触摸状态回传失败", error); release(null); }
    }

    private void sendPhase(String phase, String label) {
        if (callback == null) return;
        try {
            Message message = Message.obtain();
            message.what = SettingsPreviewProtocol.RESULT;
            message.getData().putLong("request", request);
            message.getData().putLong("revision", revision);
            message.getData().putString("phase", phase);
            message.getData().putString("phaseLabel", label);
            if (content != null) content.putTouchState(message.getData(), revision);
            callback.send(message);
        } catch (Throwable error) { FaceIslandErrorLog.error("预览触摸状态回传失败", error); release(null); }
    }

    private void respond(Bundle data, String text, boolean closed) {
        if (data == null) return;
        try {
            Messenger target = data.getParcelable("callback", Messenger.class);
            if (target == null) return;
            Message message = Message.obtain();
            message.what = SettingsPreviewProtocol.RESULT;
            message.getData().putLong("request", data.getLong("request"));
            message.getData().putLong("revision", data.getLong("revision"));
            message.getData().putBoolean("closed", closed);
            message.getData().putString("status", text);
            target.send(message);
        } catch (Throwable error) {
            FaceIslandErrorLog.error("预览状态消息发送失败", error);
        }
    }

    private void release(String status) {
        if (status != null) sendStatus(status, false, true);
        if (callback != null && death != null) callback.getBinder().unlinkToDeath(death, 0);
        callback = null;
        death = null;
        if (content != null) content.dispose();
        if (host != null) host.release();
        content = null;
        host = null;
        ownerUid = -1;
        surfaceDelivered = false;
        sceneStatus = null;
        main.removeCallbacks(expiry);
    }
}
