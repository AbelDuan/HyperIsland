package com.leon.superisland.module;

import com.android.systemui.faceisland.FaceIslandHooks;
import com.android.systemui.faceisland.FaceIslandLottieListener;
import com.android.systemui.faceisland.FaceIslandPluginFaceFilter;
import com.android.systemui.faceisland.FaceIslandRuntimeTrace;
import com.leon.superisland.compatibility.RuntimeCompatibilityChecker;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

import miui.systemui.dynamicisland.faceisland.FaceIslandTemplateBridge;

/** 注册首批低风险运行时挂接，原方法行为始终保留。 */
public final class HookRegistrar {
    private static final String TAG = "SuperIsland";
    private static volatile XposedModule currentModule;
    private static final Set<ClassLoader> REGISTERED_PLUGIN_LOADERS =
            Collections.newSetFromMap(new WeakHashMap<ClassLoader, Boolean>());
    private static final Set<String> MISSING_TARGETS =
            Collections.synchronizedSet(new java.util.LinkedHashSet<String>());
    /** 同一个 SystemUI 类加载器只装一次：包加载回调可能被重入。 */
    private static final Set<ClassLoader> REGISTERED_SYSTEMUI =
            Collections.newSetFromMap(new WeakHashMap<ClassLoader, Boolean>());

    private HookRegistrar() {
    }

    public static void register(XposedModule module, String packageName, ClassLoader classLoader) {
        try {
            currentModule = module;
            RuntimeSettings.bind(module);
            if ("com.android.systemui".equals(packageName)) {
                synchronized (REGISTERED_SYSTEMUI) {
                    if (!REGISTERED_SYSTEMUI.add(classLoader)) {
                        RuntimeSettings.persistInfo(TAG, "SystemUI 已挂接，跳过重复注册");
                        return;
                    }
                }
                registerSystemUi(module, classLoader);
            } else if ("miui.systemui.plugin".equals(packageName)) {
                registerPluginOnce(module, classLoader, "独立插件进程");
            }
            RuntimeSettings.persistInfo(TAG, "进程挂接注册完成：" + packageName);
            flushMissingTargets();
        } catch (Throwable error) {
            RuntimeSettings.persistError(TAG, "挂接注册失败，已停止本次进程挂接", error);
        }
    }

