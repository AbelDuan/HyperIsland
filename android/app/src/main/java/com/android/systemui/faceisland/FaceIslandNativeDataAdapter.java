package com.android.systemui.faceisland;

import org.json.JSONObject;

/** 将系统人脸 DynamicIslandData 适配为当前插件模板能解析的格式。 */
final class FaceIslandNativeDataAdapter {
    private static final String FACE_BUSINESS = "face_recognition";
    private static final int IMAGE_TEXT_LEFT_TYPE = 1;

    private FaceIslandNativeDataAdapter() {
    }

    /** 判断条目是否使用系统原生 face_recognition 业务。 */
    static boolean isFaceRecognition(Object data) {
        try {
            Object ticker = FaceIslandReflect.call(data, "getTickerData");
            if (!(ticker instanceof String)) return false;
            JSONObject root = new JSONObject((String) ticker);
            return FACE_BUSINESS.equals(root.optString("business", null));
        } catch (Throwable error) {
            FaceIslandErrorLog.error("适配原生人脸数据失败", error);
            return false;
        }
    }

    /** 把插件无法识别的 bigIslandArea.picInfo 放入 imageTextInfoLeft。 */
    static boolean adapt(Object data) {
        if (!isFaceRecognition(data)) return false;
        try {
            Object ticker = FaceIslandReflect.call(data, "getTickerData");
            if (!(ticker instanceof String)) return false;

            JSONObject root = new JSONObject((String) ticker);
            JSONObject bigArea = root.optJSONObject("bigIslandArea");
            if (bigArea == null) return false;

            JSONObject existingLeft = bigArea.optJSONObject("imageTextInfoLeft");
            if (hasSupportedType(existingLeft)) return false;

            JSONObject picInfo = bigArea.optJSONObject("picInfo");
            if (picInfo == null) return false;

            JSONObject imageTextInfoLeft = new JSONObject();
            imageTextInfoLeft.put("type", IMAGE_TEXT_LEFT_TYPE);
            imageTextInfoLeft.put("picInfo", picInfo);
            bigArea.remove("picInfo");
            bigArea.remove("imageTextInfoLeft");
            bigArea.put("imageTextInfoLeft", imageTextInfoLeft);

            FaceIslandReflect.call(data, "setTickerData", root.toString());
            return true;
        } catch (Throwable error) {
            FaceIslandErrorLog.error("适配原生人脸数据失败", error);
            return false;
        }
    }

    private static boolean hasSupportedType(JSONObject imageTextInfo) {
        if (imageTextInfo == null || !imageTextInfo.has("type")
                || imageTextInfo.isNull("type")) {
            return false;
        }
        int type = imageTextInfo.optInt("type", Integer.MIN_VALUE);
        return type == 1 || type == 5;
    }
}
