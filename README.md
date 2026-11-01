# 🌐 NetworkInformation

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android_8.0+-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android" />
  <img src="https://img.shields.io/badge/Language-Kotlin-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Release-v1.3-0284C7?style=flat-square&logo=github&logoColor=white" alt="Version" />
  <img src="https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square" alt="License" />
</p>

<p align="center">
  <b>实时网络节点拓扑、通道往返时延常驻监控与状态栏动态轮播工具。</b><br>
  <i>A real-time network topology, latency monitor, and status bar rotation utility for Android.</i>
</p>

---

## 🌟 核心功能 | Key Features

### 🇨🇳 中文功能介绍

* **真实往返时延探测**：精确感知当前物理网络与代理隧道的实际握手时延，反映真实节点网络质量。
* **状态栏挂钟动态轮播**：严格依照真实时间节奏自动切换状态栏小图标，无需下拉屏幕即可获知网络状态：
  * **国家代码**：清晰显示当前出口节点的国家/地区代码；
  * **全幅国旗**：展示高饱和、居中饱满的国家与地区旗帜；
  * **品质色块**：以直观的四色阶色块展现延迟等级；
  * **纯数字时延**：以超大纯数字毫秒值直观呈现时延，一目了然。
* **双频智能调度与即时同步**：
  * **轻量测速**：每 5 分钟定时测速，保持低功耗与节约流量；
  * **拓扑刷新**：每 20 分钟定期对当前公网 IP、归属地、运营商进行全量更新；
  * **即时感知**：手机亮屏解锁、网络发生切换或手动刷新时，立即唤醒同步最新网络状态。
* **科技感居中下拉通知栏**：
  * 精致排版，横向与纵向双轴绝对居中；
  * 纯粹展现公网 IP、实时延迟、国家国旗与运营商信息。
* **多款式桌面小组件生态**：
  * 提供 **全景透明款 (4x2)**、**灵动胶囊款** 与 **卡片路线款** 三款精美桌面小组件，随心搭配桌面。
* **离线容灾保障**：内置离线数据库支持，在网络断开或弱网环境下依然稳定常驻，不闪退。

---

### 🇺🇸 English Features

* **True Round-Trip Latency Probing**: Accurately measures real-time network and proxy tunnel response times.
* **Clock-Driven Status Bar Icon Rotation**: Automatically alternates status bar micro-icons based on the clock timeline:
  * **Country Code**: Clear 2-letter country/region codes.
  * **National Flag**: Full-bleed, centered high-definition flags.
  * **Quality Grid**: Intuitive 4-tier color block reflecting network latency quality.
  * **Pure Numeric Latency**: Large, glanceable numeric millisecond display.
* **Dual-Cadence Scheduling & Instant Sync**:
  * **Lightweight Ping**: Tests latency every 5 minutes with minimal power and data usage.
  * **Topology Discovery**: Refreshes full IP, geo-location, and carrier details every 20 minutes.
  * **Instant Wake**: Immediately synchronizes latest data upon screen unlock, network switch, or manual refresh.
* **Centered Modern Notification Shade**:
  * Centered on both axes with a high-contrast tech aesthetic.
  * Displays public IP, real-time latency, national flag, and ISP routing clearly.
* **Versatile Home Screen Widgets**:
  * Features 3 desktop widgets: **Full 4x2 Transparent Widget**, **Compact Capsule Widget**, and **Weather/Route Card**.
* **Offline Resilience**: Built-in offline database fallback ensures rock-solid stability even during network disruptions.

---

## ⏱️ 状态栏轮播周期表 | Status Bar Rotation Schedule

| 挂钟时间 (Minute) | 状态栏图标 (Status Bar Icon) | 动作类型 (Action) |
| :--- | :--- | :--- |
| **第 00, 20, 40 分** | **超大纯数字 (Latency Number)** | 全量刷新 IP、地理位置并测速 |
| **第 05, 25, 45 分** | **国家代码 (Country Code)** | 仅测延迟，轮播国家代码 |
| **第 10, 30, 50 分** | **高清大国旗 (National Flag)** | 仅测延迟，轮播国家国旗 |
| **第 15, 35, 55 分** | **品质色块 (Quality Grid)** | 仅测延迟，轮播延迟品质色块 |

---

## 📦 下载与安装 | Download & Installation

前往 [Releases 页面](https://github.com/fcen27/Network-Information-/releases) 下载最新版本的 APK 安装包：

* **最新发布**：`v1.3`
* **安装文件**：`NetworkInformation-v1.3.apk`

---

## 📄 开源许可证 | License

本项目采用 [MIT License](LICENSE) 开源许可证。
