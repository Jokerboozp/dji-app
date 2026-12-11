
# FireOps 无人机消防作业遥控器

基于 Kotlin 与 DJI Mobile SDK V5 的横屏无人机作业应用，覆盖工单执行、航线规划、消防灭火、远程控制、实时遥测、手动报警和机载喊话等业务。

应用采用单驾驶舱布局，右侧业务抽屉集中承载工单、航线、喊话、EMQX 和设置功能。当前使用浅色航空指挥台主题，并同时提供：

- **模拟器模式**：无需无人机即可体验界面、工单流程、仿真飞行、EMQX 回环和 Cesium 地形校核。
- **真机模式**：在 `arm64-v8a` DJI 遥控器上接入官方 MSDK、UXSDK、WPMZ 和真实硬件网关。

> 当前版本已通过 JVM 单元测试和 Android 模拟器验证。真实无人机飞行、视频流、喊话、RTMP 和 WPMZ 任务仍须在正式外场部署前完成硬件联调与安全验收。

## 主要功能

- **驾驶舱与飞行状态**：主/副视场、姿态 HUD、态势小地图、直播状态、任务控制栏和官方 UXSDK 飞控组件。
- **工单全流程**：工单筛选与详情、飞手选择、起飞前校验、多架次、暂停/继续、人工接管、结单与离线补偿。
- **消防灭火**：火点选择、手动火点输入、Cesium H5 路径最高点校核、防撞山安全裕量检查和两点 WPMZ/KMZ 生成。
- **航线规划**：高德 3D 地图、POI、定位、交互式画布、中点插点、删点、反转、KML/GeoJSON/WPMZ 编解码与上传。
- **EMQX MQTT 5.0**：500 ms 遥测、Retained 在线状态、LWT 遗嘱、远程指令 ACK、幂等与过期拦截、PTZ 自动停转。
- **手动报警**：PixelCopy 应用内截屏、画笔标注、激光测距/云台三角推算目标点和图片上传，无需系统录屏授权弹窗。
- **机载喊话**：本地/WebRTC 实时语音、远程 TTS、远程音频 URL、音量、单次/循环播放及流式 WAV 录音管理。
- **完整媒体平面**：LiveKit 低延迟观看与远程喊话、RTMP Ingress、服务端 MP4 录像、指挥中心网页。
- **运维能力**：直播自动重连与远控、媒体 ACK/状态上报、TLS 策略、DataStore 配置持久化、滚动黑匣子日志和 ZIP 导出。

## 技术栈

| 分类 | 实现 |
| --- | --- |
| 语言与架构 | Kotlin 2.1.0、JDK 17、XML/ViewBinding、Hilt、协程/Flow |
| Android | minSdk 24、targetSdk/compileSdk 35 |
| DJI | MSDK V5.17.0、官方 UXSDK V5、WPMZ 1.0.4.0 |
| 网络 | Retrofit、OkHttp、HiveMQ MQTT 5.0 Client |
| 实时媒体 | LiveKit Android SDK、RTMP Ingress、WebRTC、LiveKit Egress |
| 自托管服务端 | FastAPI、Python 3.13、Docker Compose、Redis、原生指挥台 H5 |
| 地图与地形 | 高德 3D/定位/搜索、MapLibre、Cesium H5 + JSBridge |
| 数据与日志 | DataStore、Kotlin Serialization、Timber、按天 gzip 日志 |
| 构建与测试 | AGP 8.7.0、Gradle Version Catalog、KSP、JUnit4、Turbine |

## 工程结构

```text
dji-app/
├── app/                         # FireOps 主应用
│   └── src/
│       ├── main/
│       │   ├── assets/          # Cesium 沙盒 H5
│       │   ├── java/com/dji/fireops/
│       │   │   ├── application/ # 运行环境与硬件初始化
│       │   │   ├── data/        # 工单仓库、配置与离线同步
│       │   │   ├── di/          # Hilt 依赖注入
│       │   │   ├── dji/         # 真机网关与仿真飞行引擎
│       │   │   ├── domain/      # 强类型模型、端口与安全校验
│       │   │   ├── feature/     # 工单、航线、遥测、报警等业务
│       │   │   ├── network/     # REST、TLS 与 EMQX
│       │   │   └── ui/          # 驾驶舱、主题组件与 ViewModel
│       │   └── res/             # 浅色主题、布局与矢量资源
│       └── test/                # JVM 单元测试
├── dji-uxsdk/                   # 官方 DJI UXSDK V5 独立模块
├── deploy/livekit/              # LiveKit、Ingress、Egress、媒体网关与指挥台
├── gradle/libs.versions.toml    # 统一依赖版本
└── local.properties             # 本机 SDK、Key 与签名配置（不入库）
```

