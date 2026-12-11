package com.android.systemui.faceisland;

/** 将本地窗口的每个阶段绑定到锁屏周期、认证请求和独立动画代次。 */
final class FaceIslandVisualSession {
    enum Phase { IDLE, ENTRY, SCANNING, PAUSED, SUCCESS, FAILURE, EXIT, FINISHED, HIDDEN }

    /** 延迟任务只能使用创建时的不可变身份。 */
    static final class Ticket {
        final long cycle, request, generation;

        private Ticket(long cycle, long request, long generation) {
            this.cycle = cycle;
            this.request = request;
            this.generation = generation;
        }
    }

    private long cycle = -1, request = -1, generation;
    private Phase phase = Phase.IDLE;

    Ticket begin(long nextCycle, long nextRequest) {
        cycle = nextCycle;
        request = nextRequest;
        return advance(Phase.ENTRY);
    }

    Ticket advance(Phase nextPhase) {
        generation++;
        phase = nextPhase;
        return ticket();
    }

    Ticket ticket() { return new Ticket(cycle, request, generation); }
    Phase phase() { return phase; }
    boolean isFor(long expectedCycle, long expectedRequest) {
        return cycle == expectedCycle && request == expectedRequest && request >= 0;
    }

    boolean matches(Ticket ticket) {
        return ticket != null && isFor(ticket.cycle, ticket.request)
                && generation == ticket.generation;
    }

    void end() {
        generation++;
        cycle = request = -1;
        phase = Phase.IDLE;
    }
}
