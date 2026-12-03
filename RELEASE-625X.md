# CarWithin for Android · 凯越 625X 版

把小米 CarWith 的 CarLife 画面投到 **凯越 625X** 仪表，并在手机上触控操作。

本仓库是 [CarWithin](https://github.com/xmz28/CarWithin) 的 Android fork：上游只支持
OPPO Car+ 与九号/台铃/极核等仪表，本 fork 增加了 **小米 CarWith 源、EYLink 输出、
仪表热点加入**，并把界面收敛到 625X 一条链路。

> 状态：个人自用向，已在凯越 625X 实车出画。未经长期稳定性验证，按“实验性”使用。

---

## 功能

- **画面来源**：小米 CarWith 的本机 CarLife（手机本机回环七端口，无需车机配对）
- **仪表输出**：EYLink（11113 控制 + 8200 JPEG），640×480，JPEG q80
- **热点加入**：一键加入仪表 Wi-Fi（`WifiNetworkSpecifier`），加入成功后再拉起 CarWith
- **触控**：预览画面可直接触摸操作 CarLife，支持全屏
- **文字锐化**：640×480 输出前做轻量锐化（固定 0.175），改善小字
- **诊断日志**：App 内「连接日志」显示握手/帧率/异常；支持 `adb logcat -s CarWithin`
- 单入口：桌面只保留一个图标，原 CarWith 控制台不再暴露

## 兼容性

| 项 | 说明 |
|---|---|
| 手机 | HyperOS / MIUI，需自带 CarWith 与 CarLife 组件；实测 CarWith 4.0.23 |
| 仪表 | 凯越 625X（EYLink，640×480 JPEG） |
| 其他仪表 | 未验证；上游的九号/台铃/极核预设未在本 fork 中保留入口 |
| 画面比例 | 625X 固定 640×480（4:3）；CarWith 里把「显示设置 → 分辨率 → 自定义」设为 **640×480** 时 1:1 直通，**实测最佳** |
| 帧率 | 实测约 **20 FPS**：CarWith 的 `CastFrameRateLimiter` 会动态限帧，属上游行为 |

## 安装

1. 从 Releases 下载 APK（`com.example.carwithin.kove`，可与官方 CarWithin 共存；release 构建，非 debuggable）；
2. 首次打开：**输出 → 扫二维码**，用相机对准仪表/车辆上的二维码，
   自动读取 Wi-Fi 名称、密码、仪表 IP、`key`、`mac`（扫不出时可切「手动输入」）。
3. 「当前输出」选 **凯越 625X（EYLink）**，「车机来源」选 **小米 CarWith**；
4. 仪表上打开投屏页 → 首页点 **启动本机 CarLife** → 允许加入仪表 Wi-Fi →
   CarWith 自动打开 → 进入它的「无线 CarLife」；
5. 回到 App 点 **投送 CarLife**。

> 参数只保存在本机 `SharedPreferences`，不会上传。

## 画面比例：用 CarLife+ 的分辨率设置做 4:3

625X 的投屏窗口固定 **640×480（4:3）**。想让它铺满、文字最大，不需要改 App，
在 **CarWith（CarLife+）** 里设置即可：

1. 进入 CarWith 的**显示设置**；
2. **分辨率 → 自定义**，宽高填 **640×480**；
3. 重新连接车辆（提示“重新连接车辆后生效”）。

实测 **640×480 最佳**：CarWith 会以用户设置为准（优先于车机的尺寸请求），
此时 App 的 EYLink 输出正好 1:1 直通，不缩放、无黑边，字最清楚。

> 其他 4:3 尺寸（如 1024×768）会被 CarWith 归一到 16:9（实测 1024×768 → 1024×576），
> 只有 640×480 是真正 4:3 且与仪表帧尺寸一致。

## 构建

环境：JDK 21、Android SDK Platform 35 + Build Tools 35、Gradle 8.10.2。

```bash
cd android
cp ../secret.properties.example ../secret.properties   # 填入自己的仪表参数
gradle :app:assembleDebug
```

- `secret.properties` 通过 `buildConfigField` 注入，**已在 `.gitignore` 中排除**；
  源码与仓库不含任何真实 SSID / 密码 / key / mac。
- 不填也能编译，App 首次运行时在「仪表参数」里录入即可。
- 国内网络建议在 `settings.gradle.kts` 里保留阿里云镜像（仓库已配置）。

## 目录

```
android/                     Android 工程（fork 主体）
  app/src/main/java/com/example/carwithin/
    EylinkProtocol.kt        EYLink 帧格式
    EylinkConnection.kt      11113 握手 + 8200 JPEG 发送
    EylinkOutput.kt          取预览帧 → 锐化 → JPEG → 限速发送
    HotspotJoiner.kt         加入仪表 Wi-Fi
    SourceApp.kt             OPPO Car+ / 小米 CarWith 入口
    TextSharpener.kt         轻量锐化
    vendor/carlife/          CarLife 2.0 车机端协议栈（CarNine 衍生）
  secret.properties.example  参数模板
FORK-625X.md                 开发记录（协议、实测、排障）
RELEASE-625X.md              本文件
```

## 已知限制

- CarWith 数据面实测约 20 FPS；它的「投屏帧率 30/60」只是上限，动态限帧器会压到 20。
- 625X 只接受 **640×480 JPEG**，更高分辨率黑屏。
- 625X 不回传仪表触控与手把按键，操作在手机端完成。
- CarWith 4.0.x 没有旧的 `CarlifeAdbActivity` 自动入口，需要在 CarWith 里手动点
  「无线 CarLife」；App 会先打开 CarWith 设置/界面。
- 720p 源、较高 JPEG 质量会增加延迟；本版固定 848×480 请求、q80。
- 长时间投屏、断网重连、不同 CarWith 版本仍需实测。

## 隐私与安全

- 仓库不含车辆 SSID、密码、二维码 key/mac、设备序列号、个人路径与截图。
- `secret.properties` 不入库；发布 APK 也不包含这些值。
- App 只申请相机（仅扫码）、Wi-Fi/网络与前台服务相关权限；位置仅旧系统扫描 Wi-Fi 用。
- 诊断日志可能包含 SSID 与仪表 IP，反馈前请自行打码。

## 变更记录

当前发布版本：**1.4.5**（`versionCode 27`）。

> 只列新增与修复；调整、移除、撤回的版本不在此记录。

| 版本 | 内容 |
|---|---|
| 1.0.0 | 首个可运行版本：CarWith 源 + EYLink 输出 + 加入仪表 Wi-Fi |
| 1.0.1 | 修复握手成功后 JPEG 未发送、仪表停在“加载中” |
| 1.0.2 | JPEG 画质提升到 q85 |
| 1.0.3 | 增加文字锐化预处理 |
| 1.0.9 | 锐化改为亮度增量近似，CPU 约减半 |
| 1.2.0 | 对齐旧版握手（视频心跳、HU 统计与身份），降低投屏延迟 |
| 1.3.0 | 设置收敛：固定 q80、锐化 0.175、848×480 源、等比填充 |
| 1.3.3 | 点「启动本机 CarLife」先加入仪表 Wi-Fi，成功后再拉起 CarWith |
| 1.3.4 | 参数外置到 `secret.properties` + 「仪表参数」弹窗；发布包不含敏感值 |
| 1.4.2 | 「仪表参数」升级为**扫二维码**：相机扫码自动填 Wi-Fi/key/mac，保留手动输入 |
| 1.4.3 | 修复扫码预览不显示/无响应；JPEG 固定 q80；输出名称简化为「凯越 625X」 |
| 1.4.4 | 修复二维码识别：改用 `ImageProxy.toBitmap()` 解码（旋转+反色回退），扫码可用 |
| 1.4.5 | CameraX 升到 1.4.2（native 库 16KB 对齐）；改为 release 签名构建，消除启动时的“16 KB 对齐”兼容性弹窗 |

## 许可与致谢

- 本 fork 与上游一致，按 **AGPL-3.0-only** 分发；再分发 APK 时必须同时提供对应源码。
- 上游：[xmz28/CarWithin](https://github.com/xmz28/CarWithin)（AGPL-3.0）
- CarLife 车机端协议栈与 H.264 解码衍生自 [CarNine](https://github.com/xiaolu5hao/CarNine)（Apache-2.0），声明保留在 `android/app/src/main/assets/licenses/`。
- EYLink 协议来自对凯越 625X 的抓包与实测。

## 免责声明

本项目与小米、凯越、百度、九号等厂商无官方关联；修改车机投屏可能影响保修与行车安全，
请勿在骑行/驾驶中操作手机。使用风险自负。
