# P2P Arcade（Android 原生 FBNeo + 连接码 P2P / GGPO 回滚对战）

基于开源 **FBNeo (FinalBurn Neo)** 核心打造的 Android 原生街机模拟器与点对点联机项目，支持**单机打电脑**与**6 位连接码好友 P2P 对战**（内置 GGPO 回滚同步与中继兜底）。

## 核心功能
1. **真实 FBNeo 街机核心（Android NDK）**
   - 通过 `android/app/src/main/cpp/libretro_jni.cpp` 动态加载官方开源 `libfbneo_libretro_android.so`（支持 `arm64-v8a` / `armeabi-v7a`）。
   - 支持系统文件选择器直接导入你自己的街机 `.zip` ROM 与 BIOS（如 NeoGeo 游戏需导入 `neogeo.zip`）。
   - 支持等比缩放视频渲染、`AudioTrack` 低延迟立体声音频输出、触屏虚拟按键以及蓝牙/USB 手柄。
2. **单机打电脑 & 好友连接码互连**
   - **单机打电脑**：导入 ROM 后点击「单机启动（打电脑）」直接开玩。
   - **好友对战**：打开 App 自动分配 6 位易读连接码（如 `K8M-492`），复制发给好友即可连过来；或输入好友连接码直接连过去。
3. **UDP NAT 打洞 + 中继兜底 + GGPO 回滚同步**
   - 复用同一 `DatagramSocket` 完成公网 UDP 探测与双向打洞；遇对称 NAT 2.5 秒自动切至 Go 服务端 UDP 中继兜底。
   - `RollbackManager` 维护 8 帧状态快照环形缓冲，预测远程输入并在预测偏差时静默回滚重演，减少跨网顿挫。
4. **GitHub Actions 全自动构建**
   - 推送代码后自动运行 Go 服务端测试、拉取最新 `fbneo_libretro_android.so`、编译 NDK + Android Debug APK 并上传为 Actions Artifact，直接下载安装即可。

## 快速使用

### 1. 启动连接码信令服务器（好友对战需要）
```bash
cd server
go test -v ./...
go run . -tcp :7788 -udp :7789
```
> 公网部署时请放行云服务器的 **TCP 7788** 与 **UDP 7789** 端口。

### 2. 本地编译完整 Android APK
```bash
./scripts/fetch_fbneo_android.sh   # 拉取官方开源 FBNeo 核心到 jniLibs
cd android
gradle assembleDebug
```
产物位于 `android/app/build/outputs/apk/debug/app-debug.apk`（也可直接在 GitHub 仓库的 **Actions** 页面下载自动构建好的 `p2p-arcade-android-fbneo-apk`）。

### 3. 手机端上手步骤
1. 安装 APK，点击 **「选择 ROM (.zip)」** 导入你自己的街机 ROM（若是 NeoGeo 游戏，再点 **「导入 BIOS (.zip)」** 导入 `neogeo.zip`）。
2. 想单人玩：直接点 **「单机启动（打电脑）」**，按 `COIN` 投币、`START` 开始。
3. 想跟好友对战：双方导入同一个 ROM，填好同一个信令服务器地址，一方把**我的连接码**发给另一方，另一方输入后点 **「连线好友开始对战」** 即可。
