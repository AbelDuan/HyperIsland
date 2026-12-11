package com.android.systemui.faceisland;

import android.graphics.Matrix;
import android.graphics.Path;

/** 将同一个圆投影成中岛拖影的各道轮廓，描边宽度以位图像素为准。 */
final class FaceIslandTrailProjection {
    private final Path circle = new Path();
    private final Matrix transform = new Matrix();
    private final float[] values = {0, 0, 0, 0, 0, 0, 0, 0, 1};

    FaceIslandTrailProjection() {
        circle.addCircle(0, 0, 1, Path.Direction.CW);
    }

    /** 在二维投影与正面圆之间插值，与主体收束时的逐点插值共用姿态。 */
    void project(Path out, double[] rotation, double radius, float settle) {
        double projected = radius * (1.0 - settle);
        double front = radius * settle;
        values[0] = (float) (projected * rotation[0] + front);
        values[1] = (float) (projected * rotation[1]);
        values[3] = (float) (projected * rotation[3]);
        values[4] = (float) (projected * rotation[4] + front);
        transform.setValues(values);
        // 变换路径再描边，侧立时轮廓变窄，拖影的线宽仍与正面一致。
        circle.transform(transform, out);
    }
}
