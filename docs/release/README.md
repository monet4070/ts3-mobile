# 发布资料 / Releases

[文档中心](../README.md) · [安装与升级](../INSTALLATION.md) · [兼容性与验证](../COMPATIBILITY.md) · [完整更新日志](../../CHANGELOG.md)

## 版本一览 / Version Index

| 版本 / Version | versionCode | 状态 / Status | 中文说明 | English Notes | 验收与清单 / Verification |
| --- | :---: | --- | --- | --- | --- |
| [**1.5.0**](https://github.com/monet4070/ts3-mobile/releases/tag/v1.5.0) | `20` | 稳定版 / Stable (2026-12-14) | [1.5.0 更新说明](1.5.0/RELEASE_NOTES_ZH.md) | [1.5.0 Release Notes](1.5.0/RELEASE_NOTES.md) | [双端验收](../testing/PHYSICAL_TWO_ENDPOINT_ACCEPTANCE_1.5.0_2026-12-12_ZH.md) · [UX 验收](../plans/UX_REMEDIATION_1.5.0_2026-12-12_ZH.md) |
| [**1.4.0**](https://github.com/monet4070/ts3-mobile/releases/tag/v1.4.0) | `19` | 历史稳定版 / Previous stable (2026-12-10) | [1.4.0 更新说明](1.4.0/RELEASE_NOTES_ZH.md) | [1.4.0 Release Notes](1.4.0/RELEASE_NOTES.md) | [1.4.0 验证记录与门禁](CANDIDATE_STATUS_2026-12-10.md) |
| [**1.3.1**](https://github.com/monet4070/ts3-mobile/releases/tag/v1.3.1) | `18` | 历史稳定版 / Previous stable (2026-12-07) | [1.3.1 更新说明](1.3.1/RELEASE_NOTES_ZH.md) | [1.3.1 Release Notes](1.3.1/RELEASE_NOTES.md) | [1.3.1 验证记录与门禁](CANDIDATE_STATUS_2026-12-06.md) |
| [**1.3.0**](https://github.com/monet4070/ts3-mobile/releases/tag/v1.3.0) | `17` | 历史稳定版 / Previous stable (2026-11-28) | [1.3.0 更新说明](1.3.0/RELEASE_NOTES_ZH.md) | [1.3.0 Release Notes](1.3.0/RELEASE_NOTES.md) | [验证记录与剩余范围](CANDIDATE_STATUS_2026-11-25.md) · [11-26 交接](HANDOFF_1.3.0_2026-11-26_ZH.md) |
| [**1.2.0**](https://github.com/monet4070/ts3-mobile/releases/tag/v1.2.0) | `16` | 历史稳定版 / Previous stable (2026-11-20) | [1.2.0 更新说明](1.2.0/RELEASE_NOTES_ZH.md) | [1.2.0 Release Notes](1.2.0/RELEASE_NOTES.md) | [兼容性](../COMPATIBILITY.md) |
| [**1.1.0**](https://github.com/monet4070/ts3-mobile/releases/tag/v1.1.0) | `15` | 历史稳定版 / Previous stable (2026-11-09) | [1.1.0 更新说明](1.1.0/RELEASE_NOTES_ZH.md) | [1.1.0 Release Notes](1.1.0/RELEASE_NOTES.md) | [1.1.0 发布清单](1.1.0/CHECKLIST.md) |
| [**1.0.0**](https://github.com/monet4070/ts3-mobile/releases/tag/v1.0.0) | `14` | 首个稳定版（重发）/ First stable reissue (2026-11-05) | [1.0.0 更新说明](1.0.0/RELEASE_NOTES_ZH.md) | [1.0.0 Release Notes](1.0.0/RELEASE_NOTES.md) | [重发记录](1.0.0/REISSUE_2026-11-05.md) · [1.0.0 清单](1.0.0/CHECKLIST.md) |

> **说明 / Note:** 下载以 [GitHub Releases](https://github.com/monet4070/ts3-mobile/releases) 为准。1.5.0（code 20）起将放缓常规更新节奏，欢迎通过 [GitHub Issues](https://github.com/monet4070/ts3-mobile/issues) 和 Pull Requests 参与共建；独立 QA 包或早期候选的结果不归入最终正式工件。

---

## 发布资产规范 / Release Asset Standards

每个公开发布版本（包括正式版与公开测试版）均附带以下三类资产：

- **APK 安装包**：`ts3-mobile-<version>-release.apk`（正式应用 ID：`io.github.ts3mobile.app`，沿用公开签名证书，通用四 ABI：`arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`）。
- **校验表**：`SHA256SUMS.txt`（记录对应 APK 的 SHA-256 摘要）。
- **构建元数据**：`BUILDINFO.json`（schemaVersion 1，记录 `applicationId`、`versionName`、`versionCode`、`minSdk`、实际源码提交、发布提交、`apkFile`、`apkSha256` 和 `signingCertificateSha256`）。应用内 **检查更新** 依赖该文件校验更新来源（见 [ADR-0036](../decisions/0036-manual-update-checks.md)）。

Every public release attaches the signed APK (`io.github.ts3mobile.app`), `SHA256SUMS.txt`, and `BUILDINFO.json` (schemaVersion 1). `versionCode` increases strictly for every distributed build. Debug/QA sideload packages, mapping files, unsigned handoff APKs, keystores, and private diagnostic logs are never distributed as public release updates.

- **双语 GitHub Release 模板 / Bilingual Release Notes Template:** 使用 [RELEASE_NOTES_TEMPLATE.md](RELEASE_NOTES_TEMPLATE.md)（英文在前、顶部双语锚点、`<!-- lang:en -->` / `<!-- lang:zh -->` 标记），使 GitHub 网页端对英文用户友好，同时让应用内 **检查更新** 自动按系统语言过滤对应说明。

---

## GitHub Actions 受保护发布与构建溯源 / Protected CI Release & Build Provenance

完整端到端发版步骤（一次性 Environment 配置、冻结源码、触发草稿发布、溯源与真机验收、正式公开及本地兜底命令）见 [**发布与构建溯源操作手册（PUBLISHING.md）**](PUBLISHING.md)。

从本工作流引入起，正式发布可由 [`.github/workflows/release.yml`](../../.github/workflows/release.yml) 在干净的 GitHub Actions runner 中从源码端到端构建并生成构建溯源证明（GitHub Artifact Attestation / SLSA Build Provenance），同时保持正式签名证书连续性与真机验收门禁：

- **受保护环境配置（维护者一次性配置）**：在仓库 **Settings → Environments** 创建名为 `release` 的 Environment（建议开启 **Required reviewers** 人工审批与受保护分支/标签限制），并在该 Environment 中配置以下 Secrets（切勿写入代码、提交记录或公开日志）：
  - `TS3_SIGNING_KEYSTORE_BASE64`：历史社区签名 keystore 的 Base64 编码内容
  - `TS3_SIGNING_KEY_ALIAS`：keystore 密钥别名
  - `TS3_SIGNING_STORE_PASSWORD`：keystore 密码
  - `TS3_SIGNING_KEY_PASSWORD`：密钥密码
- **自动化门禁与草稿发布**：工作流仅通过 `workflow_dispatch` 手动触发，依次执行隐私扫描、工具单测、Opus 源码校验、`ts3j` 固定提交源码重建校验、代码质量/单测/Release Lint、[`tools/package_release.py`](../../tools/package_release.py)（16 KiB `zipalign`、证书指纹连续性强制校验、`aapt dump badging` 门禁、`BUILDINFO.json` 与 `SHA256SUMS.txt` 生成）以及 `actions/attest-build-provenance` 溯源签发。`mapping.txt` 仅保存为私有 Actions 工件；公开资产仅上传至 **Draft Release**（并拒绝覆盖已发布的正式 Release），待真机验收与双语说明核对完成后由维护者手动发布。
- **用户校验构建溯源**：对通过该工作流构建的公开 APK（以及 `BUILDINFO.json` / `SHA256SUMS.txt`），可使用 GitHub CLI 校验其确实由公开源码在干净 GitHub Actions runner 中编译：

```sh
gh attestation verify ts3-mobile-<version>-release.apk --owner monet4070
```

Maintainers can configure a protected `release` GitHub Environment with the four signing secrets above (`TS3_SIGNING_KEYSTORE_BASE64`, `TS3_SIGNING_KEY_ALIAS`, `TS3_SIGNING_STORE_PASSWORD`, `TS3_SIGNING_KEY_PASSWORD`) and dispatch `.github/workflows/release.yml` to build, verify, sign, attest, and upload release assets to a **Draft** GitHub Release prior to physical-device verification and publication. For lightweight manual builds without the emulator suite or release signing secrets, use `.github/workflows/build-apk.yml` (`workflow_dispatch`).

---

## 历史发布归档 / Historical Release Archive

旧版本的发布流程、决策和验收记录按日期保留，不代表新版本的实测结果：

- **1.0.0 首个稳定版（2026-11-04 / 2026-11-05 code 14 重发）**：
  - [1.0.0 音频修复重发记录](1.0.0/REISSUE_2026-11-05.md) — 撤回 code 13 并以 code 14 重用 `v1.0.0` 标签的授权与验收
  - [1.0.0 发布清单与验收表](1.0.0/CHECKLIST.md) — 源码、签名、自动化与设备覆盖记录
  - [ADR-0021 稳定版发布验收决定](../decisions/0021-stable-release-acceptance.md) — 维护者公开决定与保留缺口
  - [打包、签名与上线手册](1.0.0/PUBLISHING.md) · [发布准备记录](1.0.0/PREPARATION_2026-11-04.md) · [异机签名交接](1.0.0/SIGNING_HANDOFF.md)
- **1.0.0 之前的里程碑归档**：
  - [M11 发布清单](M11_RELEASE_CHECKLIST.md) · [历史开发延续计划（EN）](CONTINUATION_PLAN.md) · [历史开发延续计划（ZH）](CONTINUATION_PLAN_ZH.md) · [Pre-1.0 开发日志归档](DEVELOPMENT_NOTES_PRE_1_0.md)
