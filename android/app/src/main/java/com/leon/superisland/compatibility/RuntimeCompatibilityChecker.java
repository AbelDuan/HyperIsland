package com.leon.superisland.compatibility;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

    /** 在目标进程的 ClassLoader 中检查可用结构，不验证目标 APK 签名或固定哈希。 */
public final class RuntimeCompatibilityChecker {
    private RuntimeCompatibilityChecker() {
    }

    public static Result inspect(String packageName, ClassLoader classLoader) {
        List<Target> targets = targetsFor(packageName);
        if (targets.isEmpty()) {
            return new Result(packageName, 0, 0, 0, 0, 0, 0, Collections.emptyList());
        }

        int classCount = 0;
        int expectedMethodCount = 0;
        int methodCount = 0;
        int expectedFieldCount = 0;
        int fieldCount = 0;
        List<String> missing = new ArrayList<>();
        for (Target target : targets) {
            expectedMethodCount += target.methods.size();
            expectedFieldCount += target.fields.size();
            try {
                Class<?> type = Class.forName(target.className, false, classLoader);
                classCount++;
                Set<String> declaredNames = new HashSet<>();
                for (Method method : allMethods(type)) {
                    declaredNames.add(method.getName() + "/" + method.getParameterTypes().length);
                }
                for (MethodSpec method : target.methods) {
                    if (hasMethod(declaredNames, method)) {
                        methodCount++;
                    } else {
                        String parameterText = method.parameterCount < 0
                                ? "任意参数数量"
                                : method.parameterCount + "个参数";
                        missing.add(target.className + "#" + method.name
                                + "(" + parameterText + ")");
                    }
                }
                for (String fieldName : target.fields) {
                    if (findField(type, fieldName) != null) {
                        fieldCount++;
                    } else {
                        missing.add(target.className + "#字段 " + fieldName);
                    }
                }
            } catch (Throwable error) {
                missing.add(target.className + "（类不存在或无法解析）");
            }
        }
        return new Result(
                packageName,
                targets.size(),
                classCount,
                methodCount,
                expectedMethodCount,
                fieldCount,
                expectedFieldCount,
                missing);
    }

    private static List<Target> targetsFor(String packageName) {
        if ("com.android.systemui".equals(packageName)) {
            return Arrays.asList(
                    target(
                            "com.android.systemui.deviceentry.data.repository.DeviceEntryFaceAuthRepositoryImpl",
                            methods(
                                    method("requestAuthenticate", 2),
                                    method("cancel", 0),
                                    method("access$onFaceAuthRequestCompleted", 1)),
                            fields("_isAuthRunning", "_isDetectRunning", "cancellationInProgress")),
                    target(
                            "com.android.systemui.statusbar.notification.DynamicIslandController",
                            methods(
                                    method("onNormalIslandViewCallback", 2),
                                    method("onUpdateAnimView", 3)),
                            fields()),
                    target(
                            "com.android.keyguard.KeyguardUpdateMonitor",
                            methods(
                                    method("onFaceAuthenticated", 2),
                                    method("onFingerprintAuthenticated", 2),
                                    method("handleFaceError", 2),
                                    method("handleFaceHelp", 1)),
                            fields("mStrongAuthTracker", "mSelectedUserInteractor", "mFaceAuthInteractor")),
                    target(
                            "com.android.systemui.keyguard.KeyguardViewMediator",
                            methods(
                                    method("handleHide", 0),
                                    method("handleKeyguardDone", 0),
                                    method("handleCancelKeyguardExitAnimation", 0),
                                    method("setShowingLocked", 3)),
                            fields(
                                    "mShowing", "mDeviceInteractive", "mGoingToSleep", "mDozing",
                                    "mAodShowing", "mOccluded", "mLastShowRequest", "mSelectedUserInteractor",
                                    "mPendingLock", "mHiding")),
                    target(
                            "android.hardware.face.MiuiFaceManager",
                            methods(method("authenticate", -1)),
                            fields()),
                    target(
                            "com.android.systemui.deviceentry.domain.interactor.SystemUIDeviceEntryFaceAuthInteractor$observeFaceAuthStateUpdates$1",
                            methods(method("invokeSuspend", 1)),
                            fields("L$0")),
                    target(
                            "com.android.keyguard.injector.BiometricUnlockControllerInjector",
                            methods(method("onBiometricAuthenticated$1", 3)),
                            fields("keyguardUpdateMonitor", "biometricUnlockController")),
                    target(
                            "com.android.systemui.statusbar.phone.BiometricUnlockController",
                            methods(method("startWakeAndUnlock", 2)),
                            fields("mUpdateMonitor", "mMode")),
                    target(
                            "com.android.keyguard.KeyguardAbsKeyInputViewController",
                            methods(method("onPasswordCheckedByMiui", 6)),
                            fields()),
                    target(
                            "com.android.keyguard.KeyguardPatternViewController",
                            methods(method("-$$Nest$monPatternCheckedByMiui", 7)),
                            fields()),
                    target(
                            "com.android.keyguard.KeyguardSecurityContainerController$3",
                            methods(method("finish", 1)),
                            fields("this$0")),
                    target(
                            "com.android.systemui.keyguard.KeyguardViewMediator$5",
                            methods(method("keyguardDone", 1)),
                            fields("this$0")),
                    target(
                            "com.android.systemui.keyguard.KeyguardViewMediator$OnHideAnimationFinished",
                            methods(method("run", 0)),
                            fields("this$0", "mUserId")),
                    target(
                            "com.android.systemui.keyguard.KeyguardService$2",
                            methods(
                                    method("onStartedGoingToSleep", 1),
                                    method("onFinishedGoingToSleep", 2),
                                    method("onStartedWakingUp", 2)),
                            fields("this$0")),
                    target(
                            "com.miui.keyguard.biometrics.faceunlock.MiuiKeyguardFaceUnlockView",
                            methods(method("setVisibility", 1), method("setVisibilityDirect", 1)),
                            fields()));
        }
        if ("miui.systemui.plugin".equals(packageName)) {
            return Arrays.asList(
                    target(
                            "miui.systemui.dynamicisland.template.IslandTemplateFactory",
                            methods(
                                    method("createBigIslandTemplate", 7),
                                    method("createSmallIslandTemplate", 7),
                                    method("showView", 2),
                                    method("hideView", 2),
                                    method("updateLeftWidth", 3),
                                    method("updateRightWidth", 3),
                                    method("updateCutoutWidth", 3),
                                    method("removeTemplate", 1)),
                            fields()),
                    target(
                            "miui.systemui.dynamicisland.window.DynamicIslandWindowViewController",
                            methods(
                                    method("getIslandTemplate", 1),
                                    method("setCancelTimeout", 2),
                                    method("removeDynamicIslandView", 2)),
                            fields("dynamicIslandSafeguardsController")),
                    target(
                            "miui.systemui.dynamicisland.window.content.DynamicIslandContentView",
                            methods(method("onIslandClick", 0), method("onInterceptTouchEvent", 1)),
                            fields()),
                    target(
                            "miui.systemui.dynamicisland.window.DynamicIslandSafeguardsController",
                            methods(method("cancelDelayDeleted", 1)),
                            fields()));
        }
        return Collections.emptyList();
    }

