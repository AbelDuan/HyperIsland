# 维护本 fork（上游更新 / 重新出包 / 排障）

本 fork = 上游 `1812z/HyperIsland` + 端侧 MiMo 引擎（玄戒 O3）。
所有改动集中在一个包 `io.github.hyperisland.mimo` 和四处接线，上游更新时按下面流程走即可。

## 0. 版本号策略：与上游完全一致

本 fork 的 `applicationId`、`namespace`、`appVersionName`、`appVersionCode` **整份等于上游**
`1812z/HyperIsland`，不带任何后缀。原因：上游一发包，版本号就会变，用一条命令就能确认自己是不是落后了。

自己的迭代记在 `forkPatch`（`android/gradle.properties`），不影响版本号：

```bash
./scripts/check-upstream.sh
# 本地  3.3.8(2026121001) · fork15 · io.github.hyperisland
# 上游  Release v3.3.8 (2026-12-17) · main 源码 3.3.7(2026120701)
# 上游头 c7021115 2026-12-12T14:54:57 readme
# 已与上游 Release 版本号一致，没有新的正式版需要合入。
```

- 上游的正式版本看 **GitHub Release 的 tag**（`v3.3.8` 的 APK 是 `versionName=3.3.8`、
  `versionCode=2026121001`）；上游 `main` 的 `gradle.properties` 有时会滞后（3.3.7），
  脚本同时显示两者，但以 Release tag 判定是否落后。
- 关于页显示成 `3.3.8(2026121001) · fork15`（`BuildConfig.FORK_PATCH`）。
- 出包时 `BUMP=1 ./scripts/build-fork.sh` 只把 `forkPatch` 加一，**不动** `appVersion*`。
- 合入上游后，`appVersionName/Code` 跟着上游一起变，`forkPatch` 继续累加，两边互不影响。
- 注意：把版本号降到上游值那一次安装，`versionCode` 比之前装的低，需要
  `pm install -r -d`（允许降级）；之后上游再涨版本就不会再遇到。

## 1. 同步上游

```bash
git remote add upstream https://github.com/1812z/HyperIsland   # 只需一次
git fetch upstream && git merge upstream/main
```

或在 GitHub 网页点 **Sync fork**。

### 会冲突的地方（都很小）

| 文件 | 冲突原因 | 处理 |
|---|---|---|
| `android/gradle.properties` | `appVersionName` 多了 `-mimo.N`、`appVersionCode` +N | 保留上游的新数值，再追加 `-mimo.N`（N 自己递增），code 再 +N |
| `android/app/src/main/resources/META-INF/xposed/scope.list` | 我们追加了 `com.xiaomi.aiservice` | 保留上游全部条目 + 保证 `com.xiaomi.aiservice` 在末尾 |
| `android/app/src/main/kotlin/.../mimo/*` | 上游没有，我们是新增 | 理论上不冲突 |
| `compose/data/ConfigSectionRegistry.kt`、`data/RemotePrefsRouting.kt` | 各多一行 `pref_ai_engine` | 保留我们的那一行 |
| `AiConfigPage.kt` / `AiConfigDialogs.kt` / 模板 `AINotificationIslandNotification.kt` | 我们的引擎分支插在原有代码里 | 冲突时以「上游结构 + 我们的分支」手工合并 |
| `scope.list` 里的 `miui.systemui.plugin` | 人脸岛的岛模板桥需要这个作用域 | 保留我们的条目 |
| `HyperIslandModule.kt` 的 `com.android.systemui` 分支 | 人脸岛引擎在这里二选一 | 保留 `FaceIslandHook` 判断 |
| `FaceUnlockIslandPage.kt` | 加了引擎 / 图案 / 宽度 / 保留设置 | 以上游 UI 结构为骨架重新挂我们的行 |
| `app/build.gradle.kts`、`proguard-rules.pro` | FaceManager 编译桩与人脸岛 keep 规则 | 保留我们的 task 与 keep 段 |

### 合并后必须核对

1. `scope.list` 里仍有 `com.xiaomi.aiservice`（丢了 worker 就不会加载）。
2. `HyperIslandModule.onPackageLoaded` 里仍有
   `MiMoProtocol.AI_SERVICE_PACKAGE -> MiMoWorker.install(param.defaultClassLoader)`。
