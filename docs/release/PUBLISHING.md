# 发布与构建溯源操作手册 / Release & Attested Publishing Guide

[发布资料总索引](README.md) · [文档中心](../README.md) · [安装与升级](../INSTALLATION.md) · [贡献指南](../../CONTRIBUTING.md)

本手册面向项目维护者，记录当前推荐的 **TS3 Mobile 端到端发版流程**：在 GitHub Actions 受保护环境中从公开源码构建、签名、校验并签发构建溯源证明（GitHub Artifact Attestation / SLSA Build Provenance），生成 **Draft Release** 后完成真机验收再正式公开。

This guide documents the current maintainer workflow for cutting a TS3 Mobile release: building, signing, verifying, and attesting release assets inside a protected GitHub Actions environment, validating the exact signed APK on a physical device from the **Draft Release**, and publishing only after all gates pass.

> **安全与隐私底线 / Security Rules**
> - 切勿将 keystore 文件、本机 keystore 路径、密钥别名、口令、未发布 APK、`mapping.txt` 或真实服务器地址写入代码、文档、提交记录或公开日志。
> - 正式包必须保持应用 ID `io.github.ts3mobile.app` 与历史社区签名证书连续性（`tools/package_release.py` 默认强制校验公开证书 SHA-256，防止误用其他开发密钥导致现有用户无法覆盖升级）。
> - 切勿覆盖已公开 Release 的资产；发现问题应递增 `versionCode` 发布修复版本。

---

## 1. 一次性配置受保护发布环境 / One-Time GitHub Environment Setup

只需在仓库首次启用 CI 正式发布时配置一次：

1. 打开仓库 **Settings → Environments**，创建名为 `release` 的 Environment。
2. 建议在 `release` Environment 中启用保护规则：
   - **Required reviewers**：添加维护者账号（触发发版后需人工审批才允许读取签名密钥）。
   - **Deployment branches and tags**：按需限制为受保护分支或 `v*` 标签。
3. 在 `release` Environment 中配置以下 4 个 **Environment Secrets**（不要设为全局公开变量）：

| Secret 名称 | 说明 |
| --- | --- |
| `TS3_SIGNING_KEYSTORE_BASE64` | 历史社区签名 keystore 的 Base64 编码内容（macOS 可用 `base64 -i /path/to/release.keystore \| pbcopy` 生成） |
| `TS3_SIGNING_KEY_ALIAS` | keystore 中对应的密钥别名 |
| `TS3_SIGNING_STORE_PASSWORD` | keystore 密码 |
| `TS3_SIGNING_KEY_PASSWORD` | 密钥密码 |

---

## 2. 冻结源码与发布前准备 / Freeze Source & Pre-Release Checklist

1. 在发布分支上确认所有目标功能、修复与测试已合入，且 `app/build.gradle.kts` 中：
   - `applicationId` 仍为 `io.github.ts3mobile.app`；
   - `versionCode` 严格大于上一个已分发版本；
   - `versionName` 为目标版本号（例如 `1.6.0` 或 `1.6.0-rc.1`）。
2. 同步更新双语文档与发布说明：
   - `CHANGELOG.md`
   - `README.md`、`README_ZH.md`、`docs/INSTALLATION.md`、`docs/release/README.md`
   - 新增 `docs/release/<version>/RELEASE_NOTES.md` 与 `docs/release/<version>/RELEASE_NOTES_ZH.md`（GitHub Release 正文遵循 [RELEASE_NOTES_TEMPLATE.md](RELEASE_NOTES_TEMPLATE.md) 的 `<!-- lang:en -->` / `<!-- lang:zh -->` 双语结构，以便应用内 **检查更新** 按系统语言渲染）。
3. 通过 PR 合并至 `main`，确认主干上的 [Android CI](../../.github/workflows/android.yml) 全绿通过（包含模拟器回归、身份与编解码 ART 探针及 `ts3j` 源码比对）。
4. 为即将发布的确切提交打上 `v<versionName>` 标签并推送：

```sh
git checkout main
git pull --ff-only origin main
git tag -a v<version> -m "TS3 Mobile <version>"
git push origin v<version>
```

---

## 3. 触发受保护发布工作流（生成 Draft Release）/ Run Protected Release Workflow

1. 打开 GitHub 仓库 **Actions → Release APK (Attested Draft)**（[`.github/workflows/release.yml`](../../.github/workflows/release.yml)）。
2. 点击 **Run workflow**：
   - **Use workflow from**：选择刚刚推送的标签 `Tag: v<version>`；
   - **release_tag**：从标签触发时可留空（自动取标签名），或显式填写 `v<version>`；
   - **prerelease**：正式版保持 `false`，公开测试版勾选 `true`。