    private static Target target(String className, List<MethodSpec> methods, List<String> fields) {
        return new Target(className, methods, fields);
    }

    private static List<MethodSpec> methods(MethodSpec... methods) {
        return Arrays.asList(methods);
    }

    private static List<String> fields(String... fields) {
        return Arrays.asList(fields);
    }

    private static MethodSpec method(String name, int parameterCount) {
        return new MethodSpec(name, parameterCount);
    }

    private static List<Method> allMethods(Class<?> type) {
        List<Method> methods = new ArrayList<>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            methods.addAll(Arrays.asList(current.getDeclaredMethods()));
        }
        return methods;
    }

    /** 检查精确参数数量的方法，或只要求方法名存在的可选入口。 */
    private static boolean hasMethod(Set<String> declaredNames, MethodSpec method) {
        if (method.parameterCount >= 0) {
            return declaredNames.contains(method.name + "/" + method.parameterCount);
        }
        String prefix = method.name + "/";
        for (String declaredName : declaredNames) {
            if (declaredName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // 继续检查父类。
            }
        }
        return null;
    }

    private static final class MethodSpec {
        private final String name;
        private final int parameterCount;

        private MethodSpec(String name, int parameterCount) {
            this.name = name;
            this.parameterCount = parameterCount;
        }
    }

    private static final class Target {
        private final String className;
        private final List<MethodSpec> methods;
        private final List<String> fields;

        private Target(String className, List<MethodSpec> methods, List<String> fields) {
            this.className = className;
            this.methods = methods;
            this.fields = fields;
        }
    }

    /** 保存本次进程检查结果，供日志和后续挂接决策使用。 */
    public static final class Result {
        private final String packageName;
        private final int targetCount;
        private final int foundClassCount;
        private final int foundMethodCount;
        private final int expectedMethodCount;
        private final int foundFieldCount;
        private final int expectedFieldCount;
        private final List<String> missing;

        private Result(
                String packageName,
                int targetCount,
                int foundClassCount,
                int foundMethodCount,
                int expectedMethodCount,
                int foundFieldCount,
                int expectedFieldCount,
                List<String> missing) {
            this.packageName = packageName;
            this.targetCount = targetCount;
            this.foundClassCount = foundClassCount;
            this.foundMethodCount = foundMethodCount;
            this.expectedMethodCount = expectedMethodCount;
            this.foundFieldCount = foundFieldCount;
            this.expectedFieldCount = expectedFieldCount;
            this.missing = Collections.unmodifiableList(new ArrayList<>(missing));
        }

        /** 只要仍有可用的类和方法，就允许注册现有挂接并记录缺失项。 */
        public boolean isReady() {
            return targetCount > 0
                    && foundClassCount > 0
                    && (foundMethodCount > 0 || expectedMethodCount == 0);
        }

        /** 目标全部存在时为 true；此值只用于日志，不再阻止部分挂接。 */
        public boolean isFullyCompatible() {
            return targetCount > 0 && missing.isEmpty();
        }

        public String message() {
            String status;
            if (isFullyCompatible()) {
                status = "通过";
            } else if (isReady()) {
                status = "可用（部分目标缺失）";
            } else {
                status = "未通过";
            }
            return packageName
                    + "："
                    + status
                    + "，目标组 "
                    + targetCount
                    + "，类 "
                    + foundClassCount
                    + "/"
                    + targetCount
                    + "，方法 "
                    + foundMethodCount
                    + "/"
                    + expectedMethodCount
                    + "，字段 "
                    + foundFieldCount
                    + "/"
                    + expectedFieldCount
                    + (missing.isEmpty() ? "" : "，缺少 " + joinMissing())
                    + (isReady() && !missing.isEmpty() ? "，已继续注册可用挂接" : "");
        }

        private String joinMissing() {
            StringBuilder builder = new StringBuilder();
            for (String item : missing) {
                if (builder.length() > 0) {
                    builder.append('；');
                }
                builder.append(item);
            }
            return builder.toString();
        }
    }
}