3. `AiConfigSettings` 仍有 `engine` 字段，`pref_ai_engine` 仍在 `CORE_PREF_KEYS` 与 AI 分区 `exactKeys` 里。
4. 上游改了 AI 摘要的调用链（`fetchAiText` / `callAiApi`）时，把
   `if (config.engine == MiMoProtocol.ENGINE_LOCAL) return callLocalMiMo(...)` 重新挂到新的入口上。

## 2. 出包

```bash
export KEYSTORE_PATH=/root/.dsh/keystore/hyperisland-release.jks
export KEYSTORE_PASSWORD='<见本机 ~/.dsh/ACCOUNT.md>'
export KEY_ALIAS=hyperisland
export KEY_PASSWORD='<同上>'
BUMP=1 OUT_DIR=/sdcard/Download/DSH-Go/builds/HyperIsland ./scripts/build-fork.sh
```

脚本会：递增版本号 → Gradle `assembleReleaseFast` → `apksigner verify --print-certs`
（出现 `Android Debug` 直接判失败）→ 打印产物与 sha256。

签名约定与指纹见 [SIGNING.md](SIGNING.md)：**必须是同一把密钥**，否则无法覆盖安装。

## 3. 安装与验证

1. 安装（同签名直接覆盖）：
   `pm install -r <apk>`，或用文件管理器点安装。
2. LSPosed 作用域必须含：`系统界面`、`设置`、**`小米 AI 服务（com.xiaomi.aiservice）`**、`HyperIsland 自身`。
   作用域或模块 APK 变过之后要重启；普通软重启不动 lspd，得用 KSU 里「月虹」的过检测软重启。
3. 模块 → AI 摘要 → 推理引擎 → 端侧 MiMo → **测试连接**。

### 期望日志（logcat）

```
HyperIsland[MiMoWorker]: worker installed in AIService process
HyperIsland[MiMoWorker]: skip: process=com.xiaomi.aiservice:bert     ← 多进程保护
HyperIsland[MiMoBroker]: worker attached
HyperIsland[MiMoWorker]: attached to broker
HyperIsland[MiMoWorker]: LLMKit reflected                            ← 第一次真实请求
HyperIsland[MiMoWorker]: model ready (cold|warm)
HyperIsland[MiMoWorker]: Chat terminal … chars>0
```

## 4. 出问题先分层定位

| 症状 | 层 | 处理 |
|---|---|---|
| logcat 完全没有 `HyperIsland` 日志 | Xposed 没加载 | LSPosed 里把模块关→开；核对 `pm path` 与 `modules_config.db.apk_path`；无效则卸载重装（lspd 会静默跳过路径失效的模块） |
| 面板 `未连接 · worker-not-attached` | 会话层 | aiservice 进程没起来或 worker 没注册；broker 会 bind 一次拉起，等 5 s |
| `未连接 · bind-failed:…` | 权限/进程 | 检查 APK 是否声明了 `com.xiaomi.aiservice.permission.AI_ABILITY` |
| `error:init-failed:status=7,code=…` | 系统 SDK | aiservice 升级后类名/签名变了，看第 5 节 |
| `error:ClassNotFoundException / NoSuchMethod` | 系统 SDK | 同上，重新反编译 aiservice 核对 |
| `timeout` | 会话层 | worker 收到任务但没回；检查 `MSG_JOB` 分发与 reply 通道（本 fork 历史上踩过） |

> 通信方式（3.3.8 fork25 起，参考 LocalAiNotif-For-HyperOS）：
> - broker 的 provider `onCreate` 调 `grantUriPermission("com.xiaomi.aiservice",
>   "content://io.github.hyperisland.mimo/_mimo_visibility", FLAG_GRANT_READ_URI_PERMISSION)`
>   （manifest `<grant-uri-permission android:path="/_mimo_visibility"/>`），解除 Android 11+
>   包可见性过滤，aiservice 才能解析模块 provider。
> - 任务队列在 broker 进程内（内存）。worker 通过 `ContentResolver.call` 的 `claim` / `complete`
>   / `workerStatus` 领取与回填；租约 25s（`KEY_TOKEN`），旧 worker 的结果会被拒。
> - 唤醒：broker `bindService(LLMManagerService)`，Intent 的 data 每次唯一
>   （`hyperisland-mimo://bind/<nanoTime>`；同 filter key 会复用 binder=null 的旧 IntentBindRecord，
>   只回调 onNullBinding 不再调 onBind）。worker hook `onBind(Intent)` 后 20s 内轮询 claim。
> - worker 进程被杀（umms）：`onServiceDisconnected` 把 RUNNING 退回 PENDING 并重新 bind；
>   broker 等待期间保持绑定 15s。
> - 新增反射点：`com.xiaomi.aiservice.llmmanager.LLMManagerService#onBind(Intent)`。
> - 4.2.19（2026-12-21）反射点与 4.2.17 相同。

