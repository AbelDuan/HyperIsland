package com.leon.superisland.module;

import android.graphics.Rect;
import android.view.View;
import com.android.systemui.faceisland.FaceIslandKeyguardStatusBar;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/** 按已核实签名挂接锁屏左侧避让，目标缺失时保留系统原行为。 */
final class KeyguardStatusBarHookRegistrar {
    private static volatile boolean ready;
    private KeyguardStatusBarHookRegistrar() { }

    static void register(XposedModule module, ClassLoader loader) {
        try {
            Class<?> owner = Class.forName("com.android.systemui.statusbar.phone.MiuiKeyguardStatusBarView", false, loader);
            Class<?> layoutListener = Class.forName("com.android.systemui.statusbar.phone.MiuiKeyguardStatusBarView$1", false, loader);
            Class<?> islandListener = Class.forName("com.android.systemui.statusbar.phone.MiuiKeyguardStatusBarView$2", false, loader);
            for (String name : new String[]{"mLeftFrame", "mCarrierTextLayout", "mKeyguardLeftSide", "mDep", "mIslandListener", "mDisable2", "mToLockScreen"}) {
                Field field = owner.getDeclaredField(name);
                field.setAccessible(true);
            }
            if (layoutListener.getDeclaredField("this$0").getType() != owner
                    || islandListener.getDeclaredField("this$0").getType() != owner) {
                throw new NoSuchFieldException("锁屏避让监听器不匹配");
            }
            Method update = owner.getDeclaredMethod("updateLeftFrame", boolean.class, boolean.class);
            Method clock = owner.getDeclaredMethod("setKeyguardStatusBarClock", boolean.class);
            Method inflate = owner.getDeclaredMethod("onFinishInflate");
            Method restoreSide = owner.getDeclaredMethod("animateKeyguardLeftSideContainer", boolean.class);
            Method layout = layoutListener.getDeclaredMethod("onLayoutChange", View.class,
                    int.class, int.class, int.class, int.class, int.class, int.class, int.class, int.class);
            Method island = islandListener.getDeclaredMethod("onIslandSizeChanged", Rect.class, boolean.class);
            for (Method method : new Method[]{update, clock, inflate, restoreSide, layout, island}) method.setAccessible(true);

            module.hook(update).setId("systemui.keyguard-left-decision").intercept(chain -> {
                if (ready && Boolean.FALSE.equals(chain.getArg(0))
                        && FaceIslandKeyguardStatusBar.keepVisible(chain.getThisObject())) {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    args[0] = Boolean.TRUE;
                    return chain.proceed(args);
                }
                return chain.proceed();
            });
            module.hook(layout).setId("systemui.keyguard-left-layout").intercept(chain ->
                    scopedListener(chain, null, chain.getArg(0)));
            module.hook(island).setId("systemui.keyguard-left-island-size").intercept(chain ->
                    scopedListener(chain, chain.getArg(0), null));
            module.hook(clock).setId("systemui.keyguard-left-clock").intercept(chain -> {
                Object result = chain.proceed();
                if (ready && Boolean.FALSE.equals(chain.getArg(0))) {
                    FaceIslandKeyguardStatusBar.afterClock(chain.getThisObject());
                }
                return result;
            });
            module.hook(inflate).setId("systemui.keyguard-left-inflate").intercept(chain -> {
                Object result = chain.proceed();
                if (ready) FaceIslandKeyguardStatusBar.observe(chain.getThisObject());
                return result;
            });
            ready = true;
            FaceIslandKeyguardStatusBar.setInstalled(true);
            RuntimeSettings.persistInfo("SuperIsland", "锁屏左侧避让挂接已注册");
            registerCarrierWidth(module, loader);
        } catch (Throwable error) {
            ready = false;
            FaceIslandKeyguardStatusBar.setInstalled(false);
            RuntimeSettings.persistError("SuperIsland", "锁屏左侧避让目标不兼容，已保留系统原行为", error);
        }
    }

    private static void registerCarrierWidth(XposedModule module, ClassLoader loader) {
        try {
            Class<?> layout = Class.forName("com.android.systemui.controlcenter.shade.MiuiCarrierTextLayout", false, loader);
            Class<?> carrier = Class.forName("com.android.systemui.controlcenter.shade.ControlCenterCarrierText", false, loader);
            Method width = layout.getDeclaredMethod("setCarrierMaxWidth", carrier, int.class);
            width.setAccessible(true);
            module.hook(width).setId("systemui.keyguard-carrier-width").intercept(chain -> {
                Object value = chain.getArg(1);
                if (!ready || !(value instanceof Number)) return chain.proceed();
                int original = ((Number) value).intValue();
                int adjusted = FaceIslandKeyguardStatusBar.adjustCarrierMaxWidth(chain.getThisObject(), chain.getArg(0), original);
                Object result;
                if (adjusted == original) result = chain.proceed();
                else {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    args[1] = adjusted;
                    result = chain.proceed(args);
                }
                FaceIslandKeyguardStatusBar.updateAnimatedCarrierWidth(chain.getThisObject(), chain.getArg(0), adjusted);
                return result;
            });
        } catch (Throwable error) {
            RuntimeSettings.persistError("SuperIsland", "双卡宽度目标不兼容，已保留系统分配", error);
        }
    }

    private static Object scopedListener(XposedInterface.Chain chain, Object rect, Object changedView) throws Throwable {
        if (!ready) return chain.proceed();
        Object token = FaceIslandKeyguardStatusBar.enterListener(chain.getThisObject(), rect, changedView);
        try { return chain.proceed(); }
        finally { FaceIslandKeyguardStatusBar.leave(token); }
    }
}
