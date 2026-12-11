package com.android.systemui.faceisland;

import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

/** 只在模块锁屏岛显示期间，协调系统左侧容器的避让和宽度。 */
public final class FaceIslandKeyguardStatusBar {
    private static final KeyguardLeftFrameLease LEASE = new KeyguardLeftFrameLease();
    private static final ThreadLocal<Scope> SCOPE = new ThreadLocal<>();
    private static WeakReference<Object> observedOwner = new WeakReference<>(null);
    private static boolean installed;
    private static boolean displayPrepared;
    private static long lastRetryMs;
    private static long lastDisplayAttemptMs;
    private static int lastLoggedWidth = -1;
    private static String lastState = "";
    private static Rect nativeHideRect;

    private FaceIslandKeyguardStatusBar() { }

    private static final class Scope {
        final Scope previous;
        final Object owner;
        boolean keepVisible, hiddenIsland;
        Scope(Scope previous, Object owner) { this.previous = previous; this.owner = owner; }
    }

    /** 只有全部必要挂接成功后才启用避让调整。 */
    public static void setInstalled(boolean value) { installed = value; if (!value) nativeHideRect = null; }

    /** 记录系统创建的锁屏状态栏实例，不改变系统布局。 */
    public static void observe(Object owner) {
        if (installed && owner instanceof View) {
            if (observedOwner.get() != owner) { nativeHideRect = null; displayPrepared = false; lastDisplayAttemptMs = 0; }
            observedOwner = new WeakReference<>(owner);
        }
    }

    /** 进入系统岛尺寸或布局回调，系统方法本身仍正常执行。 */
    public static Object enterListener(Object listener, Object suppliedRect, Object changedView) {
        Object owner = FaceIslandReflect.optionalField(listener, "this$0");
        if (changedView != null && changedView != FaceIslandReflect.optionalField(owner, "mLeftFrame")) {
            return null;
        }
        return enter(owner, suppliedRect);
    }

    /** 用收回动画的实际屏幕边界同步左侧可用宽度。 */
    public static void onNativeHideFrame(int[] bounds) {
        if (!installed || Looper.myLooper() != Looper.getMainLooper()) return;
        FaceIslandController controller = FaceIslandController.get();
        if (!controller.isHidingLockscreenIsland() || !controller.ownsDisplayedLockscreenIsland()) {
            nativeHideRect = null;
            return;
        }
        Object owner = observedOwner.get();
        View frame = view(FaceIslandReflect.optionalField(owner, "mLeftFrame"));
        if (!(owner instanceof View) || !((View) owner).isShown() || frame == null
                || bounds == null || bounds.length != 4 || bounds[0] >= bounds[2] || bounds[1] >= bounds[3]) {
            nativeHideRect = null;
            return;
        }
        try {
            if (isRtl(owner)) { nativeHideRect = null; return; }
            int[] screen = new int[2];
            int[] window = new int[2];
            frame.getLocationOnScreen(screen);
            frame.getLocationInWindow(window);
            long offsetX = (long) screen[0] - window[0];
            long offsetY = (long) screen[1] - window[1];
            long left = bounds[0] - offsetX, right = bounds[2] - offsetX;
            long top = bounds[1] - offsetY, bottom = bounds[3] - offsetY;
            if (left < 0 || right > Integer.MAX_VALUE || top < Integer.MIN_VALUE
                    || top > Integer.MAX_VALUE || bottom < Integer.MIN_VALUE || bottom > Integer.MAX_VALUE) {
                nativeHideRect = null;
                return;
            }
            boolean firstFrame = nativeHideRect == null;
            nativeHideRect = new Rect((int) left, (int) top, (int) right, (int) bottom);
            if (firstFrame) {
                FaceIslandRuntimeTrace.nativeFaceBridge("KEYGUARD_NATIVE_HIDE_SYNC", null, frame, null,
                        "island=" + left + "," + top + ".." + right + "," + bottom);
            }
            Object token = enter(owner, nativeHideRect);
            try { /* 只应用宽度，不重复触发系统监听器。 */ }
            finally { leave(token); }
        } catch (Exception ignored) {
            nativeHideRect = null;
        }
    }

