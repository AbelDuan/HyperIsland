package com.leon.superisland.module;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Arrays;

/** 在插件保存尺寸前同步调整胶囊外框和左右布局。 */
final class PluginIslandWidthCalculation {
    private static final String[] RESULT_GETTERS = {
            "getBigIslandViewWidth", "getBigIslandLeftWidth", "getBigIslandRightWidth",
            "getBigIslandX", "getBigIslandMarginWidth",
            "getBigIslandViewWidthHasSmallIsland", "getBigIslandLeftWidthHasSmallIsland",
            "getBigIslandRightWidthHasSmallIsland", "getBigIslandXHasSmallIsland"
    };

    private final Method screenWidth;
    private final Method smallIslandWidth;
    private final Method islandGap;
    private final Method rtl;
    private final Method[] resultGetters = new Method[RESULT_GETTERS.length];
    private final Constructor<?> resultConstructor;
    private final ThreadLocal<Integer> activePercent = new ThreadLocal<>();

    PluginIslandWidthCalculation(Class<?> params, Class<?> result) throws ReflectiveOperationException {
        screenWidth = getter(params, "getScreenWidth", int.class);
        smallIslandWidth = getter(params, "getSmallIslandViewWidth", int.class);
        islandGap = getter(params, "getSpace", int.class);
        rtl = getter(params, "isRtl", boolean.class);
        Class<?>[] resultTypes = new Class<?>[RESULT_GETTERS.length];
        Arrays.fill(resultTypes, int.class);
        resultConstructor = result.getConstructor(resultTypes);
        for (int index = 0; index < RESULT_GETTERS.length; index++) {
            resultGetters[index] = getter(result, RESULT_GETTERS[index], int.class);
        }
    }

    /** 只在当前条目的同步计算中读取比例，嵌套调用结束后恢复上一层。 */
    Integer setPercent(Integer next) {
        Integer previous = activePercent.get();
        if (next == null) activePercent.remove();
        else activePercent.set(next);
        return previous;
    }

    /** 保留系统中间占位，将总宽度的变化分配给左右两侧。 */
    Object resize(Object params, Object original) {
        Integer percent = activePercent.get();
        if (percent == null || percent == 100 || params == null || original == null) return original;
        try {
            int displayWidth = (int) screenWidth.invoke(params);
            boolean rightToLeft = (boolean) rtl.invoke(params);
            int smallWidth = (int) smallIslandWidth.invoke(params);
            long smallIslandSpace = smallWidth > 0
                    ? smallWidth + Math.max(0L, (int) islandGap.invoke(params)) : 0;
            Object[] values = new Object[resultGetters.length];
            for (int index = 0; index < resultGetters.length; index++) {
                values[index] = resultGetters[index].invoke(original);
            }
            // 构造参数先存单岛几何和中间占位，再存有小岛并排时的几何。
            boolean singleChanged = resizeBounds(values, 0, percent, displayWidth, rightToLeft, 0);
            boolean pairedChanged = resizeBounds(values, 5, percent, displayWidth, rightToLeft, smallIslandSpace);
            return singleChanged || pairedChanged ? resultConstructor.newInstance(values) : original;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return original;
        }
    }

    private static boolean resizeBounds(Object[] values, int start, int percent, int displayWidth,
            boolean rtl, long reservedSpace) {
        int width = (int) values[start];
        int leftWidth = (int) values[start + 1];
        int rightWidth = (int) values[start + 2];
        int x = (int) values[start + 3];
        long rightEdge = (long) x + width;
        if (width <= 0 || leftWidth < 0 || rightWidth < 0 || (long) leftWidth + rightWidth > width
                || x < 0 || rightEdge > displayWidth) return false;

        long availableLeft = x - (rtl ? reservedSpace : 0);
        long availableRight = displayWidth - rightEdge - (rtl ? 0 : reservedSpace);
        long maxWidth = width + 2 * Math.max(0L, Math.min(availableLeft, availableRight));
        int sideShrinkRoom = Math.max(0, Math.min(leftWidth, rightWidth) - 1);
        long minWidth = Math.max(1L, width - 2L * sideShrinkRoom);
        long requestedWidth = Math.round(width * (double) percent / 100.0);
        int targetWidth = (int) Math.max(minWidth, Math.min(maxWidth, requestedWidth));
        int change = targetWidth - width;
        if (change == 0) return false;

        int leftChange = change / 2;
        int rightChange = change - leftChange;
        values[start] = targetWidth;
        values[start + 1] = leftWidth + leftChange;
        values[start + 2] = rightWidth + rightChange;
        // 插件分区跟随排版方向，起点坐标始终从屏幕左边计量。
        values[start + 3] = x - (rtl ? rightChange : leftChange);
        return true;
    }

    private static Method getter(Class<?> owner, String name, Class<?> returnType)
            throws NoSuchMethodException {
        Method getter = owner.getMethod(name);
        if (getter.getReturnType() != returnType) throw new NoSuchMethodException(name);
        return getter;
    }
}
