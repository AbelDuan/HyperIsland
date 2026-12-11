package com.android.systemui.faceisland;

import android.animation.ValueAnimator;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** 管理锁屏左侧容器的临时宽度和运营商省略样式，仅供主线程调用。 */
public final class KeyguardLeftFrameLease {
    private static final String COMPACT_SEPARATOR = "\u2009|\u2009";
    private static final long ANIMATION_CHECK_MS = 1000L;
    private View frame;
    private ViewGroup carrier;
    private int textId;
    private int originalWidth;
    private int naturalWidth;
    private int lastWidth;
    private TextView separator;
    private CharSequence originalSeparator;
    private KeyguardSystemWidthAnimation widthAnimator;
    private int animationTarget;
    private boolean releasing;
    private boolean animationFrameReported;
    private long animationGeneration;
    private final List<TextState> texts = new ArrayList<>();

    private static final class TextState {
        final TextView view;
        final TextUtils.TruncateAt original;
        TextState(TextView view) {
            this.view = view;
            this.original = view.getEllipsize();
        }
    }

    /** 应用宽度上限；无法安全截断时返回 false。 */
    public boolean apply(View target, ViewGroup targetCarrier, int carrierTextId, int maxFrameWidth) {
        return apply(target, targetCarrier, carrierTextId, maxFrameWidth, false, null, null, null);
    }

    /** 可在超级岛重新展开时从当前宽度平滑收窄。 */
    boolean apply(View target, ViewGroup targetCarrier, int carrierTextId, int maxFrameWidth, boolean animate,
                  ClassLoader loader, Object hideEase, Object showEase) {
        if (target != frame || targetCarrier != carrier || (frame != null && textId != carrierTextId)) {
            restore();
        }
        if (target == null || carrierTextId <= 0 || maxFrameWidth <= 0) return false;
        try {
            ViewGroup.LayoutParams params = target.getLayoutParams();
            if (params == null || (frame == null && target.getWidth() <= 0)) return false;
            if (frame != null && params.width != lastWidth) {
                restore();
                return false;
            }
            int measured = frame == null ? target.getWidth() : naturalWidth;
            if (maxFrameWidth >= measured) {
                if (animate) releaseAnimated(loader, showEase); else restore();
                return true;
            }
            if (targetCarrier == null) return false;
            if (frame == null) {
                List<TextState> found = new ArrayList<>();
                collect(targetCarrier, carrierTextId, found);
                if (found.isEmpty()) return false;
                frame = target;
                carrier = targetCarrier;
                textId = carrierTextId;
                originalWidth = params.width;
                naturalWidth = measured;
                lastWidth = params.width;
                texts.addAll(found);
                for (TextState state : texts) {
                    if (state.view.getEllipsize() != TextUtils.TruncateAt.END) {
                        state.view.setEllipsize(TextUtils.TruncateAt.END);
                    }
                }
                compactSeparator(targetCarrier);
            }
            if (animate && ValueAnimator.areAnimatorsEnabled()) {
                Object ease = lastWidth >= 0 && maxFrameWidth > lastWidth ? showEase : hideEase;
                animateWidth(maxFrameWidth, false, loader, ease);
            }
            else { stopAnimation(); if (!writeWidth(maxFrameWidth)) return false; }
            return true;
        } catch (RuntimeException ignored) {
            restore();
            return false;
        }
    }

    /** 收回完成后平滑恢复自然宽度，再归还原始布局和文字属性。 */
    void releaseAnimated(ClassLoader loader, Object showEase) {
        if (frame == null) return;
        try {
            ViewGroup.LayoutParams params = frame.getLayoutParams();
            if (params == null || params.width != lastWidth || !ValueAnimator.areAnimatorsEnabled()) {
                restore();
                return;
            }
            animateWidth(naturalWidth, true, loader, showEase);
        } catch (RuntimeException ignored) { restore(); }
    }