    /** 时钟切换先交给系统，等待目标视图与布局确定后再重新执行避让。 */
    public static void afterClock(Object owner) {
        if (!(owner instanceof View) || !installed) return;
        WeakReference<Object> reference = new WeakReference<>(owner);
        ((View) owner).post(() -> {
            Object current = reference.get();
            if (current != null && observedOwner.get() == current) {
                lastRetryMs = 0;
                refresh();
            }
        });
    }

    private static Object enter(Object owner, Object suppliedRect) {
        if (!installed || Looper.myLooper() != Looper.getMainLooper()) return null;
        Scope scope = new Scope(SCOPE.get(), owner);
        SCOPE.set(scope);
        try {
            observe(owner);
            boolean displayed = FaceIslandController.get().ownsDisplayedLockscreenIsland();
            boolean hiding = displayed && FaceIslandController.get().isHidingLockscreenIsland();
            if (!hiding) nativeHideRect = null;
            boolean hidden = !displayed && FaceIslandController.get().ownsHiddenLockscreenIsland();
            if (!(owner instanceof View) || !((View) owner).isShown() || (!displayed && !hidden)) {
                restore();
                return scope;
            }
            View side = view(FaceIslandReflect.optionalField(owner, "mKeyguardLeftSide"));
            View frame = view(FaceIslandReflect.optionalField(owner, "mLeftFrame"));
            Object carrierValue = FaceIslandReflect.optionalField(owner, "mCarrierTextLayout");
            ViewGroup carrier = carrierValue instanceof ViewGroup ? (ViewGroup) carrierValue : null;
            if (side == null || (side.getVisibility() != View.VISIBLE && !canRestoreSide(owner, side)) || frame == null
                    || !frame.isAttachedToWindow() || frame.getWidth() <= 0) {
                restore();
                return scope;
            }
            if (hidden) {
                restoreAfterHide();
                scope.hiddenIsland = true;
                scope.keepVisible = true;
                return scope;
            }
            boolean nativeFrame = hiding && nativeHideRect != null;
            Rect rect = nativeFrame ? new Rect(nativeHideRect)
                    : suppliedRect instanceof Rect ? new Rect((Rect) suppliedRect) : islandRect(owner);
            if (rect == null || rect.isEmpty()) { restore(); return scope; }
            int available = availableWidth(owner, frame, rect, nativeFrame);
            int textId = frame.getResources().getIdentifier("carrier_text", "id", "com.android.systemui");
            if (available <= 0 || textId == 0 || !fitsVisibleContent(owner, carrier, textId, available)) {
                restore();
                return scope;
            }
            scope.keepVisible = LEASE.apply(frame, carrier, textId, available,
                    FaceIslandController.get().isReopeningLockscreenIsland(), owner.getClass().getClassLoader(),
                    FaceIslandReflect.optionalField(owner, "hideStyle"), FaceIslandReflect.optionalField(owner, "showStyle"));
            if (!scope.keepVisible) restore();
            else if (!nativeFrame && lastLoggedWidth != available) {
                lastLoggedWidth = available;
                FaceIslandRuntimeTrace.nativeFaceBridge("KEYGUARD_LEFT_WIDTH", null, frame, null,
                        "available=" + available + " island=" + rect.left + ".." + rect.right);
            }
        } catch (Throwable error) {
            FaceIslandErrorLog.error("锁屏左侧宽度处理失败", error);
            restore();
        }
        return scope;
    }

    /** 只改写当前受控回调内的隐藏决定，不影响其他系统调用。 */
    public static boolean keepVisible(Object owner) {
        Scope scope = SCOPE.get();
        return installed && scope != null && scope.owner == owner && scope.keepVisible
                && (scope.hiddenIsland ? FaceIslandController.get().ownsHiddenLockscreenIsland()
                        : FaceIslandController.get().ownsDisplayedLockscreenIsland());
    }

