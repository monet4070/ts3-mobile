# 发布与构建溯源操作手册 / Release & Attested Publishing Guide

[发布资料总索引](README.md) · [文档中心](../README.md) · [安装与升级](../INSTALLATION.md) · [贡献指南](../../CONTRIBUTING.md)

本手册面向项目维护者，记录当前推荐的 **TS3 Mobile 端到端发版流程**：在 GitHub Actions 受保护环境中从公开源码构建、签名、校验并签发构建溯源证明（GitHub Artifact Attestation / SLSA Build Provenance），生成 **Draft Release** 后完成真机验收再正式公开。

This guide documents the current maintainer workflow for cutting a TS3 Mobile release: building, signing, verifying, and attesting release assets inside a protected GitHub Actions environment, validating the exact signed APK on a physical device from the **Draft Release**, and publishing only after all gates pass.

> **安全与隐私底线 / Security Rules**
> - 切勿将 keystore 文件、本机 keystore 路径、密钥别名、口令、未发布 APK、`mapping.txt` 或真实服务器地址写入代码、文档、提交记录或公开日志。
> - 正式包必须保持应用 ID `io.github.ts3mobile.app` 与历史社区签名证书连续性（`tools/release_apk.py` 中固定了公开证书 SHA-256，防止误用其他开发密钥导致现有用户无法覆盖升级）。
> - 切勿覆盖已公开 Release 的资产；发现问题应递增 `versionCode` 发布修复版本。

---

## 1. 一次性配置受保护发布环境 / One-Time GitHub Environment Setup

首次启用 CI 正式发布时，请完成以下配置。

