package com.android.systemui.faceisland;

/** 复用素材脚本的三轴环面方程，提供无临时对象的正交投影。 */
public final class FaceIslandGeometry {
    public static final double SOURCE_CENTER = 93.0;
    public static final double SOURCE_RADIUS = 80.0;
    public static final double TRAIL_PHASE_OFFSET = 0.82;
    public static final double TRAIL_SAMPLE_PHASE_STEP = 0.040;
    private static final double ROLL_BASE = -Math.PI / 12.0;
    private static final double ROLL_SWING = Math.toRadians(25.0);

    private FaceIslandGeometry() {
    }

    /** 返回 ring_cycle.py 使用的横轴倾角。 */
    public static double pitchForPhase(double phase) {
        return 0.35 + 0.55 * Math.sin(phase + 0.3);
    }

    /** 返回 ring_cycle.py 使用的绕视线翻滚角。 */
    public static double rollForPhase(double phase) {
        return ROLL_BASE - ROLL_SWING * Math.sin(phase) + 0.4 * Math.sin(2.0 * phase);
    }

    /** 将横轴、纵轴、视线轴旋转合成为 3×3 矩阵，顺序与素材脚本一致。 */
    public static void setRotation(double yaw, double pitch, double roll, double[] matrix) {
        if (matrix == null || matrix.length < 9) {
            throw new IllegalArgumentException("旋转矩阵至少需要 9 个数值");
        }
        double cosYaw = Math.cos(yaw);
        double sinYaw = Math.sin(yaw);
        double cosPitch = Math.cos(pitch);
        double sinPitch = Math.sin(pitch);
        double cosRoll = Math.cos(roll);
        double sinRoll = Math.sin(roll);

        matrix[0] = cosRoll * cosYaw;
        matrix[1] = cosRoll * sinYaw * sinPitch - sinRoll * cosPitch;
        matrix[2] = cosRoll * sinYaw * cosPitch + sinRoll * sinPitch;
        matrix[3] = sinRoll * cosYaw;
        matrix[4] = sinRoll * sinYaw * sinPitch + cosRoll * cosPitch;
        matrix[5] = sinRoll * sinYaw * cosPitch - cosRoll * sinPitch;
        matrix[6] = -sinYaw;
        matrix[7] = cosYaw * sinPitch;
        matrix[8] = cosYaw * cosPitch;
    }

    /** 把三维点投影到素材坐标系，并将深度写入指定数组。 */
    public static void projectPoint(double x, double y, double z,
            double[] matrix, double[] output, int offset) {
        if (matrix == null || matrix.length < 9 || output == null
                || offset < 0 || offset + 2 >= output.length) {
            throw new IllegalArgumentException("投影矩阵或输出数组长度无效");
        }
        output[offset] = SOURCE_CENTER
                + matrix[0] * x + matrix[1] * y + matrix[2] * z;
        output[offset + 1] = SOURCE_CENTER
                + matrix[3] * x + matrix[4] * y + matrix[5] * z;
        output[offset + 2] = matrix[6] * x + matrix[7] * y + matrix[8] * z;
    }

    /** 计算圆环在屏幕横向的半径比例。 */
    public static double horizontalExtent(double yaw, double pitch, double roll) {
        double cosYaw = Math.cos(yaw);
        double sinYaw = Math.sin(yaw);
        double cosPitch = Math.cos(pitch);
        double sinPitch = Math.sin(pitch);
        double cosRoll = Math.cos(roll);
        double sinRoll = Math.sin(roll);
        double xx = cosRoll * cosYaw;
        double xy = cosRoll * sinYaw * sinPitch - sinRoll * cosPitch;
        return Math.sqrt(xx * xx + xy * xy);
    }

    /** 计算从实际投影点连续收束到正面圆后的水平半径比例。 */
    public static double blendedHorizontalExtent(double yaw, double pitch,
            double roll, double settle) {
        double cosYaw = Math.cos(yaw);
        double sinYaw = Math.sin(yaw);
        double cosPitch = Math.cos(pitch);
        double sinPitch = Math.sin(pitch);
        double cosRoll = Math.cos(roll);
        double sinRoll = Math.sin(roll);
        double weight = clamp01(settle);
        double horizontalX = (1.0 - weight) * cosRoll * cosYaw + weight;
        double horizontalY = (1.0 - weight)
                * (cosRoll * sinYaw * sinPitch - sinRoll * cosPitch);
        return Math.sqrt(horizontalX * horizontalX + horizontalY * horizontalY);
    }

    /** 将已投影点按相同圆周参数插值到正面圆，不改变切入点位。 */
    public static void blendProjectedPoint(double x, double y, double targetX,
            double targetY, double settle, double[] output, int offset) {
        if (output == null || offset < 0 || offset + 1 >= output.length) {
            throw new IllegalArgumentException("收束输出数组长度无效");
        }
        double weight = clamp01(settle);
        output[offset] = x + (targetX - x) * weight;
        output[offset + 1] = y + (targetY - y) * weight;
    }

    /** 计算指定相位投影的水平半径，供素材对照测试使用。 */
    public static double horizontalExtentForPhase(double phase) {
        return horizontalExtent(phase, pitchForPhase(phase), rollForPhase(phase));
    }

    /** 求连续描边的明暗渐变轴，正面或完全侧立时返回均匀亮度。 */
    public static boolean depthGradientAxis(double[] matrix, double settle, double pointScale, double[] output) {
        if (matrix == null || matrix.length < 9 || output == null || output.length < 2
                || !Double.isFinite(pointScale) || pointScale <= 0) {
            throw new IllegalArgumentException("渐变矩阵、缩放或输出数组无效");
        }
        output[0] = output[1] = 0;
        double front = 1.0 - clamp01(settle);
        double a = matrix[0] * front + 1.0 - front;
        double b = matrix[1] * front;
        double c = matrix[3] * front;
        double d = matrix[4] * front + 1.0 - front;
        double determinant = a * d - b * c;
        if (Math.abs(determinant) < 0.0001) return false;
        // 正交投影的深度与屏幕坐标成线性关系，解出每个像素对应的深度变化。
        double x = (matrix[6] * d - matrix[7] * c) * front / (determinant * pointScale);
        double y = (matrix[7] * a - matrix[6] * b) * front / (determinant * pointScale);
        double norm = x * x + y * y;
        if (norm < 0.000000000001) return false;
        output[0] = x * SOURCE_RADIUS / norm;
        output[1] = y * SOURCE_RADIUS / norm;
        return true;
    }

    /** 按 ring_glow.py 的深度关系返回归一化亮度。 */
    public static double depthBrightness(double depth) {
        double brightness = 0.80 + 0.20 * depth / SOURCE_RADIUS;
        return brightness < 0.0 ? 0.0 : brightness > 1.0 ? 1.0 : brightness;
    }

    private static double clamp01(double value) {
        return value < 0.0 ? 0.0 : value > 1.0 ? 1.0 : value;
    }
}
