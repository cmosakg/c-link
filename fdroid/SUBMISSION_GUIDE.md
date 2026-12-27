# C-Link — F-Droid & IzzyOnDroid 提审指南

## 路线一：IzzyOnDroid（推荐先提，审核最快 1~3 天）

IzzyOnDroid 直接从 `cmosakg/c-link` 的 GitHub Releases 拉取由 GitHub Actions 自动编译并签名的 APK 以及 `fastlane/metadata/android/` 商店文案与图标。

1. 打开 IzzyOnDroid 官方 Codeberg 收录工单页（纯邮箱注册，**无需验证手机号**）：
   https://codeberg.org/IzzyOnDroid/repodata/issues/new
2. 标题填写：
   `[App Submission] C-Link (com.clink.car)`
3. 正文直接粘贴：
   ```markdown
   * App Name: C-Link
   * Package ID: `com.clink.car`
   * Repository: https://github.com/cmosakg/c-link
   * License: GPL-3.0-only
   * Releases: https://github.com/cmosakg/c-link/releases
   * Fastlane Metadata: Yes (`fastlane/metadata/android/en-US` and `zh-CN`)
   * Description: Connected-car & 5G/Wi-Fi drive-test and network diagnostic toolkit (1 Hz cell radar, neighbor cells, handover log, 200 ms vehicle hotspot carrier-switch outage test, iperf3 & HTTPS speed test, opt-in WebDAV/S3/GitHub/Webhook sync).
   * Notes:
     - Zero third-party Java dependencies, zero Google Play Services, zero trackers, zero ads.
     - No prebuilt binaries in git; `iperf3` (`arm64-v8a` & `armeabi-v7a`) is compiled from upstream `esnet/iperf` 3.17.1 via Android NDK inside `.github/workflows/release.yml`.
     - Cloud sync is disabled by default; all data stays on device unless the user configures their own endpoint.
   ```

---

## 路线二：F-Droid 官方主库（最权威，约 2~6 周合并）

F-Droid 官方服务器直接从 `cmosakg/c-link` 源码离线构建（含 `srclibs` 离线 NDK 编译 `esnet/iperf` 3.17.1）并由 F-Droid 官方签名分发。

### 方式 A（最省事）：提交 RFP（Request for Packaging）
1. 打开 F-Droid RFP 工单页：
   https://gitlab.com/fdroid/rfp/-/issues/new
2. 标题填写：`C-Link (com.clink.car)`
3. 贴上仓库地址 `https://github.com/cmosakg/c-link` 与仓库内已准备好的配方文件 `fdroid/com.clink.car.yml`。

### 方式 B（更快合并）：直接给 `fdroid/fdroiddata` 提 Merge Request
1. 在 GitLab Fork https://gitlab.com/fdroid/fdroiddata
2. 将 `fdroid/com.clink.car.yml` 复制到 `metadata/com.clink.car.yml`
3. 向 `fdroid/fdroiddata` 提 MR，等待 GitLab CI 自动跑完 `fdroid build` 检查即可。

---

## 后续新版本发版（两条线全自动）

以后只需要把更新同步到 `c-link` 并打一个新 Tag：
```bash
git tag v2.4.1 && git push origin v2.4.1
```
- **GitHub Actions** 会自动用 NDK 编译 `iperf3` + 构建并签名 `clink-v2.4.1-foss.apk` + 发布到 GitHub Releases。
- **IzzyOnDroid** 24 小时内自动抓取新版推送给所有用户。
- **F-Droid 官方主库** 自动检测新 Tag 并触发编译更新。
