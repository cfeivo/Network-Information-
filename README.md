# 🌐 NetworkInformation

<p align="center">
  <img src="https://img.shields.io/badge/Language-Kotlin_100%25-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Platform-Android_8.0+_--_15-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android" />
  <img src="https://img.shields.io/badge/Architecture-Jetpack_Coroutines-0284C7?style=flat-square" alt="Jetpack" />
  <img src="https://img.shields.io/badge/Version-v1.3-38BDF8?style=flat-square&logo=github&logoColor=white" alt="Version" />
  <img src="https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square" alt="License" />
</p>

<p align="center">
  <b>Android 实时网络信息、连通时延监控与状态栏动态轮播工具。</b><br>
  <i>A real-time network information, connection latency monitor, and status bar rotation utility for Android.</i>
</p>

<p align="center">
  <a href="#-简体中文">简体中文</a> •
  <a href="#-english">English</a> •
  <a href="#-日本語">日本語</a>
</p>

---

## 🇨🇳 简体中文

### 1. 应用能做什么
* **实时网络信息感知**：实时获取并展示当前公网 IP、地理归属地、运营商（ISP/ASN）以及真实的链路往返时延（RTT）。
* **状态栏轻量轮播**：在手机顶部状态栏微图标中，智能交替轮播国家代码、全幅国旗、延迟品质色块及纯数字毫秒值。
* **居中科技感下拉栏**：提供双轴对称居中排版的常驻通知，不占多余横向空间，核心信息一目了然。
* **桌面小组件生态**：提供全景透明款、极简胶囊款与卡片款多种桌面小组件，随心定制手机主屏幕。

### 2. 优点是什么
* **真实反映网络质量**：采用应用层直接握手探测，避开传统 ICMP Ping 容易出现的被运营商丢包、拦截或测速失真问题。
* **智能节能与极低占用**：屏幕熄灭时自动深度休眠，杜绝后台无谓耗电；亮屏解锁或网络切换瞬间即刻极速更新。
* **离线安全容灾**：内置离线数据解码引擎，即便在断网、弱网或网络频繁切换环境下也能稳定常驻，绝不闪退。
* **纯净轻量**：无任何多余弹窗与广告骚扰，体积小巧，运行如原生组件般丝滑。

### 3. 对使用者有什么帮助
* **扫一眼即知网络状态**：无需每次特意下拉通知栏或打开测速软件，通过顶部状态栏小图标即可随时掌握当前出口归属与网速延迟。
* **网络异常快速感知**：当 Wi-Fi 与蜂窝移动网络发生意外切换或链路中断时，第一时间直观获知，防止移动流量意外流失。
* **为桌面提供科技感点缀**：兼顾极客实用性与现代审美，既是实用的网络仪表盘，也是手机桌面的美化部件。

### 4. 规格与设计初衷
* **开发语言**：**Kotlin 100%**（采用 Kotlin 协程与现代 Android 响应式架构）
* **支持系统**：**Android 8.0 及更高版本**（兼容 Android 8.0 ~ Android 14/15，API 26+）
* **设计初衷**：希望为每一位注重网络体验的用户，打造一款零打扰、极低功耗、信息高度透明的“静默式”专业网络状态监控伴侣。

---

## 🇺🇸 English

### 1. What It Does
* **Real-Time Network Telemetry**: Monitors current public IP, geographical location, internet service provider (ISP/ASN), and authentic round-trip latency (RTT).
* **Dynamic Status Bar Rotation**: Alternates status bar micro-icons between country codes, national flags, latency quality grids, and large numeric millisecond values.
* **Centered Modern Notification**: Displays a dual-axis centered notification shade highlighting primary network metrics without clutter.
* **Home Screen Widgets**: Includes full 4x2 transparent, compact capsule, and weather-style information card widgets.

### 2. Key Advantages
* **Authentic Latency**: Employs direct application-layer handshake probing, eliminating the packet-loss and routing bias of traditional ICMP Ping.
* **Ultra-Low Battery & Data Consumption**: Sleeps deeply during screen-off states; instantly wakes up and synchronizes upon device unlock or network handover.
* **Offline Resilience**: Built-in offline database prevents crashes, freezes, or memory leaks during unstable signal or offline periods.
* **Clean & Lightweight**: Completely ad-free, minimal resource footprint, and smooth native Android integration.

### 3. User Benefits
* **Glanceable Status**: Know your current connection quality and exit region instantly via the status bar without pulling down the notification panel.
* **Instant Network Awareness**: Immediately alerts you when transitioning between Wi-Fi and mobile data to avoid unexpected cellular data loss.
* **Aesthetic Desktop Dashboard**: Functions as a reliable utility while elevating your home screen with a clean, tech-inspired appearance.

### 4. Technical Specifications & Mission
* **Programming Language**: **Kotlin 100%** (Kotlin Coroutines & Jetpack Architecture)
* **Supported Platforms**: **Android 8.0 and above** (Android 8.0 - 15, API 26+)
* **Mission**: To provide users with a non-intrusive, power-efficient, and fully transparent background network telemetry companion.

---

## 🇯🇵 日本語

### 1. 主な機能
* **リアルタイム回線情報検出**：パブリックIP、地域情報、プロバイダー（ISP/ASN）、および実効往復遅延（RTT）を常時監視します。
* **ステータスバー動的表示**：ステータスバーの小アイコンを通じて、国コード、国旗、回線品質グリッド、遅延数値を自動ローテーション表示します。
* **中央揃え通知バー**：無駄なスペースを省き、洗練されたデザインで重要なネットワーク情報を一目で確認できます。
* **ホーム画面ウィジェット**：透明型、カプセル型、カード型など多彩なウィジェットを用意しています。

### 2. 主な特徴
* **実測値の正確性**：ICMP Pingの欠落を回避し、実通信環境に即した正確なハンドシェイク遅延を算出します。
* **省電力設計**：画面消灯時はスリープ状態に入り、画面点灯や回線切替の瞬間に即時更新します。
* **オフライン耐性**：電波障害時やオフライン環境でもクラッシュせず安定動作します。
* **軽量・広告なし**：リソース消費を最小限に抑え、快適に動作します。

### 3. ユーザーへのメリット
* **一瞬で状態を把握**：通知バーを下げることなく、ステータスバーを一目見るだけで現在の通信品質を把握できます。
* **意図しない通信の防止**：Wi-Fiとモバイル通信の切り替えを即座に感知し、パケット消費を防ぎます。

### 4. 仕様と開発方針
* **開発言語**：**Kotlin 100%**
* **対応OS**：**Android 8.0 以降**（Android 8.0 〜 15、API 26+）
* **開発方針**：電力消費と通信量を極限まで抑えながら、日常の通信状態を最もさりげなく、美しく可視化することを目指しています。

---

## 📦 下载与安装 | Download | ダウンロード

前往 [Releases 页面](https://github.com/fcen27/Network-Information-/releases) 下载最新版本的 APK 安装包：

* **最新发布**：`v1.3`
* **安装文件**：`NetworkInformation-v1.3.apk`

---

## 📄 开源许可证 | License

本项目采用 [MIT License](LICENSE) 开源许可证。
