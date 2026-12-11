package com.android.systemui.faceisland;

import android.graphics.Canvas;

/** 按给定半径绘制共用的人脸及扫描环，每个视图单独持有拖影缓存。 */
final class FaceIslandFacePainter {
    private final float glyphRadius;
    private final FaceIslandRingPainter ringPainter;
    private final FaceIslandArtwork artwork = FaceIslandArtwork.getInstance();

    FaceIslandFacePainter(float glyphRadius) {
        this(glyphRadius, 1.0f, false);
    }

    FaceIslandFacePainter(float glyphRadius, float glowStrength, boolean continuousShading) {
        this(glyphRadius, glowStrength, glowStrength, continuousShading);
    }

    FaceIslandFacePainter(float glyphRadius, float glowStrength, float historyOpacity, boolean continuousShading) {
        this.glyphRadius = glyphRadius;
        ringPainter = new FaceIslandRingPainter(glyphRadius, glowStrength, historyOpacity, continuousShading);
    }

    /** 画布原点由调用方放在人脸中心，图案透明度由同一动画帧提供。 */
    void draw(Canvas canvas, FaceIslandMotion.Frame frame, boolean checkGlyphMode) {
        ringPainter.draw(canvas, frame, (float) frame.ringAlpha,
                (float) frame.trailAlpha, (float) frame.projectionSettle);
        canvas.save();
        float scale = glyphRadius / FaceIslandArtwork.SOURCE_RADIUS;
        canvas.scale(scale, scale);
        canvas.translate(-FaceIslandArtwork.SOURCE_CENTER, -FaceIslandArtwork.SOURCE_CENTER);
        artwork.drawReference(canvas, (float) frame.referenceAlpha);
        artwork.drawSuccessOuterRing(canvas, (float) frame.artworkRingAlpha);
        artwork.drawSuccessFeatures(canvas, (float) frame.faceAlpha, checkGlyphMode);
        canvas.restore();
    }

    /** 窗口脱离时释放扫描缓存，之后绘制时可重新创建。 */
    void release() {
        ringPainter.release();
    }
}