关键实现入口：

| 内容 | 文件 |
| --- | --- |
| 主驾驶舱 | `app/src/main/java/com/dji/fireops/ui/FlightActivity.kt` |
| 任务状态机 | `app/src/main/java/com/dji/fireops/feature/flight/MissionOrchestrator.kt` |
| 真机/仿真环境切换 | `app/src/main/java/com/dji/fireops/application/DjiRuntimeEnvironment.kt` |
| EMQX 客户端 | `app/src/main/java/com/dji/fireops/network/mqtt/EmqxClientManager.kt` |
| 远程媒体控制与状态 | `app/src/main/java/com/dji/fireops/feature/media/MediaCommandCoordinator.kt` |
| WebRTC 远程喊话 | `app/src/main/java/com/dji/fireops/feature/media/LiveKitRemoteVoiceController.kt` |
| 自托管部署与联调 | `deploy/livekit/README.md` |
| 11 个 HTTP OpenAPI | `app/src/main/java/com/dji/fireops/network/http/OpenApiService.kt` |
| 航线与 WPMZ | `app/src/main/java/com/dji/fireops/feature/route/` |
| 灭火规划与地形校核 | `app/src/main/java/com/dji/fireops/feature/orders/FirefightingPlanFragment.kt`、`feature/terrain/` |

## 环境要求

- JDK 17。
- Android SDK Platform 35 与对应 Build Tools。
- 可使用项目内 Gradle Wrapper，无需单独安装 Gradle。
- 模拟器验证建议使用 `x86_64` 镜像；真机发布包仅包含 `arm64-v8a`。

## 本机配置

在项目根目录创建或编辑 `local.properties`。该文件已被 `.gitignore` 排除，不要提交真实 Key、密码或签名文件。

```properties
sdk.dir=E:\\AndroidSDK

DJI_API_KEY=your_dji_app_key
AMAP_API_KEY=your_amap_key
MAPLIBRE_TOKEN=your_maplibre_token

# 可选：正式 Release 签名
RELEASE_STORE_FILE=C:\\path\\to\\release.jks
RELEASE_STORE_PASSWORD=your_store_password
RELEASE_KEY_ALIAS=your_key_alias
RELEASE_KEY_PASSWORD=your_key_password
```

也可以通过 Gradle 参数传入 `-PDJI_API_KEY=...`、`-PAMAP_API_KEY=...` 和 `-PMAPLIBRE_TOKEN=...`。

说明：

- 仅浏览模拟器界面时，占位 Key 不影响仿真模式。
- 真机运行 DJI MSDK 前必须配置有效 `DJI_API_KEY`。
- 未配置有效高德 Key 时，航线相关界面可使用交互式演示画布；真实地图、POI 和定位需要有效 `AMAP_API_KEY`。
- 未配置正式签名时，Release 构建回退到 Debug 签名，不应用于外场正式发布。

## 构建与测试

Windows PowerShell：

```powershell
$env:JAVA_HOME = "C:\Program Files\Zulu\zulu-17"

# 单元测试
.\gradlew.bat :app:testDebugUnitTest

# Debug APK（arm64-v8a + x86_64）
.\gradlew.bat :app:assembleDebug

# Release APK（arm64-v8a，R8 混淆）
.\gradlew.bat :app:assembleRelease
```

macOS / Linux 将上述命令中的 `.\gradlew.bat` 替换为 `./gradlew`。

构建产物：

```text
app/build/outputs/apk/debug/app-debug.apk
app/build/outputs/apk/release/app-release.apk
```

当前测试覆盖任务状态机、起飞前校验、坐标与高度、安全裕量、目标点计算、KML/GeoJSON/WPMZ、REST、Cesium 合约、EMQX 遥测与远程指令、直播退避、媒体配置和 PCM 重采样，共 11 个测试类、42 项 JVM 测试。媒体服务端另有 8 项 FastAPI/Ingress/Token/ACK/错误码测试。

## 在 Android 模拟器中运行

1. 创建并启动一个 `x86_64` Android 模拟器。
2. 安装 Debug APK：

   ```powershell
   adb install -r app\build\outputs\apk\debug\app-debug.apk
   ```

3. 明确启动主驾驶舱：

   ```powershell
   adb shell am start -n com.dji.fireops/.ui.FlightActivity
   ```

应用会自动进入 `SIM 仿真 + 演示沙盒`，可直接体验：

- 演示工单和仿真飞行；
- 航线编辑、KML/WPMZ 相关界面；
- PixelCopy 截屏与涂鸦报警；
- EMQX 回环遥测、指令和 ACK；
- Cesium 地形最高点测算；
- 喊话器与全部运维设置。

