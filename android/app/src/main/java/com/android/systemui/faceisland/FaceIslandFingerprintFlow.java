package com.android.systemui.faceisland;

/** 将原始指纹结果与本次政策调用栈及解锁分支关联，不负责系统认证。 */
public final class FaceIslandFingerprintFlow {
    public static final long MAX_WAIT_MS = 2000;
    private static long serial;
    private static Token candidate;
    private static final ThreadLocal<Token> CURRENT = new ThreadLocal<Token>();
    private static final ThreadLocal<Boolean> ORIGIN = new ThreadLocal<Boolean>();

    /** 身份只来自原结果入口；政策接受及画面消费各只能发生一次。 */
    public static final class Token {
        public final long id, boundary, showRequest, at;
        public final Object monitor;
        public final int user;
        public final boolean strong;
        public final boolean fromNonInteractive;
        public long acceptedAt = -1;
        private boolean consumed;
        private Token(Object owner, int resultUser, boolean isStrong, long epoch, long lock, long now) {
            id = ++serial; monitor = owner; user = resultUser; strong = isStrong;
            boundary = epoch; showRequest = lock; at = now;
            fromNonInteractive = Boolean.TRUE.equals(ORIGIN.get());
        }
    }

    private FaceIslandFingerprintFlow() {}

    public static Token current() { return CURRENT.get(); }

    /** 在原认证入口固定显示状态，嵌套解锁调用沿用最外层的真实来源。 */
    public static Object enterOrigin(boolean nonInteractive) {
        Boolean previous = ORIGIN.get();
        ORIGIN.set(previous == null ? Boolean.valueOf(nonInteractive) : previous);
        return previous;
    }

    /** 离开原调用栈后恢复来源，防止影响下一次亮屏指纹认证。 */
    public static void leaveOrigin(Object previous) {
        if (previous instanceof Boolean) ORIGIN.set((Boolean) previous);
        else ORIGIN.remove();
    }

    public static synchronized Token produced(Object monitor, int user, boolean strong,
            long boundary, long showRequest, long now) {
        candidate = monitor == null || user < 0 || showRequest < 0 ? null
                : new Token(monitor, user, strong, boundary, showRequest, now);
        return candidate;
    }

    /** 非指纹或身份不符的嵌套调用会屏蔽外层令牌，离开时再恢复。 */
    public static synchronized Object enter(Object monitor, int user, boolean strong, boolean fingerprint,
            long boundary, long showRequest, long now) {
        Token previous = CURRENT.get();
        Token next = candidate;
        CURRENT.set(fingerprint && valid(next, monitor, user, boundary, showRequest, now)
                && next.strong == strong && next.acceptedAt < 0 ? next : null);
        return previous;
    }

    /** 只有原系统明确保存为待处理认证时，才允许政策结束后保留候选。 */
    public static synchronized void leave(Object previous, boolean pending) {
        Token current = CURRENT.get();
        if (!pending && current != null && candidate == current) candidate = null;
        if (previous instanceof Token) CURRENT.set((Token) previous); else CURRENT.remove();
    }

    public static synchronized Token accept(Object monitor, int mode, long boundary, long showRequest, long now) {
        Token token = CURRENT.get();
        if (token == null || token != candidate || token.acceptedAt >= 0) return null;
        if (!unlockMode(mode) || !valid(token, monitor, token.user, boundary, showRequest, now)) {
            candidate = null;
            CURRENT.remove();
            return null;
        }
        token.acceptedAt = now;
        candidate = null;
        return token;
    }

    /** 接收系统已确认的指纹认证，覆盖不经过 startWakeAndUnlock 的直达唤醒分支。 */
    public static synchronized Token acceptAuthenticated(Object monitor, int user, boolean strong,
            long boundary, long showRequest, long now) {
        Token token = CURRENT.get();
        if (token == null) token = candidate;
        if (token != null && token.acceptedAt >= 0) return null;
        if (token != null && (token != candidate || token.strong != strong
                || !valid(token, monitor, user, boundary, showRequest, now))) {
            if (CURRENT.get() == token) CURRENT.remove();
            if (candidate == token) candidate = null;
            token = null;
        }
        boolean created = false;
        if (token == null) {
            if (monitor == null || user < 0) return null;
            token = new Token(monitor, user, strong, boundary, showRequest, now);
            candidate = token;
            created = true;
        }
        token.acceptedAt = now;
        if (!created && candidate == token) candidate = null;
        return token;
    }

    public static synchronized boolean valid(Token token, Object monitor, int user,
            long boundary, long showRequest, long now) {
        return token != null && !token.consumed && token.monitor == monitor && token.user == user
                && token.boundary == boundary && token.showRequest == showRequest
                && now >= token.at && now - token.at <= MAX_WAIT_MS;
    }

    public static synchronized boolean consume(Token token, Object monitor, int user,
            long boundary, long showRequest, long now) {
        if (token == null || token.acceptedAt < 0 || !valid(token, monitor, user, boundary, showRequest, now)) return false;
        token.consumed = true;
        return true;
    }

    /** 本机的仅唤醒、无动作及要求密码模式不属于成功退出。 */
    public static boolean unlockMode(int mode) {
        return mode == 1 || mode == 2 || mode == 5 || mode == 6 || mode == 7;
    }
}
