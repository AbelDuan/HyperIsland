package com.leon.superisland.applock;

/** 定义应用锁消息中的状态、会话边界和有效期。 */
public final class AppLockEventProtocol {
    public static final int VERSION = 1;
    public static final String SECURITY_CENTER = "com.miui.securitycenter";
    public static final String SYSTEM_UI = "com.android.systemui";
    public static final String EVENT_ACTION = "com.leon.superisland.action.APPLOCK_EVENT";
    public static final String COMMAND_ACTION = "com.leon.superisland.action.APPLOCK_COMMAND";
    public static final String PERMISSION = "android.permission.STATUS_BAR_SERVICE";
    public static final long HEARTBEAT_MS = 500L;
    public static final long LEASE_MS = 1500L;

    private AppLockEventProtocol() { }

    /** 每次发送新建一份完整事实，接收端只复制经过校验的字段。 */
    public static final class Event {
        public String sourceEpoch = "";
        public String rendererEpoch = "";
        public long sessionId, startedAtMs, attemptId, sequence, occurredAtMs, leaseId;
        public int userId, displayId;
        public String state = "OPEN";
        public String authKind = "NONE";
        public boolean foreground, retryAllowed, localFace, visualSupported;
        public long acceptedAtMs = -1L, releasedAtMs = -1L, hiddenAtMs = -1L;

        public boolean validAt(long now) {
            return validText(sourceEpoch) && rendererEpoch != null && rendererEpoch.length() <= 64
                    && sessionId > 0 && startedAtMs > 0 && startedAtMs <= occurredAtMs
                    && attemptId >= 0 && sequence > 0 && userId >= 0 && displayId >= 0
                    && fresh(occurredAtMs, now) && validState(state) && validKind(authKind)
                    && factTime(acceptedAtMs, occurredAtMs) && factTime(releasedAtMs, occurredAtMs)
                    && factTime(hiddenAtMs, occurredAtMs)
                    && (releasedAtMs < 0 || acceptedAtMs >= 0)
                    && (acceptedAtMs < 0 || !"NONE".equals(authKind));
        }
    }

    /** 命令仅请求显示接管或原生重试，认证结果来自事件。 */
    public static final class Command {
        public String sourceEpoch = "";
        public String rendererEpoch = "";
        public String action = "";
        public long sessionId, attemptId, sequence, occurredAtMs, leaseId;

        public boolean validAt(long now) {
            return validText(sourceEpoch) && validText(rendererEpoch) && sessionId > 0
                    && attemptId >= 0 && sequence > 0 && fresh(occurredAtMs, now)
                    && ("HELLO".equals(action) || "READY".equals(action)
                    || "RETRY".equals(action) || "RETRY_READY".equals(action) || "RELEASE".equals(action));
        }
    }

    private static boolean validText(String value) {
        return value != null && !value.isEmpty() && value.length() <= 64;
    }

    private static boolean fresh(long at, long now) {
        return at >= 0 && at <= now + 100L && now - at <= LEASE_MS;
    }

    private static boolean factTime(long at, long messageAt) {
        return at == -1L || (at >= 0 && at <= messageAt);
    }

    private static boolean validState(String value) {
        return "OPEN".equals(value) || "SCANNING".equals(value) || "FAILED".equals(value)
                || "STOPPED".equals(value) || "FACE_ACCEPTED".equals(value)
                || "NON_FACE_ACCEPTED".equals(value) || "CREDENTIAL".equals(value)
                || "RELEASED".equals(value) || "CLOSED".equals(value);
    }

    private static boolean validKind(String value) {
        return "NONE".equals(value) || "FACE".equals(value)
                || "FINGERPRINT".equals(value) || "CREDENTIAL".equals(value);
    }
}
