# 系统架构与扩展路线图

## 1. 整体架构

```
  Android (P1 房主)                                Android (P2 客机)
  ┌─────────────────────────┐                      ┌─────────────────────────┐
  │ MainActivity (连接码 UI) │                      │ MainActivity (输入好友码) │
  │ GameActivity (60fps)    │                      │ GameActivity (60fps)    │
  │ P2PNetplayEngine (UDP)  │◄══ P2P UDP 直连 ════►│ P2PNetplayEngine (UDP)  │
  │ EmulatorCore / FBNeo    │                      │ EmulatorCore / FBNeo    │
  └───────────┬─────────────┘                      └────────────┬────────────┘
              │ TCP :7788 (NDJSON 信令)                         │
              │ UDP :7789 (NAT Probe / Relay 兜底)              │
              ▼                                                 ▼
            ┌─────────────────────────────────────────────────────┐
            │         Go Signaling + UDP Probe/Relay Server       │
            │  - 6位连接码分配 (XXX-XXX)                           │
            │  - 好友码配对 & 交换公网 UDP Endpoint                │
            │  - 对称 NAT 时的低延迟 UDP Relay 兜底                │
            └─────────────────────────────────────────────────────┘
```

## 2. 协议规范

### TCP 信令（端口 `7788`，每行一条 JSON）
- 客户端注册：`{"type":"hello","client_name":"Player1","rom_hash":"kof97"}`
- 服务端分配连接码：`{"type":"welcome","code":"K8M-492","token":"a1b2c3d4","udp_port":7789}`
- 好友发起连线：`{"type":"connect","target_code":"K8M-492","rom_hash":"kof97"}`
- 双方收到配对通知：`{"type":"match_ready","session_id":1001,"role":1,"peer_code":"X3P-719","peer_udp":"1.2.3.4:54321","relay_udp_port":7789,"rom_hash":"kof97"}`

### UDP 数据面（端口 `7789`，紧凑二进制）
所有包头为 `0x50 0x32` (`"P2"`) + `1B type`：
- `0x01 PROBE`：`[8B token]` — 上报本机 UDP 端口给服务器
- `0x02 PROBE_ACK`：`[public ip:port]` — 服务器返回公网端点
- `0x03 PUNCH` / `0x04 PUNCH_ACK`：`[4B session_id][1B role]` — 双向同时打洞
- `0x05 INPUT`：`[4B session_id][1B role][4B frame][2B input_mask][1B hist_cnt][hist_cnt*2B]` — 16-bit 街机按键 + 4 帧冗余历史
- `0x06 PING` / `0x07 PONG`：`[4B session_id][8B timestamp_ms]` — 实时 RTT 测速
- `0x10 RELAY_WRAP`：`[4B session_id][1B sender_role][inner_packet]` — 无法打洞时的服务端中继包装

## 3. 下一阶段：接入真实 FBNeo 街机核心（Android）
当前已通过 `EmulatorCore` 接口和 `LibretroBridge` 预留接入点，只需三步即可运行真实街机 ROM：
1. 获取/编译 `libfbneo_libretro_android.so`（支持 `arm64-v8a`），放入 `android/app/src/main/jniLibs/arm64-v8a/`。
2. 增加一个约 200 行的 C++ JNI 胶水层（`libretro_jni.cpp`），将 `retro_run()`、`retro_serialize()`/`retro_unserialize()`、RGB565/XRGB8888 帧缓冲以及 Oboe 音频接到 `EmulatorCore`。
3. 在 `GameActivity` 中将 `PrototypeArenaCore()` 替换为 `LibretroFBNeoCore(romPath)`，并在 `P2PNetplayEngine` 上启用基于 `saveState()/loadState()` 的 GGPO 回滚逻辑（检测到远程预测输入不一致时回滚重演最多 6~8 帧）。

## 4. 后续扩展：iOS 端复用方案
- **信令与 UDP 协议 100% 复用**：iOS 端使用原生 `Network.framework`（`NWConnection` / `NWListener`）实现完全相同的 TCP NDJSON + UDP 二进制协议，**Android 与 iOS 可直接通过连接码跨平台互连**。
- **核心共享**：iOS 端集成同一个开源 `FBNeo libretro` 核心（静态链接为 `FBNeo.xcframework`，因为 iOS App Store 禁止运行时动态加载 `.dylib`），渲染使用 `Metal`，音频使用 `AVAudioEngine`。
- **打包**：需在 macOS + Xcode 环境（或 GitHub Actions `macos-latest`）编译签名。