## 5. aiservice 升级后的核对方式（当前基线 4.2.19）

需要的反射点（全部在 `MiMoWorker` 里）：

```
com.xiaomi.taiyi.sdk.base.data.AIHost(String,String,String)
com.xiaomi.taiyi.sdk.llm.data.TaskProtocol#setSwitch/setRetry/setAppMode/setPriority/setSync
                                        #setDuration/setFrequency/setVolume/setMaxRetryNum
                                        #setRetryInterval/setTimeout/setLevel/setMethod
com.xiaomi.taiyi.sdk.llm.data.LLMSettings(AIHost,TaskProtocol,Integer,String)
com.xiaomi.taiyi.sdk.llm.api.LLMKit(Context)#build/init/postChat/cancel
com.xiaomi.taiyi.sdk.llm.data.ChatRequest(String,List,List,double,Integer,boolean,boolean)
com.xiaomi.taiyi.sdk.llm.data.ChatRequest$Message(String,String)
com.xiaomi.taiyi.sdk.llm.api.TaskCallback#onChange(TaskResponse)
TaskResponse#getStatus/getCode/isComplete/isOK/getResponse
  └ getResponse().getBody().getString("ans","") / getInt("status","code") / getSpecCode()
com.xiaomi.taiyi.sdk.llm.data.LLMTask#setCallback$llm_release
```

核对方法：

```bash
pm path com.xiaomi.aiservice            # 拿 base.apk
adb pull <base.apk>                     # 或 root 直接 cp
jadx --no-res -d out base.apk           # 反编译
grep -r "class LLMKit" out/sources/com/xiaomi/taiyi/sdk/llm/api/
strings -a classes.dex | grep mimo_lora_offline_xiaoai   # API 名是否还在
```

模型文件位置（确认端侧模型仍在）：
`/data/user_de/0/com.xiaomi.aiservice/taiyi/model/model_mimo_lora_offline_xiaoai_o3/`

## 6. 已知限制

- 端侧 MiMo 是 ~2B 级离线 LoRA：短中文摘要稳，长文/复杂指令一般。
- 单实例、串行；冷启动首次请求要等模型加载（本地引擎超时下限 8 s）。
- provider `io.github.hyperisland.mimo` 必须 `exported=true`（SystemUI 是独立 uid），只回模型输出。
- 反射依赖 aiservice 内部实现，属“跟随版本”的能力，不保证跨大版本。

## 7. 发布与验证记录

| 版本 | 日期 | 说明 |
|---|---|---|
| `3.3.7-mimo.1` | 2026-12-11 | 端侧 MiMo 引擎首次接入（debug 签名，已废弃） |
| `3.3.7-mimo.5` | 2026-12-11 | 首个 R8 正式版 + 正式签名 `55da…054f` |
| `3.3.7-mimo.6` | 2026-12-12 | 修复「图标和文字挤在同一侧、另一侧空白」：右栏空文本回退应用名，仍为空则不下发右栏组件 |
| `3.3.7-mimo.7` | 2026-12-12 | 人脸解锁岛换成 SuperIsland 原生视图引擎（默认 `native_super`），新增 `miui.systemui.plugin` 作用域、FaceManager 编译桩、Lottie 资源与整套 keep 规则 |
| `3.3.7-mimo.8` | 2026-12-12 | 面板收缩为「磨砂超级岛」：呈现固定 `super_only`、材质固定 `light_frost`，移除中岛尺寸 / 材质 / 锁头 / 收起时机等调了没反应的项 |
| `3.3.7-mimo.10` | 2026-12-12 | 修 `onPackageLoaded` 重入导致的 `init failed`（`defaultClassLoader` 为 null）；`HookRegistrar` 按类加载器加注册幂等 |
| `3.3.7-mimo.14` | 2026-12-12 | 重入修复定稿；MiMo attach 失败日志带异常消息，便于定位。实机验证 `onInit failed` 计数 0 |
| `3.3.8-fork15` | 2026-12-21 | 同步上游 3.3.8（代码基线 c7021115，与上游 main 一致）；版本号与上游 Release APK 对齐为 `3.3.8(2026121001)`；解锁岛新增「解锁岛样式」选项：默认保留模块原版，`磨砂超级岛（本 fork）` 为新增独立选项 |
| `3.3.8-fork16` | 2026-12-21 | `FaceIslandHostView` 左右对调：左侧面部扫描动画、右侧锁头（识别成功开锁），对齐用户记忆中的 SuperIsland 呈现 |