    private static void registerSystemUi(XposedModule module, ClassLoader loader) {
        hookConstructors(
                module,
                findClass(loader, "com.android.systemui.deviceentry.data.repository.DeviceEntryFaceAuthRepositoryImpl"),
                "systemui.repository",
                chain -> {
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.bindRepository(chain.getThisObject()));
                    return result;
                });
        hookConstructors(
                module,
                findClass(loader, "com.android.keyguard.KeyguardUpdateMonitor"),
                "systemui.monitor",
                chain -> {
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.bindMonitor(chain.getThisObject()));
                    return result;
                });
        hookConstructors(
                module,
                findClass(loader, "com.android.systemui.keyguard.KeyguardViewMediator"),
                "systemui.mediator",
                chain -> {
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.bindMediator(chain.getThisObject()));
                    return result;
                });
        hookConstructors(
                module,
                findClass(loader, "com.android.systemui.statusbar.notification.DynamicIslandController"),
                "systemui.island",
                chain -> {
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.bindIsland(chain.getThisObject()));
                    return result;
                });

        hookMethod(
                module,
                findClass(loader, "com.android.keyguard.KeyguardUpdateMonitor"),
                "onFaceAuthenticated",
                2,
                "systemui.face-authenticated",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    safe(() -> FaceIslandHooks.onFaceAccepted(
                            chain.getThisObject(),
                            number(args, 0, -1),
                            bool(args, 1, false)));
                    return chain.proceed();
                });
        hookMethod(
                module,
                findClass(loader, "com.android.keyguard.KeyguardUpdateMonitor"),
                "onFingerprintAuthenticated",
                2,
                "systemui.fingerprint-authenticated",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object origin = FaceIslandHooks.enterFingerprintOrigin();
                    try {
                        Object result = chain.proceed();
                        safe(() -> FaceIslandHooks.onFingerprintProduced(
                                chain.getThisObject(),
                                number(args, 0, -1),
                                bool(args, 1, false)));
                        return result;
                    } finally {
                        FaceIslandHooks.leaveFingerprintOrigin(origin);
                    }
                });
        hookMethod(
                module,
                findClass(loader, "com.android.systemui.deviceentry.data.repository.DeviceEntryFaceAuthRepositoryImpl"),
                "cancel",
                0,
                "systemui.face-cancel",
                chain -> {
                    Object request = FaceIslandHooks.captureAuthRequest(chain.getThisObject());
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.onAuthCancelled(request));
                    return result;
                });
        hookMethod(
                module,
                findClass(loader, "com.android.systemui.keyguard.KeyguardViewMediator"),
                "handleHide",
                0,
                "systemui.handle-hide",
                chain -> {
                    safe(() -> FaceIslandHooks.onHide(chain.getThisObject()));
                    return chain.proceed();
                });
        hookMethod(
                module,
                findClass(loader, "com.android.systemui.keyguard.KeyguardViewMediator"),
                "handleKeyguardDone",
                0,
                "systemui.keyguard-done",
                chain -> {
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.onMediatorDone(chain.getThisObject()));
                    return result;
                });
        hookFaceManagerAuthenticate(module, loader);
        registerAuthenticationLifecycleHooks(module, loader);
        registerCredentialHooks(module, loader);
        registerPowerStateHooks(module, loader);
        registerNativeFaceVisibilityHook(module, loader);
        KeyguardStatusBarHookRegistrar.register(module, loader);
        registerPromptIconTraceHooks(module, loader);
        registerPluginLoaderHooks(module, loader);
    }

    /** 在 SystemUI 动态加载系统界面组件后，使用组件自己的类加载器注册插件挂接。 */
    private static void registerPluginLoaderHooks(XposedModule module, ClassLoader loader) {
        Class<?> pluginFactory = findClass(
                loader,
                "com.android.systemui.shared.plugins.PluginInstance$PluginFactory");
        hookMethod(
                module,
                pluginFactory,
                "createPluginContext",
                0,
                "systemui.plugin-context-created",
                chain -> {
                    Object result = chain.proceed();
                    registerPluginFromContext(module, result, "SystemUI PluginInstance");
                    return result;
                });

        Class<?> pluginInstance = findClass(
                loader,
                "com.android.systemui.shared.plugins.PluginInstance");
        hookMethod(
                module,
                pluginInstance,
                "loadPlugin",
                0,
                "systemui.plugin-loaded",
                chain -> {
                    Object result = chain.proceed();
                    registerPluginFromInstance(module, chain.getThisObject(), "SystemUI PluginInstance.loadPlugin");
                    return result;
                });
    }

    /** 仅对确实包含系统界面组件目标类的类加载器注册一次。 */
    private static void registerPluginFromContext(
            XposedModule module,
            Object pluginContext,
            String source) {
        ClassLoader loader = classLoaderFromContext(pluginContext);
        if (loader == null || findClass(
                loader,
                "miui.systemui.dynamicisland.template.IslandTemplateFactory") == null) {
            return;
        }
        registerPluginOnce(module, loader, source);
    }

    /** 作为组件上下文入口的备用路径，适配部分系统更新后的加载顺序。 */
    private static void registerPluginFromInstance(
            XposedModule module,
            Object pluginInstance,
            String source) {
        Object pluginData = readField(pluginInstance, "pluginData");
        Object pluginContext = readField(pluginData, "context");
        ClassLoader loader = classLoaderFromContext(pluginContext);
        if (loader == null) {
            Object plugin = readField(pluginData, "plugin");
            if (plugin != null) loader = plugin.getClass().getClassLoader();
        }
        if (loader == null || findClass(
                loader,
                "miui.systemui.dynamicisland.template.IslandTemplateFactory") == null) {
            return;
        }
        registerPluginOnce(module, loader, source);
    }

    private static void registerPluginOnce(
            XposedModule module,
            ClassLoader loader,
            String source) {
        if (loader == null) return;
        synchronized (REGISTERED_PLUGIN_LOADERS) {
            if (REGISTERED_PLUGIN_LOADERS.contains(loader)) {
                return;
            }
        }

        RuntimeCompatibilityChecker.Result result = RuntimeCompatibilityChecker.inspect(
                "miui.systemui.plugin",
                loader);
        String message = "插件目标结构检查（" + source + "）：" + result.message();
        if (result.isReady()) RuntimeSettings.persistInfo(TAG, message);
        else RuntimeSettings.persistError(TAG, message, null);
        if (!result.isReady()) return;

        synchronized (REGISTERED_PLUGIN_LOADERS) {
            if (!REGISTERED_PLUGIN_LOADERS.add(loader)) return;
        }
        try {
            registerPlugin(module, loader);
            RuntimeSettings.persistInfo(TAG, "插件挂接注册完成（来源：" + source + "）");
        } catch (Throwable error) {
            synchronized (REGISTERED_PLUGIN_LOADERS) {
                REGISTERED_PLUGIN_LOADERS.remove(loader);
            }
            RuntimeSettings.persistError(TAG, "插件挂接注册失败（来源：" + source + "）", error);
        }
    }

    private static void registerPlugin(XposedModule module, ClassLoader loader) {
        hookMethod(
                module,
                findClass(loader, "miui.systemui.dynamicisland.template.IslandTemplateFactory"),
                "showView",
                2,
                "plugin.show-view",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandTemplateBridge.setVisible(
                            args[0],
                            true,
                            bool(args, 1, false)));
                    return result;
                });
        hookMethod(
                module,
                findClass(loader, "miui.systemui.dynamicisland.template.IslandTemplateFactory"),
                "hideView",
                2,
                "plugin.hide-view",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandTemplateBridge.setVisible(
                            args[0],
                            false,
                            bool(args, 1, false)));
                    return result;
                });
        hookMethod(
                module,
                findClass(loader, "miui.systemui.dynamicisland.template.IslandTemplateFactory"),
                "updateLeftWidth",
                3,
                "plugin.left-width",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandTemplateBridge.updateWidth(
                            args[0],
                            number(args, 1, 0),
                            bool(args, 2, false),
                            0));
                    return result;
                });
        hookMethod(
                module,
                findClass(loader, "miui.systemui.dynamicisland.template.IslandTemplateFactory"),
                "updateRightWidth",
                3,
                "plugin.right-width",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandTemplateBridge.updateWidth(
                            args[0],
                            number(args, 1, 0),
                            bool(args, 2, false),
                            1));
                    return result;
                });
        hookMethod(
                module,
                findClass(loader, "miui.systemui.dynamicisland.template.IslandTemplateFactory"),
                "updateCutoutWidth",
                3,
                "plugin.cutout-width",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandTemplateBridge.updateWidth(
                            args[0],
                            number(args, 1, 0),
                            bool(args, 2, false),
                            2));
                    return result;
                });
        hookMethod(
                module,
                findClass(loader, "miui.systemui.dynamicisland.template.IslandTemplateFactory"),
                "removeTemplate",
                1,
                "plugin.remove-template",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandTemplateBridge.remove(String.valueOf(args[0])));
                    return result;
                });
        hookMethod(
                module,
                findClass(loader, "miui.systemui.dynamicisland.window.DynamicIslandWindowViewController"),
                "removeDynamicIslandView",
                2,
                "plugin.remove-window",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandRuntimeTrace.pluginRemoved(
                            args.length > 0 ? args[0] : null,
                            args.length > 1 ? args[1] : null));
                    safe(() -> FaceIslandTemplateBridge.notifyRemoved(
                            String.valueOf(args[0]),
                            "PLUGIN_REMOVE"));
                    safe(() -> FaceIslandHooks.onNativeFaceIslandRemoved(
                            args.length > 0 ? String.valueOf(args[0]) : null));
                    return result;
                });
        Class<?> baseContentView = findClass(
                loader,
                "miui.systemui.dynamicisland.window.content.DynamicIslandBaseContentView");
        hookMethod(
                module,
                baseContentView,
                "updateView",
                4,
                "plugin.face-filter-update",
                chain -> {
                    Object result = chain.proceed();
                    if (isModuleEnabled()) {
                        safe(() -> FaceIslandPluginFaceFilter.apply(chain.getThisObject()));
                    } else {
                        safeUnconditionally(FaceIslandPluginFaceFilter::restoreAll);
                    }
                    return result;
                });
        registerPluginWidthHooks(module, loader);
        registerPluginLifecycleHooks(module, loader);
    }

    private static void registerPluginWidthHooks(XposedModule module, ClassLoader loader) {
        String prefix = "miui.systemui.dynamicisland.";
        Class<?> content = findClass(loader, prefix + "window.content.DynamicIslandContentView");
        Class<?> params = findClass(loader, prefix + "model.IslandContentViewCalculationParams");
        Class<?> result = findClass(loader, prefix + "model.IslandContentViewCalculationResult");
        if (content == null || params == null || result == null) {
            RuntimeSettings.persistError(TAG, "超级岛尺寸计算类缺失，跳过宽度挂接", null);
            return;
        }
        try {
            Method calculate = content.getDeclaredMethod("calculateBigIslandWidth");
            if (calculate.getReturnType() != void.class) throw new NoSuchMethodException(calculate.toString());
            PluginIslandWidthCalculation width = new PluginIslandWidthCalculation(params, result);
            for (String device : new String[]{"Phone", "Pad"}) {
                String helperName = prefix + "window.content.helpers.DynamicIslandContentView" + device + "Helper";
                try {
                    Class<?> helper = Class.forName(helperName, false, loader);
                    Method solve = helper.getDeclaredMethod("calculateBigIslandWidth", params);
                    if (solve.getReturnType() != result) throw new NoSuchMethodException(solve.toString());
                    module.hook(solve).setId("plugin.width-calculation-" + device).intercept(
                            chain -> width.resize(chain.getArg(0), chain.proceed()));
                } catch (Throwable error) {
                    RuntimeSettings.persistError(TAG, "跳过尺寸计算挂接：" + helperName, error);
                }
            }
            module.hook(calculate).setId("plugin.width-calculation-owner").intercept(chain -> {
                Integer percent = isModuleEnabled() && FaceIslandTemplateBridge.isManagedContent(chain.getThisObject())
                        ? RuntimeSettings.widthPercent() : null;
                Integer previous = width.setPercent(percent);
                try {
                    return chain.proceed();
                } finally {
                    width.setPercent(previous);
                }
            });
        } catch (Throwable error) {
            RuntimeSettings.persistError(TAG, "超级岛宽度挂接不可用，采用系统尺寸计算", error);
        }
    }

    private static void registerAuthenticationLifecycleHooks(XposedModule module, ClassLoader loader) {
        Class<?> repository = findClass(loader,
                "com.android.systemui.deviceentry.data.repository.DeviceEntryFaceAuthRepositoryImpl");
        hookMethod(
                module,
                repository,
                "access$onFaceAuthRequestCompleted",
                1,
                "systemui.face-request-completed",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object request = FaceIslandHooks.captureAuthRequest(args.length > 0 ? args[0] : null);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.onAuthStopped(request));
                    return result;
                });

        Class<?> faceStateFlow = findClass(loader,
                "com.android.systemui.deviceentry.domain.interactor.SystemUIDeviceEntryFaceAuthInteractor$observeFaceAuthStateUpdates$1");
        hookMethod(
                module,
                faceStateFlow,
                "invokeSuspend",
                1,
                "systemui.face-acceptance-context",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object previous = FaceIslandHooks.enterFaceAcceptanceFromCoroutine(
                            chain.getThisObject());
                    try {
                        return chain.proceed();
                    } finally {
                        FaceIslandHooks.leaveFaceAcceptance(previous);
                    }
                });

        Class<?> fingerprintPolicy = findClass(loader,
                "com.android.keyguard.injector.BiometricUnlockControllerInjector");
        hookMethod(
                module,
                fingerprintPolicy,
                "onBiometricAuthenticated$1",
                3,
                "systemui.fingerprint-policy",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object origin = FaceIslandHooks.enterFingerprintOrigin();
                    boolean wasAuthenticated = FaceIslandHooks.isBiometricAuthenticated(
                            chain.getThisObject());
                    boolean unlockContext = FaceIslandHooks.isFingerprintUnlockContext(
                            chain.getThisObject());
                    Object previous = FaceIslandHooks.enterFingerprintPolicy(
                            chain.getThisObject(),
                            number(args, 0, -1),
                            args.length > 1 ? args[1] : null,
                            bool(args, 2, false));
                    try {
                        Object result = chain.proceed();
                        safe(() -> FaceIslandHooks.onFingerprintBiometricAuthenticated(
                                chain.getThisObject(),
                                number(args, 0, -1),
                                args.length > 1 ? args[1] : null,
                                bool(args, 2, false),
                                wasAuthenticated,
                                unlockContext));
                        return result;
                    } finally {
                        try {
                            FaceIslandHooks.leaveFingerprintPolicy(previous, chain.getThisObject());
                        } finally {
                            FaceIslandHooks.leaveFingerprintOrigin(origin);
                        }
                    }
                });

        Class<?> biometricController = findClass(loader,
                "com.android.systemui.statusbar.phone.BiometricUnlockController");
        hookMethod(
                module,
                biometricController,
                "startWakeAndUnlock",
                2,
                "systemui.fingerprint-accepted",
                chain -> {
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.onFingerprintUnlockBranch(chain.getThisObject()));
                    return result;
                });
    }

    private static void registerCredentialHooks(XposedModule module, ClassLoader loader) {
        Class<?> keyInput = findClass(loader, "com.android.keyguard.KeyguardAbsKeyInputViewController");
        hookMethod(
                module,
                keyInput,
                "onPasswordCheckedByMiui",
                6,
                "systemui.credential-pin-password",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    int user = number(args, 0, -1);
                    if (bool(args, 1, false)) {
                        safe(() -> FaceIslandHooks.onCredentialChecked(
                                chain.getThisObject(), user, 0));
                    } else {
                        safe(() -> FaceIslandHooks.onCredentialRejected(
                                chain.getThisObject(), user));
                    }
                    return result;
                });

        Class<?> pattern = findClass(loader, "com.android.keyguard.KeyguardPatternViewController");
        hookMethod(
                module,
                pattern,
                "-$$Nest$monPatternCheckedByMiui",
                7,
                "systemui.credential-pattern",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    Object owner = args.length > 0 ? args[0] : null;
                    int user = number(args, 1, -1);
                    if (bool(args, 2, false)) {
                        safe(() -> FaceIslandHooks.onCredentialChecked(owner, user, 3));
                    } else {
                        safe(() -> FaceIslandHooks.onCredentialRejected(owner, user));
                    }
                    return result;
                });

        Class<?> finishCallback = findClass(loader,
                "com.android.keyguard.KeyguardSecurityContainerController$3");
        hookMethod(
                module,
                finishCallback,
                "finish",
                1,
                "systemui.credential-finish",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    int user = number(args, 0, -1);
                    Object token = FaceIslandHooks.beginCredentialFinishFromCallback(
                            chain.getThisObject(), user);
                    Object previous = FaceIslandHooks.enterCredentialRequest(token);
                    try {
                        return chain.proceed();
                    } finally {
                        FaceIslandHooks.leaveCredentialRequest(previous);
                    }
                });

        Class<?> mediatorCallback = findClass(loader,
                "com.android.systemui.keyguard.KeyguardViewMediator$5");
        hookMethod(
                module,
                mediatorCallback,
                "keyguardDone",
                1,
                "systemui.credential-request",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    safe(() -> FaceIslandHooks.onDoneRequestFromCallback(
                            chain.getThisObject(), number(args, 0, -1)));
                    return chain.proceed();
                });

        Class<?> exitCallback = findClass(loader,
                "com.android.systemui.keyguard.KeyguardViewMediator$OnHideAnimationFinished");
        hookConstructors(
                module,
                exitCallback,
                2,
                "systemui.exit-callback-create",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.onExitAnimationCreated(
                            chain.getThisObject(),
                            args.length > 0 ? args[0] : null,
                            number(args, 1, -1)));
                    return result;
                });
        hookMethod(
                module,
                exitCallback,
                "run",
                0,
                "systemui.exit-callback-run",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object previous = FaceIslandHooks.enterExitCallback(chain.getThisObject());
                    try {
                        Object result = chain.proceed();
                        safe(() -> FaceIslandHooks.onHideAnimationFinished(chain.getThisObject()));
                        return result;
                    } finally {
                        FaceIslandHooks.leaveExitCallback(previous);
                    }
                });
    }

    private static void registerPowerStateHooks(XposedModule module, ClassLoader loader) {
        Class<?> mediator = findClass(loader, "com.android.systemui.keyguard.KeyguardViewMediator");
        hookMethod(
                module,
                mediator,
                "handleCancelKeyguardExitAnimation",
                0,
                "systemui.hide-cancelled",
                chain -> {
                    safe(() -> FaceIslandHooks.onHideCancelled(chain.getThisObject()));
                    return chain.proceed();
                });
        hookMethod(
                module,
                mediator,
                "setShowingLocked",
                3,
                "systemui.keyguard-state",
                chain -> {
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.onKeyguardState(chain.getThisObject()));
                    return result;
                });

        Class<?> serviceCallback = findClass(loader, "com.android.systemui.keyguard.KeyguardService$2");
        hookMethod(
                module,
                serviceCallback,
                "onStartedGoingToSleep",
                1,
                "systemui.sleep-start",
                chain -> {
                    safe(() -> FaceIslandHooks.onSleepStartedFromService(chain.getThisObject()));
                    return chain.proceed();
                });
        hookMethod(
                module,
                serviceCallback,
                "onFinishedGoingToSleep",
                2,
                "systemui.sleep-finished",
                chain -> {
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.onSleepFinishedFromService(chain.getThisObject()));
                    safe(() -> FaceIslandHooks.onKeyguardStateFromService(chain.getThisObject()));
                    return result;
                });
        hookMethod(
                module,
                serviceCallback,
                "onStartedWakingUp",
                2,
                "systemui.wake-start",
                chain -> {
                    safe(() -> FaceIslandHooks.onWakeStartedFromService(chain.getThisObject()));
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.onKeyguardStateFromService(chain.getThisObject()));
                    return result;
                });
    }

    private static void registerNativeFaceVisibilityHook(XposedModule module, ClassLoader loader) {
        Class<?> faceView = findClass(loader,
                "com.miui.keyguard.biometrics.faceunlock.MiuiKeyguardFaceUnlockView");
        XposedInterface.Hooker hooker = chain -> {
            if (!RuntimeSettings.lockscreenEnabled()) {
                safeUnconditionally(() -> FaceIslandHooks.restoreNativeFaceViewMask(chain.getThisObject()));
                return chain.proceed();
            }
            Object[] args = chain.getArgs().toArray(new Object[0]);
            int requested = number(args, 0, android.view.View.VISIBLE);
            if (number(args, 0, -1) == android.view.View.VISIBLE) {
                args[0] = FaceIslandHooks.normalizeNativeFaceVisibility(requested);
            }
            Object result = chain.proceed(args);
            safe(() -> {
                if (FaceIslandHooks.shouldHideNativeFaceView()) {
                    FaceIslandHooks.maskNativeFaceView(chain.getThisObject());
                } else {
                    FaceIslandHooks.restoreNativeFaceViewMask(chain.getThisObject());
                }
            });
            safe(() -> FaceIslandRuntimeTrace.nativeFaceVisibility(
                    chain.getThisObject(), requested, number(args, 0, requested)));
            safe(() -> FaceIslandHooks.onNativeFaceViewVisibility(
                    chain.getThisObject(), requested, number(args, 0, requested)));
            return result;
        };
        hookMethod(module, faceView, "setVisibility", 1,
                "systemui.native-face-visibility", hooker);
        hookMethod(module, faceView, "setVisibilityDirect", 1,
                "systemui.native-face-direct-visibility", hooker);
        Class<?> successAnimationCallback = findClass(loader,
                "com.miui.keyguard.biometrics.faceunlock.MiuiKeyguardFaceUnlockView$9");
        hookMethod(
                module,
                successAnimationCallback,
                "onAnimationEnd",
                1,
                "systemui.native-face-animation-end",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> {
                        FaceIslandRuntimeTrace.nativeFaceAnimationEnd(
                                chain.getThisObject(), args.length > 0 ? args[0] : null);
                        FaceIslandHooks.onNativeFaceAnimationFinished(
                                chain.getThisObject(), args.length > 0 ? args[0] : null);
                    });
                    return result;
                });
    }

    /** 只观察 PromptIconState 和人脸相关 Lottie 资源，不改变原生动画。 */
    private static void registerPromptIconTraceHooks(XposedModule module, ClassLoader loader) {
        hookConstructors(
                module,
                findClass(loader, "com.android.systemui.biometrics.ui.PromptIconState"),
                "systemui.prompt-icon-state",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.onPromptIconState(chain.getThisObject()));
                    safe(() -> FaceIslandRuntimeTrace.promptIconState(chain.getThisObject()));
                    return result;
                });
        hookMethod(
                module,
                findClass(loader, "com.airbnb.lottie.LottieAnimationView"),
                "addAnimatorListener",
                1,
                "systemui.lottie-animation",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    if (args.length > 0) {
                        args[0] = FaceIslandLottieListener.wrap(chain.getThisObject(), args[0]);
                    }
                    return chain.proceed(args);
                });
        hookMethod(
                module,
                findClass(loader, "com.airbnb.lottie.LottieAnimationView"),
                "removeAnimatorListener",
                1,
                "systemui.lottie-remove-listener",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    if (args.length > 0) {
                        args[0] = FaceIslandLottieListener.unwrap(args[0]);
                    }
                    return chain.proceed(args);
                });
        hookMethod(
                module,
                findClass(loader, "com.airbnb.lottie.LottieAnimationView"),
                "setAnimation",
                1,
                "systemui.lottie-animation-res-id",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandRuntimeTrace.lottieAnimation(
                            chain.getThisObject(), args.length > 0 ? args[0] : null));
                    return result;
                });
        hookMethod(
                module,
                findClass(loader, "com.airbnb.lottie.LottieAnimationView"),
                "setAnimation",
                2,
                "systemui.lottie-animation-stream",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandRuntimeTrace.lottieAnimation(
                            chain.getThisObject(), args.length > 1 ? args[1] : null));
                    return result;
                });
        hookMethod(
                module,
                findClass(loader, "com.airbnb.lottie.LottieAnimationView"),
                "setAnimationFromJson",
                1,
                "systemui.lottie-animation-json",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandRuntimeTrace.lottieAnimation(
                            chain.getThisObject(), args.length > 0 ? args[0] : null));
                    return result;
                });
        hookMethod(
                module,
                findClass(loader, "com.airbnb.lottie.LottieAnimationView"),
                "setAnimationFromJson",
                2,
                "systemui.lottie-animation-json-cache",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandRuntimeTrace.lottieAnimation(
                            chain.getThisObject(), args.length > 0 ? args[0] : null));
                    return result;
                });
    }

    private static void registerPluginLifecycleHooks(XposedModule module, ClassLoader loader) {
        Class<?> pluginLottie = findClass(loader, "com.airbnb.lottie.LottieAnimationView");
        hookMethod(
                module,
                pluginLottie,
                "addAnimatorListener",
                1,
                "plugin.face-lottie-listener",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    if (args.length > 0) {
                        // 原生 bind() 在返回前就注册并播放成功/失败 Lottie；先标记该视图，才能包住真实结束回调。
                        Object listener = args[0];
                        if (listener != null && listener.getClass().getName().contains(
                                "IslandIconViewHolder$playBigAnimation$1$1")) {
                            FaceIslandHooks.onNativeFaceLottieView(
                                    chain.getThisObject(), "face_recognition_result");
                        }
                        args[0] = FaceIslandLottieListener.wrap(
                                chain.getThisObject(), args[0]);
                    }
                    return chain.proceed(args);
                });
        hookMethod(
                module,
                pluginLottie,
                "removeAnimatorListener",
                1,
                "plugin.face-lottie-remove-listener",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    if (args.length > 0) args[0] = FaceIslandLottieListener.unwrap(args[0]);
                    return chain.proceed(args);
                });
        Class<?> iconHolder = findClass(loader,
                "miui.systemui.dynamicisland.module.IslandIconViewHolder");
        hookMethod(
                module,
                iconHolder,
                "bind",
                2,
                "plugin.face-icon-bind",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.onNativeFaceIconHolderBound(
                            chain.getThisObject(),
                            args.length > 0 ? args[0] : null,
                            args.length > 1 ? args[1] : null));
                    return result;
                });
        hookMethod(
                module,
                iconHolder,
                "diff",
                2,
                "plugin.face-icon-diff",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object result = chain.proceed();
                    safe(() -> FaceIslandHooks.onNativeFaceIconHolderBound(
                            chain.getThisObject(),
                            args.length > 0 ? args[0] : null,
                            args.length > 1 ? args[1] : null));
                    return result;
                });
        Class<?> factory = findClass(loader,
                "miui.systemui.dynamicisland.template.IslandTemplateFactory");
        hookMethod(
                module,
                factory,
                "createBigIslandTemplate",
                7,
                "plugin.create-big-template",
                chain -> createTemplateOrOriginal(chain, false));
        hookMethod(
                module,
                factory,
                "createSmallIslandTemplate",
                7,
                "plugin.create-small-template",
                chain -> createTemplateOrOriginal(chain, true));

        Class<?> window = findClass(loader,
                "miui.systemui.dynamicisland.window.DynamicIslandWindowViewController");
        hookMethod(
                module,
                window,
                "addDynamicIslandView",
                2,
                "plugin.trace-add",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    safe(() -> FaceIslandHooks.onNativeFaceIslandBeforeUpdate(
                            args.length > 0 ? args[0] : null,
                            chain.getThisObject()));
                    Object result = chain.proceed();
                    safe(() -> FaceIslandRuntimeTrace.pluginData(
                            "ADD",
                            args.length > 0 ? args[0] : null,
                            args.length > 1 ? args[1] : null));
                    safe(() -> FaceIslandHooks.onNativeFaceIslandAdded(
                            args.length > 0 ? args[0] : null));
                    return result;
                });
        hookMethod(
                module,
                window,
                "updateDynamicIslandView",
                2,
                "plugin.face-island-native-update",
                chain -> {
                    if (isModuleEnabled()) {
                        Object[] args = chain.getArgs().toArray(new Object[0]);
                        safe(() -> FaceIslandHooks.onNativeFaceIslandBeforeUpdate(
                                args.length > 0 ? args[0] : null,
                                chain.getThisObject()));
                    }
                    return chain.proceed();
                });
        hookMethod(
                module,
                findClass(loader, "miui.systemui.notification.focus.FocusNotifPreHandler"),
                "playAnimation",
                5,
                "plugin.face-notification-lottie",
                chain -> {
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    if (args.length > 3) {
                        safe(() -> FaceIslandHooks.onNativeFaceLottieView(
                                args[3], String.valueOf(args[2])));
                    }
                    return chain.proceed();
                });
        hookMethod(
                module,
                window,
                "getIslandTemplate",
                1,
                "plugin.get-template",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    Object template = FaceIslandTemplateBridge.createTemplate(
                            args.length > 0 ? args[0] : null,
                            chain.getThisObject());
                    return template == null ? chain.proceed() : template;
                });
        hookMethod(
                module,
                window,
                "setCancelTimeout",
                2,
                "plugin.cancel-timeout",
                chain -> {
                    if (isModuleEnabled()) {
                        Object[] args = chain.getArgs().toArray(new Object[0]);
                        if (args.length > 0 && FaceIslandTemplateBridge.cancelManagedTimeout(
                                chain.getThisObject(), args[0])) {
                            return null;
                        }
                    }
                    return chain.proceed();
                });

        Class<?> content = findClass(loader,
                "miui.systemui.dynamicisland.window.content.DynamicIslandContentView");
        hookMethod(
                module,
                content,
                "onIslandClick",
                0,
                "plugin.click",
                chain -> {
                    if (isModuleEnabled() && FaceIslandTemplateBridge.onIslandClick(
                            chain.getThisObject())) {
                        return null;
                    }
                    return chain.proceed();
                });
        hookMethod(
                module,
                content,
                "onInterceptTouchEvent",
                1,
                "plugin.touch",
                chain -> {
                    if (isModuleEnabled()) {
                        Object result = FaceIslandTemplateBridge.onInterceptTouchEvent(
                                chain.getThisObject());
                        if (result != null) return result;
                    }
                    return chain.proceed();
                });
    }

    private static Object createTemplateOrOriginal(
            XposedInterface.Chain chain, boolean small) throws Throwable {
        if (!isModuleEnabled()) return chain.proceed();
        Object[] args = chain.getArgs().toArray(new Object[0]);
        if (args.length < 5 || !(args[0] instanceof android.content.Context)
                || !(args[3] instanceof android.view.ViewGroup)) {
            return chain.proceed();
        }
        Object result = FaceIslandTemplateBridge.create(
                (android.content.Context) args[0],
                args[1],
                (android.view.ViewGroup) args[3],
                bool(args, 4, false),
                small);
        return result == null ? chain.proceed() : result;
    }

    private static void hookFaceManagerAuthenticate(XposedModule module, ClassLoader loader) {
        // BaseMiuiFaceManager 只声明抽象方法，实际执行代码在 MiuiFaceManager 中。
        Class<?> type = findClass(loader, "android.hardware.face.MiuiFaceManager");
        hookMethod(
                module,
                type,
                "authenticate",
                -1,
                "systemui.face-manager-authenticate",
                chain -> {
                    if (!isModuleEnabled()) return chain.proceed();
                    Object[] args = chain.getArgs().toArray(new Object[0]);
                    int user = findLastInt(args, -1);
                    for (int index = 0; index < args.length; index++) {
                        Object callback = args[index];
                        if (callback == null || !callback.getClass().getName().contains("faceAuthCallback")) {
                            continue;
                        }
                        Object wrapped = FaceIslandHooks.wrapFaceCallback(callback, user);
                        if (wrapped != null) {
                            args[index] = wrapped;
                        }
                        break;
                    }
                    return chain.proceed(args);
                });
    }

    private static void hookConstructors(
            XposedModule module,
            Class<?> type,
            String id,
            XposedInterface.Hooker hooker) {
        hookConstructors(module, type, -1, id, hooker);
    }

    private static void hookConstructors(
            XposedModule module,
            Class<?> type,
            int parameterCount,
            String id,
            XposedInterface.Hooker hooker) {
        if (type == null) {
            MISSING_TARGETS.add(id);
            return;
        }
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            if (parameterCount >= 0 && constructor.getParameterTypes().length != parameterCount) {
                continue;
            }
            try {
                module.hook(constructor).setId(id).intercept(hooker);
            } catch (Throwable error) {
                RuntimeSettings.persistError(TAG, "构造方法挂接失败：" + id + "，异常：" + error.getClass().getName(), error);
            }
        }
    }

    private static void hookMethod(
            XposedModule module,
            Class<?> type,
            String methodName,
            int parameterCount,
            String id,
            XposedInterface.Hooker hooker) {
        if (type == null) {
            MISSING_TARGETS.add(id);
            return;
        }
        for (Method method : type.getDeclaredMethods()) {
            if (!methodName.equals(method.getName())
                    || (parameterCount >= 0 && method.getParameterTypes().length != parameterCount)) {
                continue;
            }
            try {
                module.hook(method).setId(id).intercept(hooker);
            } catch (Throwable error) {
                RuntimeSettings.persistError(TAG, "方法挂接失败：" + id + "，异常：" + error.getClass().getName(), error);
            }
        }
    }

    private static Class<?> findClass(ClassLoader loader, String name) {
        try {
            return Class.forName(name, false, loader);
        } catch (Throwable error) {
            return null;
        }
    }

    private static ClassLoader classLoaderFromContext(Object pluginContext) {
        Object value = readField(pluginContext, "classLoader");
        return value instanceof ClassLoader ? (ClassLoader) value : null;
    }

    private static Object readField(Object owner, String name) {
        if (owner == null) return null;
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (Throwable ignored) {
                // 继续检查父类；不同系统版本可能调整字段声明位置。
            }
        }
        return null;
    }

    private static int number(Object[] args, int index, int fallback) {
        if (index < 0 || index >= args.length || !(args[index] instanceof Number)) return fallback;
        return ((Number) args[index]).intValue();
    }

    private static boolean bool(Object[] args, int index, boolean fallback) {
        if (index < 0 || index >= args.length || !(args[index] instanceof Boolean)) return fallback;
        return (Boolean) args[index];
    }

    private static int findLastInt(Object[] args, int fallback) {
        for (int index = args.length - 1; index >= 0; index--) {
            if (args[index] instanceof Integer) return (Integer) args[index];
        }
        return fallback;
    }

    private static void safe(Action action) {
        if (!isModuleEnabled()) return;
        safeUnconditionally(action);
    }

    private static void safeUnconditionally(Action action) {
        try {
            action.run();
        } catch (Throwable error) {
            RuntimeSettings.persistError(TAG,
                    "运行时回调失败，已保留系统原始逻辑，异常：" + error.getClass().getName(), error);
        }
    }

    private static void flushMissingTargets() {
        String[] ids;
        synchronized (MISSING_TARGETS) {
            if (MISSING_TARGETS.isEmpty()) return;
            ids = MISSING_TARGETS.toArray(new String[0]);
            MISSING_TARGETS.clear();
        }
        RuntimeSettings.persistError(TAG,
                "目标结构缺失，相关功能已跳过：" + android.text.TextUtils.join(",", ids), null);
    }

    private interface Action {
        void run() throws Throwable;
    }

    /** 开关由 HyperIsland 的面板统一判定：人脸岛开启且引擎为原生视图。 */
    private static boolean isModuleEnabled() {
        try {
            return RuntimeSettings.moduleEnabled();
        } catch (Throwable error) {
            return false;
        }
    }
}
