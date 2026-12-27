# C-Link

**Connected-Car & 5G/Wi-Fi Drive-Test & Network Diagnostic Toolkit for Android**

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

**C-Link** (`com.clink.car`) is a lightweight, zero-dependency, pure-Java Android utility built for connected-car engineers, RF testers, and network enthusiasts. It runs completely locally with **zero third-party SDKs, zero trackers, zero ads, and zero Google Play Services**.

---

## Key Features

- **5G NR / 4G LTE Radio & Cell Monitor**: Real-time 1 Hz serving cell dashboard (RSRP / RSRQ / SINR, PCI, TAC, ARFCN, Band, gNB/eNB, TA distance), live 60-second RSRP sparkline, sorted neighbor cells with `±dB` delta, and automatic cell handover log.
- **Vehicle Hotspot Carrier-Switch Outage Test**: 200 ms pipelined dual-probe engine locked to the vehicle Wi-Fi interface to capture exact outage duration during eSIM / multi-carrier switches, with automatic before/after ISP detection and per-direction latency grouping.
- **Road / Drive-Test Logging & Anomaly Summary**: Background-resilient foreground service logging signal, GPS coordinates, ICMP ping, and optional `iperf3` throughput into CSV with automated `🟢 / 🟡 / 🔴` anomaly reports and one-tap CSV export.
- **Full Network Toolbox**: Built-in `iperf3` & HTTPS speed test, Wi-Fi channel scanner, Ping, multi-DNS comparison, Traceroute, TCP Port Scan, HTTP/TLS timing, and local network stack / MTU probe.
- **User-Owned Multi-Protocol Cloud Sync (Opt-in)**: Disabled by default. Optionally back up logs to your own **WebDAV** (Nextcloud / NAS / Nutstore / AList), **S3-compatible object storage** (AWS S3 / Cloudflare R2 / MinIO / OSS / COS), **GitHub Private Repo**, custom HTTP endpoint, or push summaries to **Webhook** bots.

---

## Build From Source

C-Link intentionally uses **zero Gradle** and **zero third-party Java dependencies** — only JDK 17 and standard Android SDK tools (`aapt2`, `d8`, `zipalign`, `apksigner`) plus Android NDK to compile upstream `esnet/iperf` from source:

```bash
# 1. Cross-compile iperf3 from official esnet/iperf source (optional if testing without iperf3)
ANDROID_NDK_HOME=/path/to/ndk ABIS="arm64-v8a" bash scripts/build_iperf3.sh

# 2. Build unsigned APK
ANDROID_HOME=/path/to/android-sdk UNSIGNED=1 bash build.sh
```

Output APK: `build/clink-v2.4.0-unsigned.apk`

## Privacy

All logs stay on your device unless you explicitly configure a cloud sync destination. See [PRIVACY.md](PRIVACY.md).

## License

Licensed under the **GNU General Public License v3.0 (GPL-3.0)**. See [LICENSE](LICENSE).
Third-party native binary `iperf3` is built from upstream [esnet/iperf](https://github.com/esnet/iperf) (BSD-3-Clause).
