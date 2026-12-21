package com.android.systemui.faceisland;

import android.content.Context;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.leon.superisland.module.RuntimeSettings;

/** 通过 Android View 的公开入口跨插件类加载器创建顶部内容。 */
public final class FaceIslandHostView extends FrameLayout {
    private static final int REAL_BIG = 0;
    private static final int FAKE_BIG = 1;
    private static final int REAL_SMALL = 2;
    private static final int FAKE_SMALL = 3;

    private final FaceIslandRenderOwner controller;
    private final long cycle;
    private final long generation;
    private final boolean debugPreview;
    private final boolean checkGlyphMode;
    private final long[] slotTokens = new long[4];
    private boolean hostActive = true;

    public FaceIslandHostView(Context context, FaceIslandRenderOwner controller, long cycle) {
        this(context, controller, cycle, false);
    }

    /** 创建调试预览树；调试树只展示图形，不响应认证点击。 */
    public FaceIslandHostView(Context context, FaceIslandRenderOwner controller, long cycle,
            boolean debugPreview) {
        super(context);
        this.controller = controller;
        this.cycle = cycle;
        this.generation = controller.newViewGeneration(cycle);
        this.debugPreview = debugPreview;
        this.checkGlyphMode = controller.isCheckGlyphMode();
        setLayoutParams(new ViewGroup.LayoutParams(1, 1));
        setContentDescription("解锁状态");
    }

    /** 插件反射调用；复用原版容器、留白和挖孔占位。 */
    public View createTopView(Context pluginContext, ViewGroup parent, boolean fake, boolean small) {
        if (!isHostCurrent()) return null;
        final long treeToken = replaceSlot(fake, small);
        if (small) {
            FrameLayout root = new FrameLayout(pluginContext);
            int smallId = resource(pluginContext, fake ? "fake_small_container" : "small_container", "id");
            if (smallId != 0) root.setId(smallId);
            root.addView(new FaceIslandRenderer(pluginContext, controller, this, 1,
                            fake, true, checkGlyphMode, cycle, generation, treeToken),
                    new FrameLayout.LayoutParams(dp(pluginContext, 32), dp(pluginContext, 34), Gravity.CENTER));
            root.setClipChildren(false);
            if (!debugPreview) {
                root.setOnClickListener(new OnClickListener() {
                    public void onClick(View view) { retrySlot(fake, small, treeToken); }
                });
                bindSuperSwipe(fake, small, treeToken, root);
            }
            if (parent != null) parent.addView(root, new ViewGroup.LayoutParams(-1, -1));
            return root;
        }
        int layoutId = resource(pluginContext, fake ? "fake_dynamic_big_island_template" : "dynamic_big_island_template_standard", "layout");
        if (layoutId == 0) throw new IllegalStateException("原版顶部标准模板资源未找到");
        View root = LayoutInflater.from(pluginContext).inflate(layoutId, parent, false);
        FrameLayout left = (FrameLayout) root.findViewById(resource(pluginContext, fake ? "fake_area_left" : "area_left", "id"));
        FrameLayout right = (FrameLayout) root.findViewById(resource(pluginContext, fake ? "fake_area_right" : "area_right", "id"));
        if (left == null || right == null) throw new IllegalStateException("原版左右区域未找到");
        // 以超级岛外缘为基准定位图标，避免宽度变化把图标推向区域中心。
        // 左侧放面部识别扫描/结果动画，右侧放锁头；识别成功后右侧锁梁打开。
        FaceIslandRenderer face = new FaceIslandRenderer(pluginContext, controller, this, 1,
                fake, false, checkGlyphMode, cycle, generation, treeToken);
        int edgeDistanceDp = Math.max(0, Math.min(16,
                8 - RuntimeSettings.iconEdgeOffsetDp()));
        int edgeDistancePx = dp(pluginContext, edgeDistanceDp);
        face.setTranslationX(edgeDistancePx - left.getPaddingLeft());
        left.addView(face,
                new FrameLayout.LayoutParams(dp(pluginContext, 32), dp(pluginContext, 34),
                        Gravity.START | Gravity.CENTER_VERTICAL));
        FaceIslandRenderer lock = new FaceIslandRenderer(pluginContext, controller, this, 0,
                        fake, false, checkGlyphMode, cycle, generation, treeToken);
        lock.setTranslationX(right.getPaddingRight() - edgeDistancePx);
        right.addView(lock,
                new FrameLayout.LayoutParams(dp(pluginContext, 32), dp(pluginContext, 34),
                        Gravity.END | Gravity.CENTER_VERTICAL));
        if (!debugPreview) {
            OnClickListener click = new OnClickListener() {
                public void onClick(View view) { retrySlot(fake, small, treeToken); }
            };
            root.setOnClickListener(click);
            left.setOnClickListener(click);
            right.setOnClickListener(click);
            bindSuperSwipe(fake, small, treeToken, root, left, right);
        }
        if (parent != null) parent.addView(root);
        return root;
    }

