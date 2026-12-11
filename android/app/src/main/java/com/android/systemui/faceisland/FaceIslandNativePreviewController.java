package com.android.systemui.faceisland;

import com.leon.superisland.module.RuntimeSettings;

import java.util.Map;

/** 管理设置页触发的一次性原生 face_recognition 诊断条目。 */
public final class FaceIslandNativePreviewController {
    private long lastRequest = -1L;
    private long expiresAtMs;
    private Object content;
    private Object data;
    private boolean requestHandled;
    private String lastBlockedReason;

    /** 轮询远程请求并在插件原生入口显示或清理测试条目。 */
    public void refresh(FaceIslandController owner) {
        long request = RuntimeSettings.nativeFacePreviewRequest();
        long requestedUntil = RuntimeSettings.nativeFacePreviewUntilMs();
        long wallNowMs = System.currentTimeMillis();
        if (request <= 0L) return;

        if (request != lastRequest) {
            remove("NEW_REQUEST");
            lastRequest = request;
            requestHandled = false;
            lastBlockedReason = null;
        }

        if (data != null) {
            if (wallNowMs >= expiresAtMs || !owner.canStartNativeFacePreview()) {
                remove(wallNowMs >= expiresAtMs ? "REQUEST_EXPIRED" : "REAL_AUTH_EVENT");
            }
            return;
        }
        if (requestHandled) return;
        if (requestedUntil <= wallNowMs) {
            requestHandled = true;
            trace("REQUEST_EXPIRED", null, "request=" + request);
            return;
        }
        if (!owner.canStartNativeFacePreview()) {
            requestHandled = true;
            traceBlocked(request, "BUSY_WITH_REAL_AUTH");
            return;
        }

        Object currentContent = owner.currentPluginContent();
        if (currentContent == null) {
            traceBlocked(request, "PLUGIN_CONTENT_UNAVAILABLE");
            return;
        }
        if (hasFaceEntry(currentContent)) {
            requestHandled = true;
            traceBlocked(request, "FACE_ENTRY_ALREADY_PRESENT");
            return;
        }

        try {
            int user = owner.currentUserForNativePreview();
            Object created = FaceIslandNativeFaceBridge.publishPreview(currentContent, request, user);
            if (created == null) {
                traceBlocked(request, "PUBLISH_RETURNED_NULL");
                return;
            }
            content = currentContent;
            data = created;
            expiresAtMs = requestedUntil;
            requestHandled = true;
            FaceIslandRuntimeTrace.nativeFaceBridge(
                    "TEST_PUBLISH", data, null, null, "request=" + request);
        } catch (Throwable error) {
            traceBlocked(request, error.getClass().getSimpleName());
        }
    }

    /** 清理测试条目，避免认证或屏幕状态切换时遗留诊断窗口。 */
    public void cancel(String reason) {
        remove(reason);
    }

    /** 返回当前是否存在测试条目。 */
    public boolean isActive() {
        return data != null;
    }

    private void remove(String reason) {
        Object oldContent = content;
        Object oldData = data;
        content = null;
        data = null;
        expiresAtMs = 0L;
        if (oldContent == null || oldData == null) return;
        FaceIslandNativeFaceBridge.remove(oldContent, oldData);
        FaceIslandRuntimeTrace.nativeFaceBridge(
                "TEST_REMOVE", oldData, null, null, "reason=" + reason);
    }

    private boolean hasFaceEntry(Object pluginContent) {
        try {
            Object real;
            try {
                real = FaceIslandReflect.call(pluginContent, "real");
            } catch (Throwable error) {
                FaceIslandErrorLog.error("读取原生预览真实内容失败", error);
                real = null;
            }
            if (real == null) real = pluginContent;
            Object islandData = FaceIslandReflect.optionalField(real, "islandData");
            return islandData instanceof Map
                    && ((Map<?, ?>) islandData).containsKey(FaceIslandNativeFaceBridge.KEY);
        } catch (Throwable error) {
            FaceIslandErrorLog.error("判断原生预览数据失败", error);
            return false;
        }
    }

    private void traceBlocked(long request, String reason) {
        if (reason.equals(lastBlockedReason)) return;
        lastBlockedReason = reason;
        trace("REQUEST_BLOCKED", null, "request=" + request + " reason=" + reason);
    }

    private void trace(String stage, Object traceData, String detail) {
        FaceIslandRuntimeTrace.nativeFaceBridge(stage, traceData, null, null, detail);
    }
}