Debug 构建包含 LeakCanary。为避免启动到其诊断页面，建议使用上面的显式 `am start` 命令。

## 模拟器与真机模式

| 项目 | 模拟器 / 仿真 | DJI 真机 |
| --- | --- | --- |
| ABI | `x86_64` | `arm64-v8a` |
| 飞行数据 | 仿真飞行引擎 | DJI 飞机与遥控器 |
| 视频区域 | 仿真 FPV/HUD | 官方 UXSDK 与真实视频流 |
| 工单数据 | 内置演示工单 | OpenAPI 服务端 |
| EMQX | 本地回环沙盒 | `mqtts://` 或 `wss://` Broker |
| Cesium | 本地 H5 沙盒 | 配置的 Cesium H5 服务 |

仿真和 Debug 默认开启演示模式。连接真实服务时，在「设置」中关闭「本地演示沙盒」，并配置：

- HTTP REST Base URL；
- EMQX Broker、用户名、密码和 TLS 信任策略；
- Cesium H5 地址；
- LiveKit 媒体网关、API Key、WebSocket 地址、自动重连与最大重试次数；
- RTMP 推流前缀与码率（演示/回退）；
- 航线、返航、失联和消防安全参数。

## 服务端协议概览

HTTP 工单与文件业务保留在 `OpenApiService`，实时遥测和远程飞行控制使用 EMQX MQTT 5.0，不再依赖旧版 HTTP 位置轮询或 WebSocket 远控。

`{rcSn}` 为遥控器 SN：

| Topic | 方向 | QoS / Retained | 用途 |
| --- | --- | --- | --- |
| `uav/{rcSn}/status` | App → Server | QoS 1，Retained | 在线/任务状态，支持 LWT 离线遗嘱 |
| `uav/{rcSn}/telemetry` | App → Server | QoS 0，非 Retained | 500 ms 紧凑遥测帧 |
| `uav/{rcSn}/cmd` | Server → App | QoS 1 | 起飞、暂停、继续、停止、返航等指令 |
| `uav/{rcSn}/cmd/ack` | App → Server | QoS 1，非 Retained | 指令接收、进度、完成或拒绝回执 |
| `uav/{rcSn}/ptz` | Server → App | QoS 0 | 云台控制，带 600 ms 自动停止看门狗 |
| `uav/{rcSn}/audio/cmd` | Server → App | QoS 1 | TTS、远程音频、RTC、音量和停止命令 |
| `uav/{rcSn}/audio/ack` | App → Server | QoS 1 | 音频受理、下载、上传、完成或失败回执 |
| `uav/{rcSn}/live/cmd` | Server → App | QoS 1 | 直播启动、停止、重连、画质和镜头控制 |
| `uav/{rcSn}/live/ack` | App → Server | QoS 1 | 直播命令回执 |
| `uav/{rcSn}/media/status` | App → Server | QoS 1 | FPS、码率、重连次数、错误与 RTC 状态，2 秒周期 |

远程指令具有有效期和幂等控制；远程起飞可配置为需要飞手在 10 秒内人工确认，超时默认拒绝。持续媒体不经过 MQTT，完整协议与部署见 `deploy/livekit/README.md`。

## 外场部署前检查

1. 配置正式 DJI、高德和 MapLibre Key，以及独立 Release 签名。
2. 在目标 `arm64-v8a` 遥控器上验证 MSDK 注册、USB Accessory、相机索引、视频流和官方 UXSDK 组件。
3. 验证真实 WPMZ/KMZ 上传、起飞、暂停、继续、返航、结单与进程恢复。
4. 验证 PixelCopy 对真实视频 `SurfaceView` 的截屏效果。
5. 按 `deploy/livekit/README.md` 验证 Opus/WebRTC 实时喊话、远程 TTS、WAV 播报、RTMP 推流、低延迟观看、自动重连和服务端录像。
6. 核对服务端 OpenAPI、EMQX Topic/载荷、TLS 证书和 Cesium JSBridge 合约。
7. 在受控环境完成全部安全测试后，再进行真实飞行；模拟器通过不等同于飞行安全认证。

## 日志与诊断

应用使用 Timber 与滚动文件日志记录运行信息，支持按天 gzip 归档和从设置页导出 ZIP。Debug 构建集成 LeakCanary。

排查模拟器崩溃：

```powershell
adb logcat -d -s AndroidRuntime:E FATAL:E
```

## 许可证与第三方组件

DJI MSDK、UXSDK、WPMZ、高德 SDK、MapLibre 及其他第三方依赖分别遵循其原始许可条款。`dji-uxsdk` 作为独立官方库模块引入，业务代码不直接修改其源码。
