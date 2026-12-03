# Bark 版本构建与发布

当前版本为 **iForwarder 3.2.1-bark.36，versionCode 36，最低 Android 6.0**。正式包名为 `com.lanbing.smsforwarder.bark`，沿用原 Bark 永久签名。

## 发布本次已签名版本

交付目录包含正式签名 APK、源码包和验证记录，不需要先配置 GitHub Actions Secrets 或重新运行构建。源码上传和 Release 附件上传是两个步骤。

1. 在 GitHub Desktop 中选择 `thelemonsoap/smsforwarder-ToBark`，核对当前分支和 Changes。本机通常位于 `/Users/lemo/Documents/GitHub/smsforwarder-ToBark`。
2. 确认 `gradle.properties` 为下方版本，提交本次源码与文档，提交说明可填写 `发布 v3.2.1：接收文件直接打开与快速来电提醒`，然后点击 **Push origin**。
3. 打开 [创建 Release](https://github.com/thelemonsoap/smsforwarder-ToBark/releases/new)，创建标签 **`v3.2.1-bark.36`**。Target 选择刚上传的源码提交；如果选 `main`，确认它的最新提交正是本次提交。
4. 标题填写 **iForwarder 3.2.1 · 接收文件直接打开与快速来电提醒**。Description 复制 [本版发布说明](docs/releases/v3.2.1-bark.36.md) 的内容。
5. 上传本次交付目录中整理的正式 APK、源码包、`SHA256SUMS.txt`、`release-metadata.json`、`INSTALL.txt` 和 `VALIDATION.txt`，可同时附上完整交付包与原生验证记录。检查上传完成后点击 **Publish release**。需要先预览时可以保存草稿。
6. 打开公开发布页，确认 APK 可以下载，版本号正确，并用附件的 SHA-256 核对下载文件。

`release-artifacts/` 已被 Git 忽略，专门放待上传附件。APK 不随源码 Commit 上传；GitHub 会根据版本标签自动生成对应的 Source code 压缩包。未签名 APK、签名备份、`.jks`、`bark-signing.properties` 和密码文件均不上传。

首次从 2.9.8 升级并选择加密时，需要让 Android 与 iPhone Bark 配置同一 AES256 / GCM 密钥。加密模式缺少密钥的通道会停止发送；不加密需在通道设置主动确认风险。已经在 3.0.0 配置的密钥继续沿用。LocalSend 已与官方 1.19.0 CLI 做本机双向互通；真实手机安装、不同文件提供器和 iPhone 联调尚未执行，发布说明中保留此验证范围。

## 版本和附件核对

版本只在根目录 `gradle.properties` 中维护：

```properties
barkVersionName=3.2.1
barkVersionCode=36
```

该配置生成 `3.2.1-bark.36`。后续内部版本号必须比已发布版本更大，并同步更新 README 与版本说明。标签必须指向实际生成 APK 的源码；不得把旧 APK 附加到修改了应用代码的新版本标签上。

本次本地交付 APK：`iForwarder-3.2.1-bark.36.apk`。GitHub Actions 当前沿用 `smsforwarder-版本号` 的产物文件名；文件名不影响应用显示名称和覆盖升级。

```text
APK SHA-256:
以本次交付目录中的 SHA256SUMS.txt 为准，不沿用旧版本 APK 的散列值。

原 Bark 签名证书 SHA-256:
e7c52e6d0ff2e04c8fe05c691a72f9548b934ee4c2b9f91a0f7b91d3a8d3f039
```

原证书指纹是公开信息，用于核对覆盖升级身份；它不包含签名私钥。此签名与上游普通版不同。

Mac 上进入下载附件所在目录后核对：

```bash
shasum -a 256 -c SHA256SUMS.txt
```

## 后续使用 GitHub Actions 构建

只有需要 GitHub 自动构建时，才在仓库 **Settings → Secrets and variables → Actions** 中配置原 Bark 签名：

| Secret | 内容 |
| --- | --- |
| `KEYSTORE_BASE64` | 原 `.jks` 文件的 Base64 文本 |
| `KEYSTORE_PASSWORD` | 原签名备份中的 `storePassword` |
| `KEY_ALIAS` | 原签名备份中的 `keyAlias` |
| `KEY_PASSWORD` | 原签名备份中的 `keyPassword` |

Base64 不是加密。密钥内容只放到 Secrets；签名备份与密码文件保留在本机。工作流会核对原签名，缺失或不匹配时停止。

1. 先 Commit、Push 对应版本的源码。
2. 打开 **Actions → Build signed Bark APK → Run workflow**，选择对应源码所在分支。
3. 工作流运行发布校验工具测试和应用单元测试，再恢复临时原签名、构建并校验正式 APK。
4. 下载本次运行的 `smsforwarder-3.2.1-bark.36` 构建产物，解压出 APK、SHA256SUMS.txt、release-metadata.json，然后按上面的步骤手动创建 Release。

Actions 新构建包的文件 SHA-256 可能与本地包不同，使用该次构建产物自己的校验文件。应用包名、版本和原签名必须一致。

现有工作流只构建和校验，不自动创建公开 Release。**Build signed Bark APK (legacy entry point)** 转到同一正式构建；**Android Build** 是独立测试包，不用于覆盖正式版。线上构建是否通过，以 GitHub 实际运行结果为准。

## 本地构建

使用 JDK 17、项目自带 Gradle Wrapper 8.4 和 Android SDK 34。恢复自己保管的原 `bark-signing.properties` 与 `signing/smsforwarder-bark.jks` 后运行：

```bash
bash ./gradlew :app:testDebugUnitTest :app:lintBark :app:assembleBark
```

也可以用 `KEYSTORE_FILE`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD` 环境变量提供同一原签名。构建后使用 Python 3.9 或以上版本执行：

```bash
python3 .github/scripts/bark_release.py verify-apk
```

校验工具从 `ANDROID_SDK_ROOT` 或 `ANDROID_HOME` 查找 SDK，核对包名、版本、非调试属性和原签名，将 APK 及校验文件输出到 `release-artifacts/`。建议在干净的附件目录执行，避免混入其他版本。

没有原签名时，可以显式运行 `:app:assembleBark -PunsignedBark` 生成待签名包；未签名包不能用于正式发布。`:app:assembleDebug` 生成包名为 `com.lanbing.smsforwarder.bark.preview` 的独立测试版，也不能覆盖旧正式版。
