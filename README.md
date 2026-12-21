# FrameLens

<p align="center"><sub>简体中文 · <a href="README_EN.md">English</a></sub></p>

> **免 root 的 Android 帧率与整机遥测记录仪**

[![License](https://img.shields.io/badge/license-MIT-3da639.svg)](LICENSE)
[![CI](https://github.com/SereinHK/FrameLens/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/SereinHK/FrameLens/actions/workflows/ci.yml)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3ddc84.svg?logo=android&logoColor=white)](#环境要求)
[![Kotlin](https://img.shields.io/badge/Kotlin-K2-7f52ff.svg?logo=kotlin&logoColor=white)](#技术栈)
[![Shizuku](https://img.shields.io/badge/powered%20by-Shizuku-6b5bd2.svg)](https://shizuku.rikka.app/)
[![Version](https://img.shields.io/badge/version-0.2.1-informational.svg)](https://github.com/SereinHK/FrameLens/releases/tag/v0.2.1)

FrameLens 通过 [Shizuku](https://shizuku.rikka.app/) 以系统 shell 身份（Shizuku 以 root 启动时
则为 root）读取 SurfaceFlinger 的上屏时间戳，记录**帧真正到达屏幕的时间**，由此得到真实帧率、
帧耗时与卡顿率。录制期间同步采集 CPU、GPU、内存总线、温度和电池数据；停止后可以在手机上直接
查看报表，也可以导出为单文件 HTML。

不注入目标应用，不需要 root，采集过程中也不需要电脑常驻。

---

## 特性

- **真实上屏帧率**：数据来自 `dumpsys SurfaceFlinger --latency`，时间轴使用
  `actualPresentTime`（帧到达面板的时刻），而不是应用绘制完成时间或引擎内部估算。
- **悬浮窗读数**：默认是一条只显示帧率的胶囊，点开可看帧耗时、面板刷新率、卡顿率与温度；
  点数字开始/停止录制，可拖动，位置会被记住，横竖屏都会重新校正。
- **事件标记**：游戏中展开悬浮窗，按「标记事件」记录当时在做什么。只有玩家知道掉帧的原因，
  标记让曲线上的下跌可以被解释，而不只是被看见。
- **整机遥测**：最多 8 核的 CPU 频率与利用率、DDR/L3/LLCC 频率、CPU/GPU/DDR/机身/电池温度、
  电池电流电压与功率、电量、电荷计数、电池健康度（厂商节点），以及部分设备的内核侧
  `measured_fps`。
- **自动停止**：离开目标应用 5 秒后自动结束录制；系统 UI、权限弹窗等短暂覆盖不会误判。
- **会话录制**：每次采集落盘为三份 CSV（帧序列、遥测、标记），保存在
  `/data/local/tmp/framelens/`，可以直接 `adb pull` 到电脑分析。
- **报表**：平均帧率、中位帧时、1% low、卡顿率、最慢单帧、分位数、帧率时间占比，
  以及帧率曲线、帧率 × 机身温度双轴图、温度/频率/利用率曲线和供电表。
- **多会话对比**：选中多个会话即可生成横向对比报表，用来比较两次设置、两个版本或冷热两种状态。
- **单文件 HTML**：报表的样式和 SVG 图表全部内联，无脚本、无外部资源，一个文件就能发送、
  存档或打印。
- **应用选择器**：按图标、名称或包名选择目标，不需要用户事先知道包名。
- **离线**：应用没有声明 `INTERNET` 权限，没有账号、统计和云同步。

## 工作原理

```mermaid
flowchart LR
    A["FrameLens UI<br/>Compose + Miuix"] -->|"AIDL：只传标量"| B["Shizuku UserService<br/>uid 2000 / uid 0"]
    B -->|"--latency"| C["SurfaceFlinger"]
    B -->|"读取"| D["/proc · /sys · dumpsys"]
    B -->|"写入 CSV"| E["/data/local/tmp/framelens"]
    E -->|"解析"| F["会话列表与报表"]
    F --> G["单文件 HTML"]
```

1. 应用通过 Shizuku 绑定一个 **UserService**。它由 Shizuku 拉起，运行在独立进程中：
   Shizuku 用 adb 启动时身份是 shell（uid 2000），用 root 启动时是 root（uid 0）。
   这是 `dumpsys SurfaceFlinger`、`/proc/stat` 和 `/sys` 可读的原因，应用本体不申请 root。
2. UserService 定期执行 `dumpsys SurfaceFlinger --latency <layer>`，从 SurfaceFlinger
   的环形缓冲区里解析出每一帧的上屏时间，得到帧间隔序列。
3. 帧序列和遥测数据**不经过 binder**：由 UserService 直接追加写入 CSV，AIDL 只回传
   帧率、帧耗时、卡顿率、温度等标量，UI 每秒轮询一次。
4. 应用读取这些 CSV 计算统计量；同一份 `ReportModel` 同时驱动手机上的原生报表和
   导出的 HTML，两边的数字不会不一致。

## 环境要求

| 项目 | 要求 |
| --- | --- |
| 系统 | Android 8.0（API 26）及以上 |
| 工具 | [Shizuku](https://shizuku.rikka.app/) 已安装并处于运行状态（adb、无线调试或 root 启动均可） |
| 权限 | 「显示在其他应用上层」；Android 13+ 建议在系统设置中允许通知（常驻通知用于保活） |
| root | **不需要**。Shizuku 由 adb 启动即可；如果用 root 启动 Shizuku，UserService 也会是 root，能读到更多节点 |

Shizuku 本身需要通过 adb 或 root 启动一次，这是 Shizuku 的工作方式，不是本应用在索要 root。

## 安装与构建

### 下载安装

从 [Releases](https://github.com/SereinHK/FrameLens/releases/tag/v0.2.1) 下载
`FrameLens-0.2.1.apk` 直接安装，`SHA256SUMS.txt` 可用于校验。Release 由 GitHub Actions 从标签
构建，使用项目的 release key 签名，不再带 `android:debuggable`。

如果安装过 0.2 的 debug 构建，请**先卸载再安装** 0.2.1：签名不同，Android 不允许覆盖升级。

签名证书 SHA-256：`FF:7F:16:4E:9E:48:26:86:AA:E9:91:44:07:D5:1C:AA:E0:9B:6C:3E:4D:8B:C2:0F:0D:3B:9C:AE:10:29:F1:04`。

### 从源码构建

需要 **JDK 17+** 和 **Android SDK Platform 37**。

```bash
git clone https://github.com/SereinHK/FrameLens.git
cd FrameLens

# Windows
gradlew.bat :app:assembleDebug

# macOS / Linux
./gradlew :app:assembleDebug

adb install -r app/build/outputs/apk/debug/app-debug.apk
```

也可以用 Android Studio 打开项目直接运行。首次构建需要联网下载 Gradle 9.7.1 和依赖。

构建相关的两个坑（都写在 `gradle.properties` 和 `app/build.gradle` 的注释里）：

- 项目使用 AGP 9.4.1，Kotlin 支持已内置在 Android 插件中。**不要**再加
  `org.jetbrains.kotlin.android` 插件，加了会直接构建失败。
- Miuix 的 AAR 是按 API 37 编译的，`compileSdk` 低于 37 会在 AAR 元数据检查阶段失败。

### 自动化与签名

- `.github/workflows/ci.yml`：push / PR 时构建 debug APK 并上传 artifact。
- `.github/workflows/release.yml`：推送 `v*` 标签后构建签名 release APK、校验签名，并创建
  GitHub Release（资产为 `FrameLens-<version>.apk` 和 `SHA256SUMS.txt`）。也可以手动触发并填写
  已有标签；标签必须与 `app/build.gradle` 的 `versionName` 一致。
- 本地 release 构建从根目录的 `keystore.properties` 读取签名信息（`storeFile`、`storePassword`、
  `keyAlias`、`keyPassword`，已被 `.gitignore` 忽略）；CI 使用 `KEYSTORE_BASE64`、
  `KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD` 四个 Secrets。没有签名配置时 release 保持
  unsigned；签名配置不完整则构建失败。

## 使用

1. 启动 Shizuku，打开 FrameLens；状态卡片会显示 Shizuku 是否运行、是否已授权，
   点击即可跳转授权或打开 Shizuku。
2. 选择目标应用：点「选择」从已安装应用里按图标挑选，也可以直接输入包名。
3. 点「显示悬浮窗」，按提示授予悬浮窗权限。会出现一条常驻通知——它让采集服务在游戏前台时
   不被系统回收，请不要划掉（Android 13+ 若通知被关闭，可在系统设置中允许）。
4. 打开目标游戏，等画面动起来。
5. 点悬浮窗上的帧率数字开始录制，再点一次停止。
6. 游戏中点右侧箭头展开悬浮窗，按「标记事件」记录对枪、跑图、开镜等场景。
7. 回到「会话记录 / 报表」查看单次报表、勾选多个会话做对比，或导出 HTML。

**为什么采集只能从悬浮窗开始？** 解析渲染层要求目标在开始采集的那一刻正在出帧。在应用内点
按钮会把游戏切到后台、渲染随之停止，图层解析必然失败。所以采集开关放在悬浮于游戏之上的窗口里。

如果提示找不到渲染层，通常是游戏正停在静止画面；让画面动起来再点一次即可。

## 数据与报表

每个会话是一个目录，目录名是 `<包名>_<毫秒时间戳>`：

```text
/data/local/tmp/framelens/
└── com.example.game_1765000000000/
    ├── frames.csv       # Index,FrametimeMs,ElapsedMs
    ├── telemetry.csv    # 35 列，每秒一行（见下表）
    └── markers.csv      # Time,Elapsed
```

数据写在 `/data/local/tmp` 而不是应用私有目录，是因为写入者是 shell 身份的 UserService，
它无法访问应用的私有目录；这个位置 shell 可写、应用可读，也方便 adb 直接取走：

```bash
adb shell ls /data/local/tmp/framelens
adb pull /data/local/tmp/framelens/com.example.game_1765000000000
```

`telemetry.csv` 的列：

| 分组 | 列 |
| --- | --- |
| 时间 | `Time`（会话内秒数） |
| 温度 | `CpuTemp`, `GpuTemp`, `DdrTemp`, `SkinTemp`, `BattTemp` |
| 总线频率 | `DDR`, `L3`, `LLCC` |
| 电池 | `BattCurrent`, `BattVoltage`, `BattLevel`, `ChargeCounter` |
| CPU | `Freq0`–`Freq7`, `Util0`–`Util7` |
| 内核与功耗 | `KernelFps`, `BattMaNow`, `PowerNowW`, `BattWh`, `BattSoh`, `DumpsysMa` |

列的形状是固定的。温度、电池、内核帧率等字段读不到时写空字符串而不是 0——空表示「这台设备
读不到」，0 会被误解为一次真实测量；CPU 与总线频率在节点缺失时会退化为 0。热区名称因厂商而
异（高通、联发科、三星的命名都不同），应用会扫描 `/sys/class/thermal` 后按候选名解析，
而不是硬编码某台设备的节点。

报表包含：

- KPI：平均帧率、中位帧时、1% low、卡顿率、最小/最大帧时、标准差、变异系数、帧数、时长；
- 帧率时间占比（≥114 / 102–114 / 90–102 / 60–90 / <60 fps 各占多少时间）；
- 帧率曲线（按时间窗口统计，约 30 点/秒）、分位数、最慢单帧与超时帧计数；
- 帧率 × 机身温度双轴图，事件标记会画在对应时间点；
- 温度、核心频率、核心利用率曲线，以及供电表；
- 多会话时的对比表（时长、帧率、帧时、1% low、卡顿率）。

导出的 HTML 在应用的 `getExternalFilesDir()` 下生成，通过 `FileProvider` 交给浏览器打开或
分享，不会上传到任何服务器。

## 测量口径

帧率有很多种算法。FrameLens 的取舍都围绕一个问题：**用户看到的到底是哪一帧、什么时候看到的。**
下面几条不是风格选择，而是踩过坑之后固定下来的规则。

1. **用 `actualPresentTime` 作时间轴，不用 `frameReadyTime`。**
   `frameReadyTime` 记录应用画完的时刻，带着 CPU 调度抖动；`actualPresentTime` 才是帧到达
   面板的时刻。在同一段 120 Hz 缓冲区上实测，前者的变异系数约 28%，后者约 0.014%；
   用前者会有接近一半的间隔低于面板物理周期，看起来像持续假卡顿。
2. **过滤「已入队但尚未上屏」的哨兵值。** `actualPresentTime` 对这类帧返回
   `Long.MAX_VALUE`，必须丢弃，否则会得到荒谬的帧间隔。
3. **按「真的有帧」选层，而不是按名字猜。** `--list` 里的一百多个图层大多只返回一行占位数据；
   哪个图层的环形缓冲真正有帧，是唯一可靠的判据。
4. **跨采样按时间戳去重。** 缓冲区只存约 128 帧，每次轮询都会重复读到同一批帧；重复计数
   会直接污染序列。新的时间戳按升序追加，不反复重排历史，避免 CPU 开销随会话长度线性增长。
5. **帧间隔同时受相对阈值和绝对上限约束。** 只看相对阈值时，静止画面产生的长间隔本身会成为
   「正常帧」的参考，12 秒的停顿也能混进序列；超过 250 ms 的间隔一律视为渲染停顿而不是帧。
   低于半个面板周期的间隔则是环形缓冲回绕造成的错位，同样剔除。
6. **目标帧率吸附到真实档位。** 30 fps 的游戏在 120 Hz 面板上不是「丢了 75% 的帧」；
   卡顿率按观测中位数吸附到 30/60/90/120 等真实档位后的预算计算（超过 1.5 倍预算记为卡顿），
   实时读数和报表使用同一规则。
7. **曲线用时间窗中位数，不用逐帧峰值。** 逐帧画图会把少数几个慢帧渲染成满屏尖刺，看起来像
   持续卡顿；按约 34 ms（且至少 4 帧）的窗口取中位数，画的是实际维持住的节奏，孤立的慢帧则
   单独计数报告。
8. **帧率与温度对齐用线性插值。** 帧序列按帧累积、遥测每秒一行，两者时钟不同；插值让
   温度曲线不会在图上变成楼梯状，避免把采样台阶误读成温度突变。
9. **宁可留空，不编数字。** 读不到的传感器和不可用的节点都写空字段，并在报表里说明原因。

## 已知限制

- 必须依赖 Shizuku。手机重启后 Shizuku 会停止，需要重新启动它。
- 只能在目标应用真正出帧时解析图层。静止画面会提示找不到渲染层，这是测量前提，不是 bug。
- 不同厂商的内核暴露的节点不同：部分设备读不到 GPU 频率、机身温度或内核帧率，对应列为空。
- 电池 `current_now` 在不同平台可能是 mA 或 µA，应用按量级判断，极端设备仍可能有偏差。
- 部分 ROM 会清理后台或悬浮窗；如果悬浮窗消失，请允许后台运行并关闭针对本应用的电池优化。
- 测量对象是所选应用当前解析到的渲染层，不是系统全局帧率，也不覆盖桌面和系统动画。
- 界面目前为中文。
- 本工具不注入、不修改目标进程，但 Shizuku 和悬浮窗在某些游戏的反作弊策略下仍可能敏感，
  是否使用请自行判断。

## 隐私

- 没有 `INTERNET` 权限，应用在技术上无法联网。
- 没有账号、埋点、崩溃上报或广告。
- 所有数据只写在设备本地；只有你主动导出并分享 HTML 时，数据才会离开设备。

## 项目结构

```text
FrameLens/
├── .github/
│   ├── workflows/ci.yml                     # push / PR：构建 debug APK
│   ├── workflows/release.yml                # v* 标签：签名构建并发布 Release
│   └── release-notes/                       # 每个发布标签的说明
├── app/
│   ├── build.gradle                         # AGP 9 / Compose / Shizuku / release 签名
│   └── src/main/
│       ├── AndroidManifest.xml              # 权限、前台服务、Shizuku Provider
│       ├── aidl/com/framelens/ISamplerService.aidl
│       ├── java/com/framelens/
│       │   ├── MainActivity.kt              # 主界面宿主
│       │   ├── OverlayService.kt            # 前台服务与悬浮窗生命周期
│       │   ├── OverlayNotification.kt       # 常驻通知
│       │   ├── SessionsActivity.kt          # 会话列表、删除、导出
│       │   ├── ReportActivity.kt            # 报表宿主
│       │   ├── SessionStats.kt              # CSV 解析与统计
│       │   ├── ReportModel.kt               # 报表模型（原生 UI 与 HTML 共用）
│       │   ├── ReportBuilder.kt             # 单文件 HTML 序列化
│       │   ├── Prefs.kt
│       │   ├── service/
│       │   │   ├── SamplerUserService.kt    # Shizuku UserService 入口
│       │   │   ├── FrameReader.kt           # SurfaceFlinger 帧解析
│       │   │   ├── Telemetry.kt             # 每次采样的遥测行
│       │   │   ├── ThermalZones.kt          # 热区发现与解析
│       │   │   ├── SessionStore.kt          # 会话目录与文件权限
│       │   │   ├── SessionAdmin.kt          # 通过 Shizuku 删除会话
│       │   │   └── Shell.kt                 # 文件读取与 shell 调用
│       │   └── ui/                          # Compose 界面（Miuix）
│       └── res/
├── gradle/wrapper/                          # Gradle 9.7.1
├── LICENSE
└── README.md
```

## 技术栈

| 组件 | 版本 / 说明 |
| --- | --- |
| 语言 | Kotlin（AGP 9 内置 Kotlin 支持） |
| UI | Jetpack Compose + [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) 0.9.4 |
| 构建 | AGP 9.4.1 / Gradle 9.7.1 / JDK 17 |
| SDK | compileSdk 37 · targetSdk 37 · minSdk 26 |
| 权限通道 | [Shizuku](https://github.com/RikkaApps/Shizuku) API 13.1.5（UserService + AIDL） |
| 发布 | GitHub Actions（CI + 标签触发的签名 Release） |
| 版本 | 0.2.1 |

## FAQ

**提示「找不到渲染层」怎么办？**
目标应用此时没有产生新帧。回到游戏让画面动起来，再点一次悬浮窗上的数字。某些应用使用
无法通过 `--latency` 读取的渲染路径时也会失败。

**为什么显示「静止」而不是 0 fps？**
静止画面每秒仍会上屏约一帧。把它显示成 0 会让人以为工具坏了，所以显示「静止」；
「--」才表示还没有测到任何数据。

**重启手机后连不上 Shizuku？**
Shizuku 重启后不会自启动。打开 Shizuku 重新启动服务，再回到 FrameLens 即可；
悬浮窗的绑定会自行重试。

**温度或 GPU 频率一直是空的？**
该节点在当前身份下不可读。Shizuku 用 root 启动时通常能读到更多；不同厂商的节点命名和
权限差异很大，应用不会用假数据填充。

**测量本身会影响帧率吗？**
帧采样每 350 ms 执行一次 `dumpsys`，遥测每秒读取若干 `/proc`、`/sys` 文件，开销远小于
渲染本身，但并非为零。悬浮窗本身是一个普通窗口，不注入目标进程。

**为什么和游戏内显示的帧率不一样？**
游戏内数字多来自引擎侧估算或短时平均，统计的是「准备提交」的帧；这里统计的是
SurfaceFlinger 记录的实际上屏时刻，并把停顿、回绕和重复帧剔除。两者口径不同，接近但不必然相等。

**数据能拿到电脑上吗？**
可以。`adb pull /data/local/tmp/framelens/<会话目录>` 直接取 CSV；报表也可以导出 HTML 后分享。

## 贡献

欢迎提交 Issue 和 Pull Request。涉及测量口径的改动，请附上修改前后的数据或设备上的对照结果，
因为这类改动最容易产生「数字看起来正常、其实算错了」的回归。请保持应用不引入网络权限和遥测上报。

## 许可证

[MIT](LICENSE) © 2026 FrameLens contributors

## 致谢

- [Shizuku](https://github.com/RikkaApps/Shizuku) — 免 root 的权限通道
- [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) — Compose Multiplatform UI 组件
- [Jetpack Compose](https://developer.android.com/compose) 与 AndroidX