1. 在 **Settings → Rules → Rulesets** 启用覆盖 `v*` 的 tag ruleset，限制标签的创建、更新和删除权限。工作流要求触发标签的 [`github.ref_protected`](https://docs.github.com/en/actions/reference/workflows-and-actions/contexts#github-context) 为真。请单独确认规则的限制内容与可绕过规则的账号。
2. 在 **Settings → Environments** 创建 `release` 环境。在 **Deployment branches and tags** 中只允许 `v*` 标签，启用 **Required reviewers**，审批人应核对标签和提交。仅配置 Environment 不会让标签自动受保护。
3. 在 `release` 中配置四个 **Environment Secrets**。只在签名步骤中使用这些值。

| Secret 名称 | 说明 |
| --- | --- |
| `TS3_SIGNING_KEYSTORE_BASE64` | 历史社区签名 keystore 的 Base64 编码内容（macOS 可用 `base64 -i /path/to/release.keystore \| pbcopy` 生成） |
| `TS3_SIGNING_KEY_ALIAS` | keystore 中对应的密钥别名 |
| `TS3_SIGNING_STORE_PASSWORD` | keystore 密码 |
| `TS3_SIGNING_KEY_PASSWORD` | 密钥密码 |

4. 在仓库外的私密目录用 [age](https://github.com/FiloSottile/age) 创建独立的 X25519 密钥并备份私钥。仅将 `age-keygen -y` 输出的单行 `age1…` 公钥保存为 `release` 的 **Environment variable** `TS3_MAPPING_AGE_RECIPIENT`。请勿将私钥交给 Actions，也不要复用 APK 签名密钥。

```sh
umask 077
age-keygen -pq=false -o mapping-identity.txt
age-keygen -y mapping-identity.txt
```

旧版 `age-keygen` 若不支持 `-pq=false`，直接运行 `age-keygen -o mapping-identity.txt`。确认公钥为 62 个字符的 X25519 格式，以兼容 Ubuntu 软件源中的 age。公钥缺失或加密失败会中止发布。公开仓库的 [Actions 工件可由有读取权限的登录用户下载](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts)，因此工作流只上传密文。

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
4. 从通过审查和 CI 的提交记录中取得完整 SHA，保存为 `reviewed_commit`。在下方替换示例版本，从该提交创建并推送标签。保留独立的审批记录供验收时比对。

```bash
set -euo pipefail
version=1.6.0
tag="v$version"
: "${reviewed_commit:?Set the reviewed commit SHA first}"
[[ "$reviewed_commit" =~ ^[0-9a-f]{40}$ ]]
git tag -a "$tag" "$reviewed_commit" -m "TS3 Mobile $version"
git push origin "refs/tags/$tag"
```

---

## 3. 触发受保护发布工作流（生成 Draft Release）/ Run Protected Release Workflow

1. 待 [release.yml](../../.github/workflows/release.yml) 已合入默认分支，从仓库根目录运行 [GitHub CLI](https://cli.github.com/manual/gh_workflow_run)。将 `--ref` 指向上一步的标签，公开测试版将 `prerelease` 改为 `true`。

```sh
gh workflow run release.yml --ref "$tag" -f prerelease=false
```

2. 可选输入 `release_tag` 仅用于确认，留空时沿用触发标签。分支、未受保护的标签、输入不一致都会在进入签名环境前失败。重跑时若草稿渠道与输入不同，先核对并手动修正草稿或输入。已发布的版本不可覆盖。工作流运行时不要手动发布或编辑同一草稿。
3. 在审批页核对标签、源码提交和本次工作流定义，再点击 **Approve and deploy**。
4. 工作流会在干净的 `ubuntu-latest` runner 上自动完成以下门禁：
   - 仓库隐私扫描（`tools/check-repository-privacy.ps1`）与 Python 发布工具单测；
   - Opus 源码兼容性检查（`tools/check-opus-compat.py`）；
   - 从固定提交重建并校验 `ts3j`（`tools/build-ts3j-from-source.py --verify-bundled`）；
   - 执行 `quality`、JVM 单元测试、`:app:lintRelease` 与 `:app:assembleRelease`（使用刚验证的 `ts3j` 源码仓库）；
   - 用维护者公钥加密本次构建的 R8 映射，签名前比对远端标签、本地标签、事件提交与 HEAD，支持附注标签和轻量标签；
   - [打包工具](../../tools/package_release.py) 在临时目录中完成 16 KiB 对齐、签名前后两次 APK 检查、签名及证书核对，全部通过后交付 APK、`BUILDINFO.json` 和 `SHA256SUMS.txt`；
   - 为公开仓库的三项资产签发构建溯源证明，将 `mapping.txt.age` 密文作为 `release-mapping-<tag>-<run_id>-<run_attempt>` 工件留存 90 天；
   - 上传前再次核对远端标签、源码提交及构建清单，创建或更新匹配渠道的 **Draft Release**。若重跑上传中断，重新核对全部资产，防止草稿中混有不同批次的文件。

---

<a id="verify-release"></a>

## 4. 下载 Draft 产物并完成真机验收 / Verify Draft Assets & Physical Device Acceptance

1. 从草稿下载 `ts3-mobile-<version>-release.apk`、`BUILDINFO.json` 和 `SHA256SUMS.txt` 到同一个空目录。请从独立的审核记录设置 `tag` 和 `reviewed_commit`，不要从下载的清单反推期望值。
2. 在该目录用 Bash 校验三项资产的[构建溯源](https://cli.github.com/manual/gh_attestation_verify)，再核对文件摘要和 APK 签名。手动 Debug 和未签名构建也能取得溯源证明，须限定正式工作流和源码版本。

```bash
set -euo pipefail
: "${tag:?Set the reviewed release tag}"
: "${reviewed_commit:?Set the reviewed commit SHA}"
[[ "$reviewed_commit" =~ ^[0-9a-f]{40}$ ]]
apk="ts3-mobile-${tag#v}-release.apk"
for asset in "$apk" BUILDINFO.json SHA256SUMS.txt; do
  gh attestation verify "$asset" --repo monet4070/ts3-mobile \
    --signer-workflow monet4070/ts3-mobile/.github/workflows/release.yml \
    --source-ref "refs/tags/$tag" --source-digest "$reviewed_commit" \
    --deny-self-hosted-runners
done
shasum -a 256 -c SHA256SUMS.txt
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs "$apk"
```

确认仅有一个当前 APK 签名证书，SHA-256 为 `e239102412f17ddd1909bd323b3825831b153fec4602ec00abb359da7d8be592`。比对 `BUILDINFO.json` 的 `releaseTag`、`sourceCommit` 与审核记录，确认 `sourceDirty` 为 `false`。任何不符都应停止发布。

3. 从同一次运行和重试编号对应的 Actions 工件中取出 `mapping.txt.age`，在仓库外的私密归档目录解密。设置 `MAPPING_IDENTITY` 指向维护者私钥文件，按版本和提交归档。若无法解密，先核对接收公钥、私钥和工件批次。

```sh
set -eu
umask 077
age -d -i "$MAPPING_IDENTITY" -o mapping.txt mapping.txt.age
test -s mapping.txt
```

4. 回到仓库根目录，在已连接设备或干净模拟器上运行免安装的 ART 探针，验证混淆后的身份与 Opus 编解码路径。设置 `serial` 为设备序列号、`apk_path` 为刚验收的 APK 完整路径。

```sh
pwsh -NoProfile -File tools/check-release-identity.ps1 -DeviceSerial "$serial" -SdkRoot "$ANDROID_HOME" -ApkPath "$apk_path"
python3 tools/check-release-codec.py --check-voice --device "$serial" --sdk "$ANDROID_HOME" --apk "$apk_path"
```

5. 在真机上保留既有正式安装进行**覆盖升级**验收（切勿卸载旧版绕过签名冲突）：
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

---

## 6. 备选：本地打包与轻量手动云编译 / Local Fallback & Manual Cloud APK Build

### 本地打包（复用同一门禁脚本）

本地使用同一[打包工具](../../tools/package_release.py)。先检出已审查的标签，确认本地标签指向 HEAD 且工作树干净。离线打包只检查本地标签，不会比对远端。请在独立 Bash 会话设置 `tag`、`keystore` 和 `key_alias` 后运行以下命令。

```bash
set -euo pipefail
trap 'unset TS3_SIGNING_STORE_PASSWORD TS3_SIGNING_KEY_PASSWORD' EXIT
./gradlew --no-daemon --max-workers=2 --no-build-cache :app:assembleRelease
read -r -s -p "Store password: " TS3_SIGNING_STORE_PASSWORD; echo
read -r -s -p "Key password: " TS3_SIGNING_KEY_PASSWORD; echo
export TS3_SIGNING_STORE_PASSWORD TS3_SIGNING_KEY_PASSWORD

python3 tools/package_release.py \
  --repo "$PWD" \
  --sdk "$ANDROID_HOME" \
  --build-tools-version 35.0.0 \
  --unsigned-apk app/build/outputs/apk/release/app-release-unsigned.apk \
  --keystore "$keystore" \
  --key-alias "$key_alias" \
  --release-tag "$tag" \
  --out-dir "build/releases/${tag#v}"

unset TS3_SIGNING_STORE_PASSWORD TS3_SIGNING_KEY_PASSWORD
```

> 本地打包不会自动签发 GitHub Artifact Attestation；面向公开用户的正式发布优先使用第 3 节的受保护 GitHub Actions 流程。

### 轻量手动云编译（非正式发版）

[手动触发工作流需要仓库写权限](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow)。其他用户可在自己的 fork 启用 Actions，运行 [Build APK (Manual)](../../.github/workflows/build-apk.yml)。

- 跳过模拟器回归套件，默认从固定提交重建并校验 `ts3j`；
- 可选 `release-unsigned`（16 KiB 对齐，未签名）或 `debug`（开发签名，仅测试用）；
- 产出 APK 与 `SHA256SUMS.txt` 工件，并在公开仓库上自动签发构建溯源证明。
- 该工作流产物**不是正式发布包**，不可覆盖升级正式签名版本。
