# 人脸解锁岛：从 SuperIsland 移植

> 2026-12-12 建立，2026-12-21 调整为可选项。HyperIsland 自带的「通知 + 岛模板」解锁岛保持不变，
> 本 fork 把 [Tiamo-wow/SuperIsland](https://github.com/Tiamo-wow/SuperIsland) 的视图级实现
> 作为解锁岛设置里一个新的独立选项「磨砂超级岛（本 fork）」，默认仍走模块原版。
> 本 fork 从 SuperIsland 0.7.0（内部版本 12，MIT）取代码。

## 两套解锁岛（解锁岛设置里的「解锁岛样式」选项）

| 选项 | 实现 | 开关值 |
| --- | --- | --- |
| 模块原版（**默认**） | HyperIsland 自带的解锁岛：发一条焦点通知，用岛模板画锁形→扫描→成功 | `classic` |
| 磨砂超级岛（本 fork） | 直接挂 SystemUI 的解锁视图，在锁屏上画磨砂超级岛动画 | `native_super` |

键：`pref_face_unlock_island_engine`（面板「解锁岛样式」）。
没有显式选择时按 `classic` 处理，**模块自带的解锁岛原样保留**；选择「磨砂超级岛」后才走
SuperIsland 的视图级实现。
总开关仍是 `pref_face_unlock_island`，两套互斥：走磨砂超级岛时不注册
`FaceUnlockStateHook` / `KeyguardUnlockStateHook`，避免两套同时在锁屏上抢焦点。

### 磨砂超级岛的左右构成（`FaceIslandHostView`）

- **左侧**：面部扫描 / 结果动画（`SIDE_FACE`，绿色光感扫描环；成功图案为笑脸 / 对勾 / 动态光环）。
- **右侧**：锁头（`SIDE_LOCK`）；识别期间保持闭合，识别成功后按 `shackleAngle` 打开锁梁。
- 小岛（`small=true`）沿用单槽，只画左侧动画。
- 这一左右顺序在 2026-12-21 fork16 已与用户记忆中 SuperIsland 的呈现对齐（原先继承自 SuperIsland 0.7.0 的锁左 / 脸右已对调）。

## 新增源码目录

```
android/app/src/main/java/
  com/android/systemui/faceisland/              83 个文件（原样，包名不改）
  miui/systemui/dynamicisland/faceisland/        6 个文件（岛模板桥、退场）
  com/leon/superisland/module/                   运行时设置、日志、HookRegistrar、宽度计算
  com/leon/superisland/settings/                 模式枚举常量（6 个，纯常量类）
  com/leon/superisland/preview/                  设置页预览协议（仅常量）
  com/leon/superisland/applock/                  应用锁消息协议（人脸岛的视图代码引用）
  com/leon/superisland/compatibility/            目标结构检查
android/app/src/main/res/raw/loop_face_ring.json、loop_fingerprint.json
android/compile-stubs/android/hardware/face/FaceManager.java   （编译桩，不进 APK）
android/app/src/main/kotlin/io/github/hyperisland/faceisland/
  FaceIslandPrefs.kt   把 HyperIsland 配置包装成 SharedPreferences
  FaceIslandHook.kt    模块入口上的接线
```

包名保持原样（`com.android.systemui.faceisland` 等）是为了让移植文件一行不用改；
这些类只是本模块自己的类，不会与系统同名类冲突（类加载器不同，且系统类优先）。

## 配置怎么走

SuperIsland 原本读独立的 `super_island_settings` 远程偏好。移植后
`FaceIslandPrefs` 把它的 **原始键名**翻译成本模块的键，于是 83 个文件不用改。

面板只暴露**磨砂超级岛**这一种形态，其余维度在适配层写死，避免出现调了也不生效的开关：

| SuperIsland 键 | 取值来源 |
| --- | --- |
| `module_enabled` / `lockscreen_enabled` | `pref_face_unlock_island` + 引擎判定 |
| `face_animation_mode` | 固定 `super_only`（不铺中岛） |
| `island_material_style` | 固定 `light_frost`（磨砂，不用半透明玻璃） |
| `island_material_background_mode` | 固定 `light` |
| `lock_style` / `middle_island_scale_percent` | 固定经典锁头 / 100%（中岛不显示） |
| `lockscreen_collapse_mode` | 固定 `after_desktop`（进桌面后收） |
| `success_glyph_mode` | `pref_face_unlock_island_native_glyph`（笑脸 / 对勾 / 光环） |
| `super_island_width_percent` | `pref_face_unlock_island_native_width_percent` |
| `super_island_desktop_exit_hold_ms` | `pref_face_unlock_island_native_desktop_hold_ms` |
| `super_island_fingerprint_island_hidden` | 固定 false |
| `diagnostic_enabled` | `pref_debug_log` |

应用锁（安全中心）、PIN 键盘类开关固定关闭 —— 这部分不在移植范围。

## 入口与作用域

- `HyperIslandModule.onPackageLoaded`：`com.android.systemui` 与 `miui.systemui.plugin`
  两个进程，`FaceIslandHook.install()` → `HookRegistrar.register()`。
- `resources/META-INF/xposed/scope.list` 已加入 **`miui.systemui.plugin`**。
  升级后要在 LSPosed 里给 HyperIsland 勾上「系统界面插件」，否则岛模板桥不生效
  （多数机型插件由 SystemUI 以 ClassLoader 载入，`HookRegistrar.registerPluginLoaderHooks`
  会自动补上；独立进程机型必须勾选）。
- 插件在 SystemUI 进程内载入时，`PluginInstance$PluginFactory.createPluginContext` /
  `PluginInstance.loadPlugin` 会被 hook，从插件的 ClassLoader 再注册一次。

## 构建要点

- `android.hardware.face.FaceManager` 是隐藏类：`app/build.gradle.kts` 里
  `compileFaceApiStubs` + `faceApiStubsJar` 只做 compileOnly，不进 APK。
- `proguard-rules.pro` 对 `com.android.systemui.faceisland.**`、
  `miui.systemui.dynamicisland.faceisland.**`、`com.leon.superisland.**`、
  `io.github.hyperisland.faceisland.**` 全部 keep：入口大量反射按类名/方法名定位，
  R8 改名就挂。
- `res/raw/keep.xml` 已把两个 Lottie 文件加入 `tools:keep`，避免资源压缩裁掉
  （循环光环靠 `getIdentifier(name, "raw", 包名)` 运行时取，名字不是编译期常量）。

## 已知坑：包加载回调会被重入

`onPackageLoaded` 不是一次性的。别的模块在这个回调里调 `createPackageContext`
会让 LSPosed 在 `LoadedApk` 还没挂好 ClassLoader 时**再回调一次**，
那时 `PackageLoadedParam.getDefaultClassLoader()` 返回 null，Kotlin 侧读它直接抛
`NullPointerException: getDefaultClassLoader(...) must not be null`。

现场：本机 `com.abel.os4freeformx` 的 `AppCtx.fixPackage` → `createPackageContext`
→ `LoadedApk.<init>` → `callOnPackageLoaded`，于是 HyperIsland 的每个子 Hook 都在重入里炸一遍。

修法（已落地）：

1. `io.github.hyperisland.xposed.utils.ParamCompat`（Java）读类加载器，null 如实返回；
   Kotlin 的 `param.defaultClassLoader` 会插非空断言，不能在 Kotlin 里直接读。
2. `HyperIslandModule.onPackageLoaded` 入口判断为 null 就跳过本次回调，等类加载器就绪后的
   那次正常回调再装 hook。
3. `HookRegistrar` 对同一个 SystemUI ClassLoader 只注册一次，重入不会重复挂接。

## 与上游同步

SuperIsland 更新时，重取这些路径并覆盖本地同名文件，然后重新适配：

1. `app/src/main/java/com/android/systemui/faceisland/`
2. `app/src/main/java/miui/systemui/dynamicisland/faceisland/`
3. `app/src/main/java/com/leon/superisland/{module,settings,preview,applock,compatibility}/`
   中本仓库已有同名文件的那几个（**不要**整目录覆盖：`module/` 里还混着
   pinGlass / pinSwipe / pinLayout / wallpaperBlur / applock 的注册器，不属于本分支）
4. `app/src/main/res/raw/*.json`
5. `compile-stubs/`

覆盖后要重新打的补丁（固定几处）：

- `com/leon/superisland/module/RuntimeSettings.java`：
  `SharedPreferences preferences = FaceIslandPrefs.get();`（5 处）
- `com/leon/superisland/module/HookRegistrar.java`：
  `public final class`、`public static void register(...)`、
  `isModuleEnabled()` 改为 `RuntimeSettings.moduleEnabled()`
- `FaceIslandPrefs.kt` 的键映射表（若上游新增设置项，在这里补一行）

`scripts/sync-superisland.sh` 会按上面的清单拉取并重新应用这几处补丁。

## 排障

| 现象 | 检查 |
| --- | --- |
| 面板没有新选项 | 装的 APK 版本号是否为 `-mimo.7` 及以上 |
| 锁屏仍是模块原版解锁岛 | `pref_face_unlock_island_engine` 是否为 `native_super`（面板「解锁岛样式」选「磨砂超级岛」）；改完要重启 SystemUI |
| 完全没有解锁动画 | `logcat -s HyperIsland[FaceIsland]` 是否有 `native engine registered`；LSPosed 里 `miui.systemui.plugin` 是否勾选 |
| 只有扫描没有成功图案 | 安全中心的图案素材读不到时走内置绘制，属正常；检查 `pref_face_unlock_island_native_glyph` |
| 解锁后岛不收 | `pref_face_unlock_island_native_collapse`（进桌面后 / 出结果后）与保留时长 |
| 模块整体没注入 | `pm path` 与 `modules_config.db` 的 `apk_path` 是否一致（见 MAINTAINING-FORK.md） |
| SystemUI 启动报 `HyperIsland[Performance] init failed` | 包加载回调被重入、`defaultClassLoader` 为 null，见上文「已知坑」；`3.3.7-mimo.10` 起已修 |
| `MiMoWorker: Unknown authority io.github.hyperisland.mimo` | 已在 3.3.8 fork17 修复：包可见性过滤导致 aiservice 访问不到模块 provider，注册改为 broker bindService + worker hook `LLMManagerService.onBind`（详见 `MIMO_LOCAL_ENGINE.md`） |
