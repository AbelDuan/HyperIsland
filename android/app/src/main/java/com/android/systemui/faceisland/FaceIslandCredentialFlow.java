package com.android.systemui.faceisland;

import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** 将凭据来源绑定到实际退锁请求，并隔离上一请求迟到的动画完成回调。 */
final class FaceIslandCredentialFlow {
    private static final AtomicLong SEQUENCE = new AtomicLong();
    private static final WeakHashMap<Object, Token> ACTIVE = new WeakHashMap<Object, Token>();
    private static final WeakHashMap<Object, Token> CALLBACKS = new WeakHashMap<Object, Token>();
    private static final ThreadLocal<Token> REQUEST = new ThreadLocal<Token>();
    private static final ThreadLocal<Completion> COMPLETION = new ThreadLocal<Completion>();

    /** 本次凭据完成的不可变来源，不保存密码和认证内容。 */
    static final class Token {
        final long id = SEQUENCE.incrementAndGet();
        final long cycle, round;
        final int user;
        final String source;
        Token(long cycle, long round, int user, String source) {
            this.cycle = cycle;
            this.round = round;
            this.user = user;
            this.source = source;
        }
    }

    private static final class Completion {
        final Token token;
        Completion(Token token) { this.token = token; }
    }

    private FaceIslandCredentialFlow() {}
    static Object enterRequest(Object token) {
        Token previous = REQUEST.get();
        REQUEST.set(token instanceof Token ? (Token) token : null);
        return previous;
    }
    static void leaveRequest(Object previous) {
        if (previous instanceof Token) REQUEST.set((Token) previous); else REQUEST.remove();
    }
    static synchronized void requested(Object mediator, int user) {
        pending(mediator, user, REQUEST.get(), null);
    }
    static synchronized void pending(Object mediator, int user, Object candidate, Object callback) {
        Token token = candidate instanceof Token ? (Token) candidate : null;
        if (token != null && token.user == user) ACTIVE.put(mediator, token);
        else { ACTIVE.remove(mediator); token = null; }
        if (callback != null) CALLBACKS.put(callback, token);
    }
    static synchronized void bindCallback(Object callback, Object mediator, int user) {
        Token token = ACTIVE.get(mediator);
        CALLBACKS.put(callback, token != null && token.user == user ? token : null);
    }
    static synchronized Object enterCallback(Object callback) {
        Completion previous = COMPLETION.get();
        // 未绑定凭据的回调也要占位，防它错误消费后来建立的凭据事务。
        COMPLETION.set(new Completion(CALLBACKS.get(callback)));
        return previous;
    }
    static void leaveCallback(Object previous) {
        if (previous instanceof Completion) COMPLETION.set((Completion) previous); else COMPLETION.remove();
    }
    static synchronized Token consume(Object mediator) {
        Token active = ACTIVE.get(mediator);
        Completion completion = COMPLETION.get();
        if (completion != null && completion.token != active) return null;
        ACTIVE.remove(mediator);
        return active;
    }
    static synchronized Token active(Object mediator) { return ACTIVE.get(mediator); }
    static synchronized void cancel(Object mediator) { ACTIVE.remove(mediator); }
    static synchronized void clear() { ACTIVE.clear(); }
}
