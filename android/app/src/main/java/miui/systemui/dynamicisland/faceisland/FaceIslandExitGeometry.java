package miui.systemui.dynamicisland.faceisland;

/** 按原背景的右下边界语义计算实际绘制范围，避免把全宽容器当作胶囊。 */
public final class FaceIslandExitGeometry {
    private FaceIslandExitGeometry() { }

    /** 返回裁剪到容器内的左上右下坐标；边界无效时返回空数组。 */
    public static int[] drawableBounds(int left, int top, int right, int bottom,
            int stroke, int viewWidth, int viewHeight) {
        if (viewWidth <= 0 || viewHeight <= 0 || stroke < 0 || right <= left || bottom <= top) {
            return new int[0];
        }
        // 用 long 计算描边扩展，异常尺寸也不能产生整数溢出。
        int l = (int) Math.max(0L, (long) left - stroke);
        int t = (int) Math.max(0L, (long) top - stroke);
        int r = (int) Math.min((long) viewWidth, (long) right + stroke);
        int b = (int) Math.min((long) viewHeight, (long) bottom + stroke);
        return r > l && b > t ? new int[]{l, t, r, b} : new int[0];
    }
}
