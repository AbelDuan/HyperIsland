package com.android.systemui.faceisland;

/** 只按登记身份与排队状态判断是否恢复条目，不把暂时不可见当作删除。 */
final class FaceIslandEntryState {
    private static final long FIRST_REGISTRATION_MS = 2000;
    private static final long MISSING_GRACE_MS = 1200;
    private long publishedAt = -1;
    private long missingSince = -1;
    private boolean acknowledged;

    enum Decision {
        INITIAL(true), PLUGIN_CHANGED(true), TEMPLATE_REMOVED(true),
        REGISTRATION_LOST(true), FIRST_REGISTRATION_TIMEOUT(true),
        REGISTERED(false), PENDING(false), WAIT_FIRST_REGISTRATION(false), WAIT_MISSING(false);
        final boolean publish;
        Decision(boolean publish) { this.publish = publish; }
    }

    Decision decide(boolean hasPublished, boolean samePlugin, boolean invalidated,
            boolean registered, boolean pending, long now) {
        if (!hasPublished) return Decision.INITIAL;
        if (!samePlugin) return Decision.PLUGIN_CHANGED;
        if (invalidated) return Decision.TEMPLATE_REMOVED;
        if (registered || pending) {
            acknowledged = true;
            missingSince = -1;
            return registered ? Decision.REGISTERED : Decision.PENDING;
        }
        if (!acknowledged) {
            return publishedAt >= 0 && now - publishedAt >= FIRST_REGISTRATION_MS
                    ? Decision.FIRST_REGISTRATION_TIMEOUT : Decision.WAIT_FIRST_REGISTRATION;
        }
        if (missingSince < 0) missingSince = now;
        return now - missingSince >= MISSING_GRACE_MS
                ? Decision.REGISTRATION_LOST : Decision.WAIT_MISSING;
    }

    void published(long now) {
        publishedAt = now;
        missingSince = -1;
        acknowledged = false;
    }

    void clear() { publishedAt = missingSince = -1; acknowledged = false; }
}
