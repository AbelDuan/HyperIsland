package com.android.systemui.faceisland;

import com.leon.superisland.module.RuntimeSettings;

/** 管理模块自有 face_recognition 素材预览，不调用 DynamicIsland 控制器。 */
public final class FaceIslandLocalPreviewController {
    private long lastRequest = -1L;
    private boolean handled;
    private long expiresAtMs;
    private FaceIslandAppLockStyleWindow window;
    private String lastError;

    /** 读取设置页请求并维护本地窗口生命周期。 */
    public void refresh(FaceIslandController owner) {
        long request = RuntimeSettings.localFacePreviewRequest();
        long until = RuntimeSettings.localFacePreviewUntilMs();
        long now = System.currentTimeMillis();
        if (request <= 0L) return;

        if (request != lastRequest) {
            dismiss("NEW_REQUEST");
            lastRequest = request;
            handled = false;
            lastError = null;
        }
        if (window != null) {
            if (now >= expiresAtMs || !owner.canStartLocalFacePreview()) {
                dismiss(now >= expiresAtMs ? "REQUEST_EXPIRED" : "REAL_AUTH_EVENT");
            }
            return;
        }
        if (handled) return;
        if (until <= now) {
            handled = true;
            trace("LOCAL_REQUEST_EXPIRED", "request=" + request);
            return;
        }
        if (!owner.canStartLocalFacePreview()) {
            handled = true;
            traceOnce(request, "BUSY_WITH_REAL_AUTH");
            return;
        }
        try {
            FaceIslandAppLockStyleWindow created = FaceIslandAppLockStyleWindow.show(owner.systemUiContext());
            window = created;
            expiresAtMs = until;
            handled = true;
            trace("LOCAL_PUBLISH", "request=" + request + " resource=face_recognition");
        } catch (Throwable error) {
            traceOnce(request, error.getClass().getSimpleName());
        }
    }

    /** 认证、熄屏或控制器销毁时清理本地窗口。 */
    public void cancel(String reason) {
        dismiss(reason);
    }

    private void dismiss(String reason) {
        FaceIslandAppLockStyleWindow old = window;
        window = null;
        expiresAtMs = 0L;
        if (old == null) return;
        old.dismiss();
        trace("LOCAL_REMOVE", "reason=" + reason);
    }

    private void traceOnce(long request, String reason) {
        if (reason.equals(lastError)) return;
        lastError = reason;
        trace("LOCAL_REQUEST_BLOCKED", "request=" + request + " reason=" + reason);
    }

    private void trace(String stage, String detail) {
        FaceIslandRuntimeTrace.nativeFaceBridge(stage, null, null, null, detail);
    }
}