    private void animateWidth(int target, boolean releaseAfter, ClassLoader loader, Object ease) {
        if (widthAnimator != null && animationTarget == target && releasing == releaseAfter) return;
        stopAnimation();
        View current = frame;
        if (current == null) return;
        int from = lastWidth >= 0 ? lastWidth : current.getWidth();
        if (from <= 0 || target <= 0) { restore(); return; }
        if (from == target) {
            if (releaseAfter) restore();
            else if (!writeWidth(target)) restore();
            return;
        }
        if (!writeWidth(from)) return;
        long generation = animationGeneration;
        KeyguardSystemWidthAnimation animator = KeyguardSystemWidthAnimation.create(loader, ease, from, target, value -> {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                updateAnimatedWidth(current, generation, from, target, releaseAfter, value);
            } else {
                current.post(() -> updateAnimatedWidth(current, generation, from, target, releaseAfter, value));
            }
        });
        animationTarget = target;
        releasing = releaseAfter;
        animationFrameReported = false;
        widthAnimator = animator;
        if (animator == null || !animator.start()) {
            FaceIslandRuntimeTrace.nativeFaceBridge("KEYGUARD_LEFT_ANIMATION", null, current, null,
                    "engine=unavailable target=" + target);
            stopAnimation();
            if (releaseAfter) restore(); else if (!writeWidth(target)) restore();
            return;
        }
        FaceIslandRuntimeTrace.nativeFaceBridge("KEYGUARD_LEFT_ANIMATION", null, current, null,
                "engine=folme from=" + from + " target=" + target + " release=" + releaseAfter);
        checkAnimation(current, generation, target, releaseAfter);
    }

    private void updateAnimatedWidth(View current, long generation, int from, int target,
                                     boolean releaseAfter, float value) {
        if (generation != animationGeneration || frame != current || widthAnimator == null) return;
        // 系统曲线可能越过目标；宽度始终限制在起点与终点之间。
        int width = Math.max(Math.min(from, target), Math.min(Math.max(from, target), Math.round(value)));
        if (!writeWidth(width)) { restore(); return; }
        if (!animationFrameReported) {
            animationFrameReported = true;
            FaceIslandRuntimeTrace.nativeFaceBridge("KEYGUARD_LEFT_ANIMATION_FRAME", null, current, null,
                    "width=" + width + " target=" + target);
        }
        if (Math.abs(value - target) < 0.01f) finishAnimation(generation, target, releaseAfter);
    }

    private void checkAnimation(View current, long generation, int target, boolean releaseAfter) {
        boolean posted = current.postDelayed(() -> {
            if (generation != animationGeneration || frame != current || widthAnimator == null) return;
            if (widthAnimator.isRunning()) checkAnimation(current, generation, target, releaseAfter);
            else finishAnimation(generation, target, releaseAfter);
        }, ANIMATION_CHECK_MS);
        if (!posted) finishAnimation(generation, target, releaseAfter);
    }

    private void finishAnimation(long generation, int target, boolean releaseAfter) {
        if (generation != animationGeneration || widthAnimator == null) return;
        if (!writeWidth(target)) { restore(); return; }
        KeyguardSystemWidthAnimation finished = widthAnimator;
        widthAnimator = null;
        finished.detach();
        if (releaseAfter) restore();
    }

    private boolean writeWidth(int width) {
        if (frame == null) return false;
        try {
            ViewGroup.LayoutParams params = frame.getLayoutParams();
            if (params == null || params.width != lastWidth) return false;
            if (params.width != width) {
                // 先记录写入值，异常时仍可按所有权规则回滚。
                lastWidth = width;
                params.width = width;
                frame.setLayoutParams(params);
            }
            return true;
        } catch (RuntimeException ignored) { return false; }
    }

    private void stopAnimation() {
        animationGeneration++;
        KeyguardSystemWidthAnimation old = widthAnimator;
        widthAnimator = null;
        if (old != null) old.cancel();
    }

    boolean isAnimating() { return widthAnimator != null; }
    long animationGeneration() { return animationGeneration; }

    private static void collect(View view, int id, List<TextState> found) {
        if (view instanceof TextView && view.getId() == id) found.add(new TextState((TextView) view));
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), id, found);
        }
    }

    private void compactSeparator(ViewGroup targetCarrier) {
        int id = targetCarrier.getResources().getIdentifier("keyguard_carrier_separator", "id", "com.android.systemui");
        View view = id == 0 ? null : targetCarrier.findViewById(id);
        if (!(view instanceof TextView) || view.getVisibility() != View.VISIBLE) return;
        TextView candidate = (TextView) view;
        CharSequence value = candidate.getText();
        if (value == null) return;
        String text = value.toString();
        int start = 0, end = text.length();
        while (start < end && isSpace(text.charAt(start))) start++;
        while (end > start && isSpace(text.charAt(end - 1))) end--;
        if (!"|".equals(text.substring(start, end)) || "|".equals(text)
                || COMPACT_SEPARATOR.equals(text)) return;
        separator = candidate;
        originalSeparator = value;
        candidate.setText(COMPACT_SEPARATOR);
    }

    private static boolean isSpace(char value) {
        return Character.isWhitespace(value) || Character.isSpaceChar(value);
    }

    /** 只有当前租用的运营商布局可以调整双卡宽度。 */
    boolean managesCarrier(Object value) { return carrier != null && carrier == value; }

    /** 只归还仍由本管理器持有的属性，并释放引用。 */
    public void restore() {
        stopAnimation();
        View oldFrame = frame;
        frame = null;
        carrier = null;
        textId = 0;
        if (oldFrame != null) {
            try {
                ViewGroup.LayoutParams params = oldFrame.getLayoutParams();
                if (params != null && params.width == lastWidth && params.width != originalWidth) {
                    params.width = originalWidth;
                    oldFrame.setLayoutParams(params);
                }
            } catch (RuntimeException ignored) { }
        }
        for (TextState state : texts) {
            try {
                if (state.view.getEllipsize() == TextUtils.TruncateAt.END
                        && state.original != TextUtils.TruncateAt.END) {
                    state.view.setEllipsize(state.original);
                }
            } catch (RuntimeException ignored) { }
        }
        texts.clear();
        if (separator != null) {
            try {
                CharSequence current = separator.getText();
                if (current != null && COMPACT_SEPARATOR.contentEquals(current)) separator.setText(originalSeparator);
            } catch (RuntimeException ignored) { }
        }
        separator = null;
        originalSeparator = null;
    }
}
