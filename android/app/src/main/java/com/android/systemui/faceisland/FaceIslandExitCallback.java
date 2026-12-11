package com.android.systemui.faceisland;

import java.util.Iterator;
import java.util.Map;
import java.util.WeakHashMap;

/** 将退锁完成回调绑定到创建时的用户和锁屏周期。 */
final class FaceIslandExitCallback {
    private static final WeakHashMap<Object, Token> CALLBACKS = new WeakHashMap<Object, Token>();

    /** 保存回调创建时的系统身份与时间。 */
    static final class Token {
        final Object mediator;
        final int user;
        final long boundary, showRequest, createdAt;

        Token(Object mediator, int user, long boundary, long showRequest, long createdAt) {
            this.mediator = mediator;
            this.user = user;
            this.boundary = boundary;
            this.showRequest = showRequest;
            this.createdAt = createdAt;
        }
    }

    private FaceIslandExitCallback() {}

    static synchronized void bind(Object callback, Object mediator, int user, long boundary,
                                  long showRequest, long createdAt) {
        if (callback == null) return;
        CALLBACKS.remove(callback);
        if (mediator == null || user < 0 || boundary < 0 || showRequest < 0 || createdAt < 0) return;
        CALLBACKS.put(callback, new Token(mediator, user, boundary, showRequest, createdAt));
    }

    static synchronized Token consume(Object callback, Object mediator, int user, long boundary,
                                      long showRequest) {
        Token token = CALLBACKS.remove(callback);
        return token != null && token.mediator == mediator && token.user == user
                && token.boundary == boundary && token.showRequest == showRequest ? token : null;
    }

    static synchronized void cancel(Object mediator) {
        Iterator<Map.Entry<Object, Token>> iterator = CALLBACKS.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getValue().mediator == mediator) iterator.remove();
        }
    }
}