    /** 只调整正在租用的锁屏双卡布局，其他运营商组件沿用系统原值。 */
    public static int adjustCarrierMaxWidth(Object carrier, Object target, int original) {
        if (!installed || !LEASE.managesCarrier(carrier)) return original;
        boolean displayed = FaceIslandController.get().ownsDisplayedLockscreenIsland();
        boolean hiddenAnimation = LEASE.isAnimating() && FaceIslandController.get().ownsHiddenLockscreenIsland();
        if (!displayed && !hiddenAnimation) return original;
        return KeyguardCarrierWidthAdjuster.adjust(carrier, target, original);
    }

    /** 动画中及时应用系统测量结果，避免系统延迟任务使文字最后一帧才跳变。 */
    public static void updateAnimatedCarrierWidth(Object carrier, Object target, int width) {
        if (!installed || !LEASE.managesCarrier(carrier) || !LEASE.isAnimating()
                || !(target instanceof View) || width < 0) return;
        long generation = LEASE.animationGeneration();
        try {
            ((View) target).post(() -> {
                if (!installed || !LEASE.managesCarrier(carrier) || !LEASE.isAnimating()
                        || generation != LEASE.animationGeneration()) return;
                if (!FaceIslandController.get().ownsDisplayedLockscreenIsland()
                        && !FaceIslandController.get().ownsHiddenLockscreenIsland()) return;
                try {
                    Object current = FaceIslandReflect.call(target, "getMaxWidth");
                    if (!(current instanceof Number) || ((Number) current).intValue() != width) {
                        FaceIslandReflect.call(target, "setMaxWidth", width);
                    }
                } catch (Exception error) { FaceIslandErrorLog.error("锁屏左侧状态同步失败", error); }
            });
        } catch (RuntimeException ignored) { }
    }

    /** 退出嵌套回调，避免影响后续系统事件。 */
    public static void leave(Object token) {
        if (!(token instanceof Scope)) return;
        Scope scope = (Scope) token;
        if (SCOPE.get() == scope) {
            if (scope.previous == null) SCOPE.remove(); else SCOPE.set(scope.previous);
        }
    }

    /** 归还本模块仍拥有的宽度和文字属性。 */
    public static void restore() {
        nativeHideRect = null;
        LEASE.restore();
        if (lastLoggedWidth >= 0) {
            lastLoggedWidth = -1;
            FaceIslandRuntimeTrace.nativeFaceBridge("KEYGUARD_LEFT_RESTORE", null, null, null, "");
        }
    }

    private static void restoreAfterHide() {
        Object owner = observedOwner.get();
        LEASE.releaseAnimated(owner == null ? null : owner.getClass().getClassLoader(),
                FaceIslandReflect.optionalField(owner, "showStyle"));
        if (lastLoggedWidth >= 0) {
            lastLoggedWidth = -1;
            FaceIslandRuntimeTrace.nativeFaceBridge("KEYGUARD_LEFT_RESTORE", null, null, null, "");
        }
    }

