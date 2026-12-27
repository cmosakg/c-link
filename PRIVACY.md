# C-Link Privacy Policy / 隐私政策

Last updated: 2026-12-27

## English

**C-Link** (`com.clink.car`) is a free, open-source (GPL-3.0) connected-car and 5G/Wi-Fi network diagnostic and drive-test utility.

- **Local-First by Default**: All cellular signal logs, GPS drive-test tracks, carrier-switch outage records, and diagnostic results are stored strictly on your device.
- **No Telemetry, No Ads, No Tracking SDKs**: C-Link contains zero third-party analytics, advertising, or proprietary SDKs, and does not collect or upload any personal data to the developer.
- **Optional User-Configured Cloud Sync**: Cloud backup (WebDAV, S3-compatible object storage, GitHub repository, custom HTTP server, or Webhook chat alerts) is disabled by default. Data is only transmitted to servers explicitly configured by you.
- **Permissions**:
  - **Location (`ACCESS_FINE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`)**: Required by Android to read cellular tower / Wi-Fi SSID info and record GPS coordinates alongside signal metrics during foreground/background drive tests.
  - **Phone State (`READ_PHONE_STATE`)**: Used solely to read cellular network type (5G NR / 4G LTE), operator name, and cell signal parameters (RSRP / RSRQ / SINR / PCI / ARFCN).
  - **Network / Wi-Fi / Notifications / Wake Lock**: Used for network diagnostics, locking onto vehicle Wi-Fi hotspots during carrier-switch tests, and keeping drive-test foreground services alive.
- **Public Connectivity Probes**: Features such as DNS/Ping/HTTPS speed tests and public egress ISP detection contact standard public endpoints (e.g., `223.5.5.5`, `119.29.29.29`, `speed.cloudflare.com`, `myip.ipip.net`, `whois.pconline.com.cn`, `api.ip.sb`) solely to measure network performance or identify the active carrier.

## 中文说明

**C-Link**（`com.clink.car`）是一款遵循 GPL-3.0 协议的免费开源车载网络与 5G/Wi-Fi 路测诊断工具。

- **默认纯本地存储**：所有路测 CSV、基站信号、GPS 轨迹、切网断网记录与诊断报告默认仅保存在您的设备本地。
- **无广告、无追踪、无第三方 SDK**：应用零第三方商业 SDK，不向开发者上传任何个人身份信息或日志数据。
- **按需自选云端同步**：云端同步（WebDAV / S3 对象存储 / GitHub 私有仓库 / 自定义 HTTP 服务 / Webhook 群机器人）默认关闭，仅在您主动填写自有服务地址并开启后，向您指定的目标服务器传输路测文件。
- **权限说明**：
  - **定位与后台定位**：Android 读取基站小区、Wi-Fi SSID 以及息屏/切后台持续记录路测经纬度轨迹所必需。
  - **电话状态**：仅用于读取当前 5G/4G 制式、运营商名称与 RSRP/RSRQ/SINR/PCI 等无线信号参数。
  - **网络 / 通知 / 唤醒锁**：用于网络探测、车机热点链路锁定及路测前台保活服务。