    /** 点击按本轮模式转交显示切换或系统重试，插件仍可复用此公开入口。 */
    public void retry() { if (!debugPreview && isHostCurrent()) controller.onSuperIslandClicked(cycle); }

    /** 配置重建或插件删除条目时通知长期控制器。 */
    public void onPluginRemoved(String reason) {
        boolean current = isHostCurrent();
        retire();
        if (current) controller.pluginRemoved(cycle);
    }

    /** 宿主主动移除或插件更换后，旧树不能继续绘制、点击和上报首帧。 */
    void retire() {
        hostActive = false;
        for (int i = 0; i < slotTokens.length; i++) replaceSlot(i);
    }

    /** 校验指定模板树仍是该 real/fake 与 big/small 槽位的当前树。 */
    boolean isRendererCurrent(boolean fake, boolean small, long expectedCycle,
            long expectedGeneration, long expectedToken, FaceIslandSnapshot snapshot) {
        if (!hostActive || expectedCycle != cycle || expectedGeneration != generation
                || slotTokens[slotIndex(fake, small)] != expectedToken
                || snapshot == null || snapshot.cycle != cycle
                || snapshot.viewGen != generation) {
            return false;
        }
        return controller.isCurrent(cycle);
    }

    private boolean isHostCurrent() {
        if (!hostActive || !controller.isCurrent(cycle)) return false;
        FaceIslandSnapshot snapshot = controller.snapshot();
        return snapshot.cycle == cycle && snapshot.viewGen == generation;
    }

    private long replaceSlot(boolean fake, boolean small) {
        int slot = slotIndex(fake, small);
        replaceSlot(slot);
        return slotTokens[slot];
    }

    private void replaceSlot(int slot) {
        long token = slotTokens[slot];
        slotTokens[slot] = token == Long.MAX_VALUE ? 1L : token + 1L;
        if (slotTokens[slot] == 0L) slotTokens[slot] = 1L;
    }

    private void retrySlot(boolean fake, boolean small, long token) {
        FaceIslandSnapshot snapshot = controller.snapshot();
        if (isRendererCurrent(fake, small, cycle, generation, token, snapshot)) retry();
    }

    private void bindSuperSwipe(boolean fake, boolean small, long token, View... targets) {
        FaceIslandSuperTouch touch = new FaceIslandSuperTouch(targets[0],
                () -> isRendererCurrent(fake, small, cycle, generation, token, controller.snapshot())
                        && controller.canSwipeSuper(cycle),
                () -> controller.onSuperIslandSwipe(cycle));
        for (View target : targets) target.setOnTouchListener(touch);
    }

    private static int slotIndex(boolean fake, boolean small) {
        if (small) return fake ? FAKE_SMALL : REAL_SMALL;
        return fake ? FAKE_BIG : REAL_BIG;
    }

    private static int resource(Context context, String name, String kind) {
        int id = context.getResources().getIdentifier(name, kind, context.getPackageName());
        if (id == 0) id = context.getResources().getIdentifier(name, kind, "miui.systemui.plugin");
        if (id == 0) id = context.getResources().getIdentifier(name, kind, "miui.systemui.dynamicisland");
        return id;
    }
    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