    /** 岛刚完成绑定时补一次系统原生避让，之后由系统布局回调驱动。 */
    static void refresh() {
        if (!installed || Looper.myLooper() != Looper.getMainLooper()) return;
        boolean owned = FaceIslandController.get().ownsDisplayedLockscreenIsland();
        if (!owned || !FaceIslandController.get().isHidingLockscreenIsland()) nativeHideRect = null;
        boolean hidden = !owned && FaceIslandController.get().ownsHiddenLockscreenIsland();
        Object owner = observedOwner.get();
        View side = view(FaceIslandReflect.optionalField(owner, "mKeyguardLeftSide"));
        View frame = view(FaceIslandReflect.optionalField(owner, "mLeftFrame"));
        traceState("owned=" + owned + " hidden=" + hidden + " owner=" + (owner != null) + " side=" + state(side) + " frame=" + state(frame)
                + " disable2=" + FaceIslandReflect.number(FaceIslandReflect.optionalField(owner, "mDisable2"), -1)
                + " toLock=" + FaceIslandReflect.optionalField(owner, "mToLockScreen"));
        if (!owned) { displayPrepared = false; lastDisplayAttemptMs = 0; }
        if (!owned && !hidden) { restore(); return; }
        if (hidden) restoreAfterHide();
        if (!(owner instanceof View) || !((View) owner).isShown() || side == null || frame == null) {
            nativeHideRect = null;
            return;
        }
        boolean restoreSide = canRestoreSide(owner, side);
        if (side.getVisibility() != View.VISIBLE && !restoreSide) return;
        boolean prepareDisplay = owned && !displayPrepared;
        if (!restoreSide && !prepareDisplay && frame.getVisibility() == View.VISIBLE && frame.getAlpha() > 0.01f) return;
        long now = SystemClock.uptimeMillis();
        if (prepareDisplay) {
            if (lastDisplayAttemptMs != 0 && now - lastDisplayAttemptMs < 200) return;
            lastDisplayAttemptMs = now;
        } else if (now - lastRetryMs < 500) return;
        lastRetryMs = now;
        try {
            Rect rect = islandRect(owner);
            Object listener = FaceIslandReflect.optionalField(owner, "mIslandListener");
            if (rect != null && !rect.isEmpty() && listener != null) {
                Object token = enter(owner, rect);
                try {
                    if (token instanceof Scope && ((Scope) token).keepVisible) {
                        FaceIslandReflect.call(listener, "onIslandSizeChanged", rect, Boolean.FALSE);
                        if (restoreSide) FaceIslandReflect.call(owner, "animateKeyguardLeftSideContainer", Boolean.TRUE);
                        if (owned) displayPrepared = true;
                    }
                } finally { leave(token); }
            }
        } catch (Exception error) { FaceIslandErrorLog.error("锁屏左侧状态同步失败", error); }
    }

    private static boolean canRestoreSide(Object owner, View side) {
        Object disabled = FaceIslandReflect.optionalField(owner, "mDisable2");
        return side != null && side.getVisibility() == View.INVISIBLE
                && Boolean.TRUE.equals(FaceIslandReflect.optionalField(owner, "mToLockScreen"))
                && disabled instanceof Number && ((((Number) disabled).intValue() & 2) == 0)
                && FaceIslandController.get().canRestoreKeyguardLeftSide();
    }

    private static int availableWidth(Object owner, View frame, Rect rect, boolean actualBounds) throws Exception {
        ViewParent parent = frame.getParent();
        if (!(parent instanceof View)) return -1;
        int parentWidth = ((View) parent).getWidth();
        if (parentWidth <= 0) return -1;
        int[] location = new int[2];
        ClassLoader loader = owner.getClass().getClassLoader();
        Class<?> geometry = Class.forName("com.android.systemui.controlcenter.shade.CombinedHeaderController$Companion", false, loader);
        Method locate = geometry.getDeclaredMethod("getLocationInWindowWithoutTransform", View.class, int[].class);
        locate.setAccessible(true);
        locate.invoke(null, frame, location);
        if (location[0] < 0 || location[1] < 0) return -1;
        Object dependency = FaceIslandReflect.field(owner, "mDep");
        Object island = FaceIslandReflect.field(dependency, "islandController");
        boolean translates = Boolean.TRUE.equals(FaceIslandReflect.call(island, "supportIslandTranslation", Integer.valueOf(1)));
        int translation = !actualBounds && translates ? ((Number) FaceIslandReflect.call(island, "getTranslationX")).intValue() : 0;
        int paddingId = frame.getResources().getIdentifier("status_bar_island_padding", "dimen", "com.android.systemui");
        if (paddingId == 0) return -1;
        int padding = frame.getResources().getDimensionPixelSize(paddingId);
        boolean rtl = isRtl(owner);
        long referenceLeft = rtl ? (long) location[0] + frame.getWidth() - parentWidth : location[0];
        if (referenceLeft < 0 || referenceLeft > Integer.MAX_VALUE) return -1;
        return KeyguardIslandWidthPolicy.availableWidth((int) referenceLeft, parentWidth,
                rect.left, rect.right, padding, translation, rtl);
    }

