# FireOps 自托管媒体服务

一套与 FireOps Android App 配套的 LiveKit 媒体平面：无人机仍使用 DJI MSDK RTMP 推流，指挥中心通过 WebRTC 低延迟观看；远程实时喊话走独立 LiveKit 音频房间；EMQX 仅传输控制命令、ACK 和状态。

## 架构

```text
DJI 无人机 / 遥控器
  ├─ RTMP ───────────────> LiveKit Ingress ─> LiveKit 视频房 ─> 指挥台 WebRTC
  ├─ DJI Opus <─────────── App PCM 转换 <──── LiveKit 音频房 <─ 指挥台麦克风
  ├─ EMQX audio/cmd、live/cmd <────────────── 媒体网关 / 指挥台
  └─ EMQX audio/ack、live/ack、media/status ─> 媒体网关 / 运维系统

LiveKit Egress ─> 服务端 MP4 录像（recordings/）
```

- MQTT 不承载持续音频或视频。
- 音频文件通过 HTTP(S) 下载，App 限制 20 MiB 并校验 SHA-256。
- 本地实时喊话、远程 TTS、文件播放和 RTC 使用同一个互斥会话。
- 正式模式下，App 自动从网关取得设备专属 RTMP Ingress URL，并在推流成功后请求开始录像。

## 组件与端口

| 组件 | 默认端口 | 用途 |
| --- | --- | --- |
| 媒体网关 / 指挥台 | TCP 8090 | 鉴权、Token、命令、ACK、健康检查、静态网页 |
| LiveKit Signal | TCP 7880 | WebSocket 信令，生产环境应通过 WSS 暴露 |
| LiveKit RTC | TCP 7881、UDP 50000-50100 | 实时媒体 |
| RTMP Ingress | TCP 1935 | 接收 DJI RTMP 推流 |
| Redis | 仅容器网络 | LiveKit/Ingress/Egress 协调 |
| EMQX | 已有 8883 等 | 命令和回执，不由本 Compose 重复部署 |

防火墙只需开放实际使用的端口；Redis 不应暴露到公网。UDP 范围可与 `livekit.yaml` 一起缩小，但要评估并发媒体路数。

## 1. 启动

建议使用支持 Docker Compose v2 的 Linux 服务器。Windows 本机没有 Docker 时，可运行单元测试，但不能据此认定 LiveKit 媒体链路已验收。

```bash
cd deploy/livekit
cp .env.example .env
```

编辑 `.env`，至少替换：

- `LIVEKIT_API_SECRET`：不少于 32 位的随机密钥；
- `FIREOPS_MEDIA_API_KEY`：独立的媒体网关密钥；
- `PUBLIC_HOST`：服务器实际局域网 IP 或公网 DNS；
- `LIVEKIT_PUBLIC_URL`、`RTMP_PUBLIC_BASE_URL`、`CONSOLE_PUBLIC_URL`：App 和指挥台实际可访问地址；
- EMQX 地址与专用账号。

生成随机密钥示例：

```bash
openssl rand -hex 32
```

启动并检查：

```bash
docker compose --env-file .env up -d --build
docker compose --env-file .env ps
docker compose --env-file .env logs -f gateway livekit ingress egress
curl http://127.0.0.1:8090/healthz
```

镜像默认跟随 `latest` 以便首次部署。首次验证通过后，请在 `.env` 中用 `LIVEKIT_SERVER_VERSION`、`LIVEKIT_INGRESS_VERSION`、`LIVEKIT_EGRESS_VERSION` 固定已验收版本，再进行后续升级。

## 2. 配置 Android App

进入「设置 → LiveKit 托管媒体与远程喊话」：

| 设置 | 示例 |
| --- | --- |
| 启用自托管媒体网关 | 开启；演示沙盒仍使用本地模拟 |
| 媒体网关地址 | `http://192.168.2.63:8090` |
| 媒体网关 API Key | 与 `.env` 的 `FIREOPS_MEDIA_API_KEY` 一致 |
| LiveKit WebSocket 地址 | `ws://192.168.2.63:7880` |
| 直播断流自动重连 | 开启 |
| 最大重连次数 | 默认 8，允许 0-20 |

连接真实服务前关闭「本地演示沙盒」。原 RTMP 前缀仅用于演示/回退；托管模式下由 Ingress 动态分配。

App 每 2 秒上报 `uav/{rcSn}/media/status`，包括推流状态、FPS、码率、重连次数、最后错误、喊话状态和 RTC 连接状态。

## 3. 指挥中心

打开：

```text
http://SERVER:8090/console/
```

输入设备 SN 和媒体 API Key 后可：

1. 连接实时视频；
2. 开启浏览器麦克风，进行远程实时喊话（发布音轨后自动下发 `RTC_START`，关闭时下发 `RTC_STOP`）；
3. 下发远程 TTS、停止喊话；
4. 启动/停止直播、切换镜头、修改画质；
5. 查看 MQTT 最终 ACK；
6. 开始/停止 MP4 录像并查看发布端是否在线。

