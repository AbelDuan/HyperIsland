package com.leon.superisland.preview;

/** 设置应用与 SystemUI 之间独立的预览消息编号。 */
public final class SettingsPreviewProtocol {
    public static final String ACTION = "com.leon.superisland.SETTINGS_PREVIEW";
    public static final String MODULE = "com.leon.superisland";
    public static final int OPEN = 1, KEEP = 2, CLOSE = 3, RESULT = 4, UPDATE = 5, TOUCH = 6;
    private SettingsPreviewProtocol() { }
}
