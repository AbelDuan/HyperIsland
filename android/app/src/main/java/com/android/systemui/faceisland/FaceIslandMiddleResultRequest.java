package com.android.systemui.faceisland;

import java.util.concurrent.atomic.AtomicLong;

/** 已由系统接受的非人脸认证结果，身份独立于真实人脸请求。 */
final class FaceIslandMiddleResultRequest {
    private static final AtomicLong NEXT_ID = new AtomicLong(1L << 60);
    final String scene, source;
    final int user;
    final long cycle, originId, requestId;

    FaceIslandMiddleResultRequest(String scene, int user, long cycle, long originId, String source) {
        this.scene = scene;
        this.user = user;
        this.cycle = cycle;
        this.originId = originId;
        this.source = source;
        this.requestId = NEXT_ID.getAndIncrement();
    }
}
