# 端侧 MiMo（玄戒 O3）AI 摘要引擎

本分支给 AI 通知摘要增加了一个**不联网**的推理后端：直接调用 HyperOS 4 在玄戒设备上自带的端侧模型
（小米 AI 服务里的 MiMo LoRA，API 名 `mimo_lora_offline_xiaoai`）。选中后不需要填 URL、API Key、
模型名，也不需要代理和额度。

## 使用

1. LSPosed 里给 HyperIsland 勾选作用域时，**额外勾上「小米 AI 服务」（`com.xiaomi.aiservice`）**，
   然后重启一次（作用域变化必须重启才生效）。
2. 打开 设置 → AI 摘要 → 推理引擎 → 选「端侧 MiMo（玄戒）」。
3. 回到页面底部先点「测试连接」。返回一段模型输出即通路正常；否则看下面的排查。

> 端侧模型只存在于玄戒（XRING）平台的 HyperOS 4 机型上，其他设备选了这个引擎会一直回退到默认文本。

## 结构

```
SystemUI 进程（Hook）
  AINotificationIslandNotification
      └─ MiMoClient.generate()  ── content://io.github.hyperisland.mimo ──┐
                                                                          │
模块 App 进程                                                              │
  MiMoBrokerProvider ──> MiMoBroker（排队 / 超时 / 回传）  <──────────────┘
                                                                          │
小米 AI 服务进程（com.xiaomi.aiservice，Xposed 注入）                       │
  MiMoWorker ── 反射 com.xiaomi.taiyi.sdk.llm.api.LLMKit ──> 端侧 MiMo ───┘
```

- `MiMoProtocol`：三端共用的方法名、Bundle 键、超时与 token 上限。
- `MiMoWorker`：只在 `com.xiaomi.aiservice` 主进程安装（`HyperIslandModule.onPackageLoaded` 分发）。
  用 AI 服务自己的 ClassLoader 反射 `LLMKit`，先 `init` 再 `postChat`，回调里取 `getBody().getString("ans")`。
- `MiMoBroker` / `MiMoBrokerProvider`：模块 App 内的中转站。worker 启动后把 `Messenger` 注册进来，
  SystemUI 的请求在这里排队、计时、回传。
- `MiMoClient`：SystemUI 侧唯一入口，失败一律返回 `null`，由模板回退到原始通知文本。

## 为什么不在 SystemUI 里直接调

`com.xiaomi.aiservice` 的 LLMManagerService 声明了 `AI_ABILITY` 权限，服务端还会校验
`ai_app_code`（AES 加密的「包名 + 签名哈希」）。直接调要么需要系统签名，要么需要伪造 appCode 并加载
对方 13 MB 的私有 SDK。把调用放进 AI 服务进程内侧则完全绕开这两件事，也不依赖密钥。

## 参数约定

| 项 | 取值 |
|---|---|
| API | `mimo_lora_offline_xiaoai` |
| 消息 | 单条 `user`；system 规则拼进正文（离线模型不吃 system 角色） |
| maxTokens | 16–512，摘要场景用 32–160 |
| temperature | 沿用设置页滑杆（默认 0.1） |
| 超时 | 本地引擎至少 8 s（冷启动要等模型加载），上限 90 s |
| 并发 | 模型单实例，worker 内串行 |

## 排查

- 设置页「测试连接」返回「端侧模型未就绪」：作用域没勾 `com.xiaomi.aiservice`，或没重启。
- logcat：
  - `HyperIsland[MiMoWorker]`：`worker installed` / `LLMKit reflected` / `model ready (cold|warm)`；
  - `HyperIsland[MiMoBroker]`：`worker attached`；
  - 失败时会打印 `job failed — <类型>: <信息>`（如 `init-failed:status=7,code=-1`）。
- AI 服务进程没起来时，broker 会绑定一次 `LLMManagerService` 把进程拉起，再等 worker 注册（最多 5 s）。
- 通信方向（3.3.8 fork17 起）：broker（模块 App）每次发任务前 `bindService(LLMManagerService)`，
  Intent 的 `KEY_REPLY` 里带 broker 的 `Messenger`；注入在 aiservice 的 worker hook 了
  `LLMManagerService.onBind(Intent)`，拿到通道后用 `MSG_ATTACH_ACK` 的 `Message.replyTo`
  把 worker 的 `Messenger` 回给 broker。worker 不再反向连 broker。
  - 不能走 ContentProvider：Android 11+ 包可见性过滤让 `com.xiaomi.aiservice`（`<queries>`
    只有自家与 aicr）抛 `Unknown authority io.github.hyperisland.mimo`。
  - 也不要让 worker 广播唤醒模块进程：MIUI 的 umms 会频繁回收空闲的模块进程，worker 主动连
    会造成「进程被拉起→被杀→再拉起」的循环。
  - 每次 bind 的 Intent 要带**唯一的 data URI**（`hyperisland-mimo://bind/<nanoTime>`）：
    AMS 按 Intent filter key 缓存 IntentBindRecord，同 key 的旧记录（received=true、binder 已
    随服务进程死亡变成 null）不会再次触发服务 onBind，broker 只会收到 onNullBinding。
- broker 的 `generate` 遇到 worker 进程已死（旧 Messenger 的 `isBinderAlive` 可能仍是 true，
  发送才抛 `DeadObjectException`）会清掉 `worker` 重新 `bindService` 并重发一次，对上层透明。
- 建议把 `com.xiaomi.aiservice` 加电池白名单：`dumpsys deviceidle whitelist +com.xiaomi.aiservice`
  （内存紧时 umms 会把 aiservice 和模块进程一起回收）。

## 已知限制

- 模型是 ~2B 级离线 LoRA，短中文摘要稳；长文、复杂指令质量一般。
- 小米 AI 服务升级可能改内部类名或构造签名，升级后先跑一次「测试连接」。
- provider 需要 `exported=true` 才能被 SystemUI 调用，authority 固定 `io.github.hyperisland.mimo`，
  只会返回模型输出。