    private static boolean isRtl(Object owner) throws Exception {
        Class<?> deviceConfig = Class.forName("com.miui.utils.DeviceConfig", false, owner.getClass().getClassLoader());
        Method isRtl = deviceConfig.getDeclaredMethod("isRTL");
        isRtl.setAccessible(true);
        return Boolean.TRUE.equals(isRtl.invoke(null));
    }

    private static Rect islandRect(Object owner) throws Exception {
        Object dependency = FaceIslandReflect.field(owner, "mDep");
        Object island = FaceIslandReflect.field(dependency, "islandController");
        Object handler = FaceIslandReflect.field(island, "islandStateHandler");
        Object value = FaceIslandReflect.field(handler, "islandRect");
        return value instanceof Rect ? new Rect((Rect) value) : null;
    }

    private static boolean fitsVisibleContent(Object owner, ViewGroup carrier, int textId, int available) {
        int minimum = 0;
        View alarm = view(FaceIslandReflect.optionalField(owner, "mAlarmLayout"));
        View clock = view(FaceIslandReflect.optionalField(owner, "mKeyguardClock"));
        for (View view : new View[]{alarm, clock}) {
            if (view != null && view.getVisibility() == View.VISIBLE) {
                int width = Math.max(view.getWidth(), view.getMeasuredWidth());
                if (width <= 0) return false;
                minimum = Math.max(minimum, width + margins(view));
            }
        }
        if (carrier != null && carrier.getVisibility() == View.VISIBLE) {
            int[] text = new int[2];
            collectMinimum(carrier, textId, text);
            if (text[0] == 0) return false;
            int separatorId = carrier.getResources().getIdentifier("keyguard_carrier_separator", "id", "com.android.systemui");
            View separator = separatorId == 0 ? null : carrier.findViewById(separatorId);
            int separatorWidth = separator != null && separator.getVisibility() == View.VISIBLE
                    ? Math.max(separator.getWidth(), separator.getMeasuredWidth()) + margins(separator) : 0;
            int reserve = Math.round(carrier.getResources().getDisplayMetrics().density * 6) * text[0];
            minimum = Math.max(minimum, text[1] + separatorWidth + reserve + margins(carrier)
                    + carrier.getPaddingLeft() + carrier.getPaddingRight());
        }
        return minimum > 0 && available >= minimum;
    }

    private static void collectMinimum(View view, int id, int[] result) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view instanceof TextView && view.getId() == id) {
            TextView text = (TextView) view;
            result[0]++;
            result[1] += (int) Math.ceil(text.getPaint().measureText("…")) + margins(text);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collectMinimum(group.getChildAt(i), id, result);
        }
    }

    private static int margins(View view) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (!(params instanceof ViewGroup.MarginLayoutParams)) return 0;
        ViewGroup.MarginLayoutParams margin = (ViewGroup.MarginLayoutParams) params;
        return Math.max(0, margin.leftMargin) + Math.max(0, margin.rightMargin);
    }

    private static View view(Object value) { return value instanceof View ? (View) value : null; }

    private static String state(View view) {
        return view == null ? "missing" : view.getVisibility() + "/" + (view.getAlpha() > 0.01f);
    }

    private static void traceState(String state) {
        if (state.equals(lastState)) return;
        lastState = state;
        FaceIslandRuntimeTrace.nativeFaceBridge("KEYGUARD_LEFT_STATE", null, null, null, state);
    }
}
