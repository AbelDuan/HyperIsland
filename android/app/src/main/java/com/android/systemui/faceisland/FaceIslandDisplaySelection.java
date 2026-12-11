package com.android.systemui.faceisland;

/** 只记录本轮用户选择的画面，认证结果和退出时间由认证状态管理。 */
final class FaceIslandDisplaySelection {
    enum Choice { AUTO, MIDDLE, SUPER }
    private long cycle = -1;
    private boolean combinedMode, switching, superReady, superHidden;
    private Choice choice = Choice.AUTO;

    void begin(long nextCycle, boolean combinedMode) {
        cycle = nextCycle;
        this.combinedMode = combinedMode;
        automatic();
    }

    boolean selectMiddle(long expectedCycle) { return select(expectedCycle, Choice.MIDDLE); }
    boolean selectSuper(long expectedCycle) { return select(expectedCycle, Choice.SUPER); }

    private boolean select(long expectedCycle, Choice next) {
        if (!combinedMode || cycle < 0 || expectedCycle != cycle || switching || choice == next) return false;
        choice = next;
        switching = true;
        superReady = false;
        superHidden = false;
        return true;
    }

    /** 左右滑动仅切换超级岛显隐，认证状态和保留时间独立运行。 */
    boolean toggleSuperHidden(long expectedCycle) {
        return setSuperHidden(expectedCycle, !superHidden);
    }

    /** 自动收起与挖孔展开使用明确目标，重复通知不会反向切换画面。 */
    boolean setSuperHidden(long expectedCycle, boolean hidden) {
        if (cycle < 0 || cycle != expectedCycle || switching || middle()) return false;
        choice = Choice.SUPER;
        superHidden = hidden;
        return true;
    }

    /** 收起中段允许超级岛展开，窗口移除前仍阻止重复切换。 */
    boolean handoffSuper(long expectedCycle) {
        if (cycle != expectedCycle || !superIsland() || !switching || superReady) return false;
        superReady = true;
        return true;
    }

    boolean complete(long expectedCycle) {
        if (!combinedMode || cycle != expectedCycle || !switching) return false;
        switching = false;
        return true;
    }

    boolean middle() { return combinedMode && choice == Choice.MIDDLE; }
    boolean superIsland() { return cycle >= 0 && choice == Choice.SUPER; }
    boolean canShowSuper() { return superIsland() && (!switching || superReady); }
    boolean superHidden() { return superIsland() && superHidden; }
    boolean switching() { return switching; }

    /** 中岛结束或退锁时解除切换，保留本周期已隐藏的超级岛。 */
    void finishMiddle() { if (!superHidden()) automatic(); }

    void automatic() { choice = Choice.AUTO; switching = false; superReady = false; superHidden = false; }
    void end() { automatic(); combinedMode = false; cycle = -1; }
}
