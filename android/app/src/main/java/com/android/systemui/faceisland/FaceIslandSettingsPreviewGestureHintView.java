package com.android.systemui.faceisland;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

/** 在挖孔附近绘制轻点或横滑的手势提示。 */
final class FaceIslandSettingsPreviewGestureHintView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean reduceMotion;
    private float x, y;
    private boolean showing, tap, swipe, superTarget, collapse;
    FaceIslandSettingsPreviewGestureHintView(Context context, boolean reduceMotion) { super(context); this.reduceMotion=reduceMotion; }
    void show(float x, float y, boolean tap, boolean swipe) {
        show(x, y, tap, swipe, false, false);
    }
    void show(float x, float y, boolean tap, boolean swipe, boolean superTarget, boolean collapse) {
        this.x = x;
        this.y = y;
        this.tap = tap;
        this.swipe = swipe;
        this.superTarget = superTarget;
        this.collapse = collapse;
        showing = true;
        invalidate();
    }
    boolean slidingAt(long now) { return swipe && (!tap || (!reduceMotion && (now / 2500L) % 2L == 1L)); }
    String labelAt(long now) {
        if (reduceMotion && tap && swipe) return collapse ? "点击超级岛重试或横滑收起" : "点击重试或左右滑动查看";
        if (slidingAt(now)) return collapse ? "左右滑动收起" : "左右滑动查看结果";
        return superTarget ? "点击超级岛重新识别" : "点击挖孔重新识别";
    }
    void hide() { showing=false; invalidate(); }
    @Override protected void onDraw(Canvas canvas) {
        if (!showing) return;
        float density=getResources().getDisplayMetrics().density;
        long now = SystemClock.uptimeMillis();
        boolean sliding = slidingAt(now);
        float wave=reduceMotion ? 0f : (float)Math.sin(now/300.0);
        float handX=x+(sliding ? wave*16*density : 0), handY=y+42*density+(sliding ? 0 : wave*4*density);
        paint.setColor(0x99ffffff); paint.setStrokeWidth(2*density);
        if (sliding) canvas.drawLine(x-18*density, y+20*density, x+18*density, y+20*density, paint);
        else canvas.drawCircle(x, y, (6+Math.abs(wave)*3)*density, paint);
        paint.setColor(Color.WHITE); paint.setTextAlign(Paint.Align.CENTER); paint.setTextSize(30*density);
        paint.setShadowLayer(3*density, 0, density, Color.BLACK);
        canvas.drawText("☝", handX, handY, paint);
        String text = labelAt(now);
        float textSize = 15f * getResources().getDisplayMetrics().scaledDensity;
        paint.setTextSize(textSize);
        float available = Math.max(1f, getWidth() - 22*density);
        String secondLine = null;
        int split = text.indexOf("或");
        if (paint.measureText(text) > available && split > 0) {
            secondLine = text.substring(split);
            text = text.substring(0, split);
        }
        float labelY = y+66*density;
        float textWidth = paint.measureText(text);
        if (secondLine != null) textWidth = Math.max(textWidth, paint.measureText(secondLine));
        float halfWidth = Math.min(getWidth()/2f - 2*density, textWidth/2f + 9*density);
        float center = Math.max(halfWidth + 2*density, Math.min(getWidth() - halfWidth - 2*density, x));
        float secondOffset = secondLine == null ? 0f : textSize + 4*density;
        paint.clearShadowLayer();
        paint.setColor(0xb9000000);
        canvas.drawRoundRect(center-halfWidth, labelY-textSize-5*density, center+halfWidth,
                labelY+secondOffset+6*density, 8*density, 8*density, paint);
        paint.setColor(Color.WHITE);
        canvas.drawText(text, center, labelY, paint);
        if (secondLine != null) canvas.drawText(secondLine, center, labelY + secondOffset, paint);
        if (!reduceMotion) postInvalidateDelayed(40);
    }
}