`3.3.7-mimo.14` 实机验证（同机）：

- `3.3.7-mimo.14` / `2026120715`，APK 9.98 MB，正式签名 `55da…054f`；
- SystemUI 冷启动后 `logcat | grep -c "onInit failed"` = **0**（修复前每次必现）；
- 人脸岛走原生引擎：`dumpsys activity providers` 与窗口日志可见 `SuperIslandNativeFace` / `FaceIslandHostView`。

`3.3.7-mimo.6` 实机验证（2608BPX34X / HyperOS OS4.0.32 / aiservice 4.2.17）：

- APK 9.06 MB，`versionCode 2026120707`，`CN=HyperIsland` 正式签名；
- 已安装包与本地产物的 `classes.dex`、`AndroidManifest.xml` SHA-256 一致；
- 模块成功注入 SystemUI：`grep -c hyperisland /proc/$(pidof com.android.systemui)/maps` = 2。

### 安装后的固定动作（必做）

`pm install` 会换 `/data/app/~~xxx` 目录，而 lspd 的 `modules_config.db.apk_path` 不会自动更新，
模块会被**静默跳过**（管理器开关正常、作用域全勾、logcat 一条日志都没有）。实测有效顺序：

1. 安装 APK；
2. LSPosed 管理器 → 模块 → HyperIsland → **「启用模块」关一次再打开**（这一步会重写 DB 行，实测 DB 里的路径随即变成新路径）；
3. `killall com.android.systemui`（或 `am force-stop`），让新代码进新进程；
4. 校验：`/proc/$(pidof com.android.systemui)/maps` 命中数 > 0；面板里端侧状态显示 `worker 已就绪`。

> 复制 APK 回旧路径、直接改 `/data/adb` 都验证过不可行（前者会被包管理器破坏，后者属禁改区）；普通软重启不动 lspd，只有「月虹」的过检测软重启能重扫。

## 8. 上游同步脚本

```bash
./scripts/sync-upstream.sh          # fetch + merge upstream/main，并自动核对 6 处关键接线
```

脚本会在合并后检查：作用域是否含 `com.xiaomi.aiservice`、`MiMoWorker` 分发、`pref_ai_engine` 的三处登记、
AI 模板的端侧分支、渲染器的空右栏处理，最后打印当前版本号提醒出包。

## 9. 人脸解锁岛（移植自 SuperIsland）

完整说明见 [FACE_ISLAND.md](FACE_ISLAND.md)。要点：

- 两套解锁岛在 panel 的「解锁岛样式」二选一：`pref_face_unlock_island_engine` = `classic`（**默认**，模块原版）或 `native_super`（本 fork 的磨砂超级岛，视图级实现）。
- 原生引擎的代码在 `com.android.systemui.faceisland`、`miui.systemui.dynamicisland.faceisland`、
  `com.leon.superisland`（只取需要的几个类）以及 `io.github.hyperisland.faceisland` 适配层。
- 面板只暴露**磨砂超级岛**：呈现方式固定 `super_only`、材质固定 `light_frost`，
  中岛尺寸 / 深色背景 / 锁头样式 / 指纹隐藏都在 `FaceIslandPrefs` 里写死，不再出现在 UI。
- 只从 SuperIsland 同步人脸岛相关路径：`./scripts/sync-superisland.sh`（会自动重打
  `RuntimeSettings` 与 `HookRegistrar` 的两处补丁）。
- 生效前提：LSPosed 作用域里勾上 `miui.systemui.plugin`；改完设置要重启 SystemUI。