3. 如已开启 **Required reviewers**，在 workflow 暂停处核对触发提交与标签后点击 **Approve and deploy**。
4. 工作流会在干净的 `ubuntu-latest` runner 上自动完成以下门禁：
   - 仓库隐私扫描（`tools/check-repository-privacy.ps1`）与 Python 发布工具单测；
   - Opus 源码兼容性检查（`tools/check-opus-compat.py`）；
   - 从固定提交重建并校验 `ts3j`（`tools/build-ts3j-from-source.py --verify-bundled`）；
   - 执行 `quality`、JVM 单元测试、`:app:lintRelease` 与 `:app:assembleRelease`（使用刚验证的 `ts3j` 源码仓库）；
   - 运行 [`tools/package_release.py`](../../tools/package_release.py) 完成 16 KiB `zipalign`、`apksigner` 签名、对齐与证书连续性校验、`aapt dump badging` 门禁，并生成 `BUILDINFO.json`（schemaVersion 1）与 `SHA256SUMS.txt`；
   - 为公开资产签发 GitHub Artifact Attestation（`actions/attest-build-provenance`）；
   - 将 R8 `mapping.txt` 仅作为私有 Actions Artifact（`release-mapping-<tag>`）留存 90 天；
   - 创建或更新对应标签的 **Draft** GitHub Release（仅上传 APK、`BUILDINFO.json`、`SHA256SUMS.txt`）。

---

## 4. 下载 Draft 产物并完成真机验收 / Verify Draft Assets & Physical Device Acceptance

在点击正式发布前，必须对 **Draft Release 里的确切签名 APK** 执行校验与真机测试：

1. 从 GitHub **Releases** 中的 Draft 下载 `ts3-mobile-<version>-release.apk`、`BUILDINFO.json` 和 `SHA256SUMS.txt` 到同一目录。
2. 校验文件摘要与 GitHub 构建溯源证明：

```sh
sha256sum -c SHA256SUMS.txt   # macOS 可用 shasum -a 256 -c SHA256SUMS.txt
gh attestation verify ts3-mobile-<version>-release.apk --owner monet4070
gh attestation verify BUILDINFO.json --owner monet4070
```

3. 在已连接设备或干净模拟器上运行免安装的 ART 探针，验证混淆后的身份与 Opus 编解码路径：

```sh
pwsh -NoProfile -File tools/check-release-identity.ps1 -DeviceSerial <serial> -SdkRoot "$ANDROID_HOME" -ApkPath /path/to/ts3-mobile-<version>-release.apk
python3 tools/check-release-codec.py --device <serial> --sdk "$ANDROID_HOME" --apk /path/to/ts3-mobile-<version>-release.apk
```

4. 在真机上保留既有正式安装进行**覆盖升级**验收（切勿卸载旧版绕过签名冲突）：
   - 核对已有本地身份、服务器收藏、设置与单人音量记忆完整保留；
   - 验证连接、入频、收听、PTT/麦控、蓝牙/切网与新版本核心改动。

---

## 5. 正式公开与发布后复核 / Publish & Post-Release Check

1. 在 GitHub Draft Release 页面中填入完整双语发布说明（遵循 [RELEASE_NOTES_TEMPLATE.md](RELEASE_NOTES_TEMPLATE.md)，保持英文在前与 `<!-- lang:en -->` / `<!-- lang:zh -->` 锚点），核对资产清单仅包含：
   - `ts3-mobile-<version>-release.apk`
   - `BUILDINFO.json`
   - `SHA256SUMS.txt`
2. 确认无误后点击 **Publish release**。
3. 在旧版或刚升级的真机上打开 **更多选项 → 设置 → 关于与更新 → 检查更新**，确认应用内能正确识别新版本、`BUILDINFO.json` 校验通过且双语说明渲染正常。
4. 将私有 Actions Artifact 中的 `mapping.txt` 下载归档到维护者本地私密发布档案（勿提交到仓库）。

---

## 6. 备选：本地打包与轻量手动云编译 / Local Fallback & Manual Cloud APK Build

### 本地打包（复用同一门禁脚本）

若在离线环境或排查需要下于本机打包，应使用与 CI 完全相同的 [`tools/package_release.py`](../../tools/package_release.py)，避免手工命令漂移：

```sh
./gradlew --no-daemon --max-workers=2 --no-build-cache :app:assembleRelease
read -r -s -p "Store password: " TS3_SIGNING_STORE_PASSWORD; echo
read -r -s -p "Key password: " TS3_SIGNING_KEY_PASSWORD; echo
export TS3_SIGNING_STORE_PASSWORD TS3_SIGNING_KEY_PASSWORD

python3 tools/package_release.py \
  --repo "$PWD" \
  --sdk "$ANDROID_HOME" \
  --build-tools-version 35.0.0 \
  --unsigned-apk app/build/outputs/apk/release/app-release-unsigned.apk \
  --keystore /path/to/approved-release.keystore \
  --key-alias "<approved-alias>" \
  --release-tag "v<version>" \
  --out-dir "build/releases/<version>"

unset TS3_SIGNING_STORE_PASSWORD TS3_SIGNING_KEY_PASSWORD
```

> 本地打包不会自动签发 GitHub Artifact Attestation；面向公开用户的正式发布优先使用第 3 节的受保护 GitHub Actions 流程。

### 轻量手动云编译（非正式发版）

对于仅想从任意分支源码编译尝鲜或审计 APK 的用户与贡献者，可直接手动触发 [`.github/workflows/build-apk.yml`](../../.github/workflows/build-apk.yml)（**Actions → Build APK (Manual)**）：
- 跳过模拟器回归套件，默认从固定提交重建并校验 `ts3j`；
- 可选 `release-unsigned`（16 KiB 对齐，未签名）或 `debug`（开发签名，仅测试用）；
- 产出 APK 与 `SHA256SUMS.txt` 工件，并在公开仓库上自动签发构建溯源证明。
- 该工作流产物**不是正式发布包**，不可覆盖升级正式签名版本。
