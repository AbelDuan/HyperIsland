package com.android.systemui.faceisland;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/** 在双卡锁屏布局中优先保留第一张卡的运营商名称。 */
final class KeyguardCarrierWidthAdjuster {
    private KeyguardCarrierWidthAdjuster() { }

    /** 返回当前卡槽的宽度上限；无法确认系统布局时保留原值。 */
    static int adjust(Object layout, Object target, int original) {
        try {
            Object left = FaceIslandReflect.field(layout, "leftCarrierTextView");
            Object right = FaceIslandReflect.field(layout, "rightCarrierTextView");
            Object dividerValue = FaceIslandReflect.field(layout, "carrierSeparatorText");
            if (!(left instanceof View) || !(right instanceof View) || !(dividerValue instanceof View)
                    || (target != left && target != right)) return original;
            View divider = (View) dividerValue;
            if (divider.getVisibility() != View.VISIBLE || divider.getMeasuredWidth() <= 0
                    || !Boolean.TRUE.equals(FaceIslandReflect.call(left, "shouldShow"))
                    || !Boolean.TRUE.equals(FaceIslandReflect.call(right, "shouldShow"))) return original;
            int leftSlot = ((Number) FaceIslandReflect.call(left, "getSlotId")).intValue();
            int rightSlot = ((Number) FaceIslandReflect.call(right, "getSlotId")).intValue();
            if (!((leftSlot == 0 && rightSlot == 1) || (leftSlot == 1 && rightSlot == 0))) return original;
            Object first = leftSlot == 0 ? left : right;
            Object second = leftSlot == 0 ? right : left;
            int firstNatural = ((Number) FaceIslandReflect.call(first, "getTextWidth")).intValue();
            int secondNatural = ((Number) FaceIslandReflect.call(second, "getTextWidth")).intValue();
            int firstMinimum = minimum(first, firstNatural, true);
            int secondMinimum = minimum(second, secondNatural, false);
            int available = FaceIslandReflect.number(FaceIslandReflect.field(layout, "availableWidth"), -1)
                    - divider.getMeasuredWidth() - margins(divider);
            if (firstNatural <= 0 || secondNatural <= 0 || firstMinimum <= 0 || secondMinimum <= 0
                    || available < firstMinimum + secondMinimum) return original;
            int firstLimit = Math.min(firstNatural, available - secondMinimum);
            return target == first ? firstLimit : available - firstLimit;
        } catch (Exception error) {
            FaceIslandErrorLog.error("计算双卡宽度失败", error);
            return original;
        }
    }

    private static int minimum(Object carrier, int natural, boolean keepFirstCharacter) throws Exception {
        Object value = FaceIslandReflect.call(carrier, "getCarrierTextView");
        if (!(value instanceof TextView) || natural <= 0) return -1;
        TextView text = (TextView) value;
        CharSequence content = text.getText();
        if (content == null || content.length() == 0) return -1;
        String name = content.toString();
        int firstEnd = Character.charCount(name.codePointAt(0));
        int fullText = (int) Math.ceil(text.getPaint().measureText(name));
        String abbreviated = (keepFirstCharacter ? name.substring(0, firstEnd) : "") + "…";
        int shortText = (int) Math.ceil(text.getPaint().measureText(abbreviated));
        return Math.min(natural, shortText + Math.max(0, natural - fullText));
    }

    private static int margins(View view) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (!(params instanceof ViewGroup.MarginLayoutParams)) return 0;
        ViewGroup.MarginLayoutParams margin = (ViewGroup.MarginLayoutParams) params;
        return Math.max(0, margin.leftMargin) + Math.max(0, margin.rightMargin);
    }
}