API Key 只保留在页面内存，不写入 LocalStorage。浏览器麦克风通常要求 HTTPS 安全上下文；`localhost` 调试除外。

## 4. EMQX ACL 建议

遥控器账号只允许自己的 Topic：

```text
uav/{rcSn}/status          publish
uav/{rcSn}/telemetry       publish
uav/{rcSn}/cmd             subscribe
uav/{rcSn}/cmd/ack         publish
uav/{rcSn}/ptz             subscribe
uav/{rcSn}/audio/cmd       subscribe
uav/{rcSn}/audio/ack       publish
uav/{rcSn}/live/cmd        subscribe
uav/{rcSn}/live/ack        publish
uav/{rcSn}/media/status    publish
```

媒体网关账号需要：

```text
uav/+/audio/cmd            publish
uav/+/live/cmd             publish
uav/+/audio/ack            subscribe
uav/+/live/ack             subscribe
uav/+/media/status         subscribe（如需在服务端展示）
```

不要使用通配符账号让任意遥控器控制其他设备。

## 5. 命令协议

### 远程 TTS

Topic：`uav/{rcSn}/audio/cmd`，QoS 1。

```json
{
  "reqId": "唯一请求 ID",
  "ts": 1780000000000,
  "orderId": "可选架次 ID",
  "action": "TTS",
  "text": "请立即撤离危险区域",
  "volume": 80,
  "loop": false
}
```

音频动作：`TTS`、`PLAY_URL`、`RTC_START`、`RTC_STOP`、`STOP`、`VOLUME`、`PLAY_MODE`。

`PLAY_URL` 额外接受 `url` 和 64 位 `sha256`。下载进度与 DJI 上传进度通过 `audio/ack` 返回。

### 直播控制

Topic：`uav/{rcSn}/live/cmd`，QoS 1。

```json
{
  "reqId": "唯一请求 ID",
  "ts": 1780000000000,
  "orderId": "执行中工单 ID",
  "action": "SET_QUALITY",
  "qualityCode": 2
}
```

直播动作：`START`、`STOP`、`RECONNECT`、`SET_QUALITY`、`CAMERA_CYCLE`。除 `STOP` 外都需要活动架次；命令架次与当前架次不一致时拒绝。

所有命令有效期 15 秒，`reqId` 去重。ACK 状态包括 `ACCEPTED`、`DOWNLOADING`、`UPLOADING`、`COMPLETED`、`FAILED`、`EXPIRED`、`DUPLICATE`。

## 6. 录像

- 文件位于宿主机 `deploy/livekit/recordings/fireops-video-{device}/`。
- App 推流成功后自动请求录像；指挥台也可手动控制。
- 当前录像索引保存在网关进程内，文件本身持久化。网关重启后可重新发起录像；生产环境建议把索引接入数据库。
- 请按业务要求配置磁盘告警、生命周期清理和访问权限，避免录像占满系统盘。

## 7. 生产 TLS

公网或跨网段部署时，在 LiveKit 与网关前放置支持 WebSocket 的反向代理：

- `https://media.example.com` → 网关 8090；
- `wss://rtc.example.com` → LiveKit 7880；
- App 的网关与 LiveKit 地址、`.env` 的公开 URL 同步改为 HTTPS/WSS；
- 浏览器指挥台也必须使用 HTTPS，才能稳定获得麦克风权限；
- RTMP 公网场景建议改用受保护的 RTMPS/专用链路，并限制推流来源。

不要在生产环境使用示例 Key、开发 TLS 信任模式或裸露的 Redis。

## 8. 测试与验收

服务端测试：

```bash
cd deploy/livekit/gateway
python -m venv .venv
. .venv/bin/activate
pip install -r requirements-dev.txt
pytest -q
```

真机联调顺序：

1. 网关健康检查返回 `ok=true`，EMQX ACK 监听显示已连接。
2. 指挥台获取 provision，确认音频房、视频房和 RTMP URL 均按设备隔离。
3. DJI 推流后，`/health` 中 `publisherOnline=true` 且发布轨道数大于 0；指挥台可实时观看。
4. 暂停无人机网络，观察 App 的退避重连与 `media/status`；手动 `STOP` 后不得再次自动拉起。
5. 指挥台开启麦克风，确认真机喇叭声音清晰、延迟可接受、无明显持续累积延迟。
6. 远程 TTS、文件 URL 下载和哈希错误拦截均收到正确 ACK。
7. 本地喊话、TTS、RTC 连续切换，任一时刻只有一路音源；切换抽屉页面不应中断远端会话。
8. 检查 MP4 可播放、时长连续、磁盘权限正确；完成弱网、断网、进程重启和长时间运行测试。

真实 DJI 遥控器、飞机和喊话器未接入前，模拟器与单元测试只能证明代码和仿真逻辑，不能替代媒体链路或飞行安全验收。
