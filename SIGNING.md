# 发布签名（本 fork 固定使用同一把密钥）

本 fork 的 APK **不使用 debug 签名**。所有构建（本地与 CI）都必须用同一把正式密钥，
否则无法覆盖安装、LSPosed 也会把新旧包当成不同模块。

## 密钥指纹（用于核对是不是同一把）

```
Owner      : CN=HyperIsland, OU=HyperIsland Module, O=AbelDuan, L=Shanghai, ST=Shanghai, C=CN
Alias      : hyperisland
算法        : RSA 4096 / SHA384withRSA
有效期      : 100 年（至 2126-11）
证书 SHA-256: 55da93419d7dd03fac20124a4922359e9d18901acb12753259a59e6b022a054f
证书 SHA-1  : e423b5d00a05cb428e4bb2ab0781aa0b9e933857
```

密钥库文件不在仓库里（`.gitignore` 已排除 `keystore.properties` / `*.jks`）。
本机位置：`~/.dsh/keystore/hyperisland-release.jks`（权限 600），密码单独保存在本机凭证文件里。

## 构建方式

`android/app/build.gradle.kts` 的 `signingConfigs.release` 已经支持两种来源，按优先级：

1. 环境变量（推荐，CI 与本机都用这个）：

```bash
export KEYSTORE_PATH=/absolute/path/hyperisland-release.jks
export KEYSTORE_PASSWORD='<store password>'
export KEY_ALIAS=hyperisland
export KEY_PASSWORD='<key password>'
```

2. `android/keystore.properties`（仅本机临时用，不要提交）：

```properties
storeFile=/absolute/path/hyperisland-release.jks
storePassword=<store password>
keyAlias=hyperisland
keyPassword=<key password>
```

然后：

```bash
./android/gradlew -p android :app:assembleReleaseFast   # 不跑 R8，日常自测
./android/gradlew -p android :app:assembleRelease       # 正式发布（R8 + 资源压缩）
```

产物：`build/app/outputs/apk/releaseFast/app-releaseFast.apk`。
没配签名时 Gradle 会回退到 debug 签名——**发布前务必用下面的命令核对，DN 里出现 `Android Debug` 就是错的**：

```bash
apksigner verify --print-certs app-releaseFast.apk | head -3
```

## 版本号约定

`android/gradle.properties`：

- `appVersionName=3.3.7-mimo.N` —— 上游版本 + 本 fork 的功能后缀与递增号；
- `appVersionCode` —— 上游值 + N，保证能直接覆盖安装。

合并上游新版本时：保留上游的 `appVersionName`/`appVersionCode` 数值，再把 `-mimo.N` 后缀和自己的
递增号加回去即可（只有这两行会冲突）。
