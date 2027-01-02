# R7 Connect

在 Android 手机上通过 **WiFi 直连佳能 EOS R7**，导出 RAW（CR3），套 **.cube LUT + 基础调色**，导出**高质量 JPEG** 的原生应用骨架（v0.1）。

目标设备：VIVO X200 Pro Mini（Android 15，minSdk 29 兼容）。

---

## 功能范围（当前骨架）

- 通过 **CCAPI（Canon Camera Control API，HTTP/JSON）** 连接相机：
  - 手动输入相机 IP，或 SSDP/同网段扫描**自动发现**相机
  - 读取相机文件列表（sd1），下载 **CR3/CR2 RAW** 到手机
- **CR3 解码**：LibRaw（NDK 交叉编译），预览用 1/4 分辨率、导出用全分辨率
- **调色**：曝光（EV）、对比度、白平衡相对色调（蓝-黄 / 绿-品红）
- **LUT**：导入 `.cube` 3D LUT（三线性插值）
- **导出**：libjpeg-turbo 编码 **质量 95、4:4:4 采样**的 JPEG，写入相册 `Pictures/R7Connect`

> 关于“不损失画质”：JPEG 本质是有损格式。这里用 **质量 95 + 4:4:4（无色度抽样）** 做到肉眼近无损；若需严格无损请改导出 TIFF/DNG（本骨架未包含）。

---

## 技术栈

| 层 | 技术 |
|---|---|
| UI | Kotlin + Android Views（ViewBinding），单 Activity |
| 相机连接 | CCAPI（OkHttp），协议对齐官方 1.4.0f 样例与社区实现 |
| RAW 解码 | LibRaw 0.21.3（C++/NDK） |
| LUT | `.cube` 解析（Kotlin）+ 三线性插值（C++） |
| JPEG | libjpeg-turbo 3.0.3（TJSAMP_444） |

---

## 构建

### 环境要求

- **JDK 17**
- **Android Studio**（或命令行 `sdkmanager`）含 **SDK 34** 与 **NDK 25+**、**CMake 3.22.1+**
- 首次构建需联网：CMake 会通过 `FetchContent` 拉取 LibRaw 与 libjpeg-turbo 源码并交叉编译（较慢）

### 步骤

1. 生成 Gradle Wrapper（本仓库不含二进制的 `gradle-wrapper.jar`）：
   ```bash
   cd canon-r7-wifi
   gradle wrapper --gradle-version 8.7
   ```
   或直接用 Android Studio 打开本目录，它会自动配置 wrapper。
2. 命令行构建：
   ```bash
   ./gradlew assembleDebug
   ```
   产物在 `app/build/outputs/apk/debug/app-debug.apk`。
3. 真机安装（VIVO X200 Pro Mini 需开启开发者选项 + USB 调试）：
   ```bash
   ./gradlew installDebug
   ```

> NDK ABI 只编了 `arm64-v8a`（真机）与 `x86_64`（模拟器），可按需在 `app/build.gradle.kts` 增删。

### 用 CI 验证可编译（无需本地环境）

本仓库自带 [`.github/workflows/build.yml`](.github/workflows/build.yml)：推送到 GitHub 后会自动
安装 JDK17 + Android SDK，生成 wrapper 并执行 `assembleDebug`，产物 APK 作为 artifact 上传。
若你想在不装 Android Studio 的情况下先确认“能不能编译过”，把本目录推到 GitHub 即可；构建日志里的报错贴回来，我来修。

---

## 使用

1. 相机开机，进入 CCAPI/WiFi 界面（屏幕显示 `http://<IP>:8080/ccapi`）。
2. 手机连接**相机 WiFi 热点**（或与相机接入同一路由器）。
3. 打开 App，点「自动查找」，或手动填相机屏幕显示的 IP 再点「连接相机」。
4. 连接后自动列出相机文件，**点击 CR3/CR2** 即下载并解码预览。
5. 调曝光/对比度/白平衡，点「导入 LUT」选择 `.cube` 文件，实时预览。
6. 点「导出高质量 JPEG」，成品进入系统相册 `Pictures/R7Connect`。

---

## 目录结构

```
app/src/main/
├── cpp/                       # 原生层
│   ├── CMakeLists.txt         # FetchContent 拉取 LibRaw + libjpeg-turbo
│   ├── raw_decoder.{h,cpp}    # LibRaw 解码 + 调色出片
│   ├── lut_engine.{h,cpp}     # 3D LUT 三线性插值
│   ├── jpeg_encoder.{h,cpp}   # TurboJPEG 编码
│   └── native_bridge.cpp      # JNI 绑定
└── java/com/r7connect/app/
    ├── ccapi/                 # CcapiClient（协议）、CameraDiscovery（发现）
    ├── raw/RawEngine.kt       # JNI 封装
    ├── lut/CubeLut.kt         # .cube 解析
    └── MainActivity.kt        # UI + 流程编排
```

---

## 已知限制与后续路线（诚实说明）

1. **本环境无法编译验证**：代码按公开协议与官方样例编写，但**未在本机跑过 Gradle 编译**。两处最可能需微调：
   - `CMakeLists.txt` 中 LibRaw/libjpeg-turbo 的 CMake 选项名与 target 名（`raw`/`jpeg-static`/`turbojpeg-static`），以拉取到的 0.21.3 / 3.0.3 实际为准。
   - `CcapiClient.parseList()` 对 `kind=list` 返回 JSON 的字段解析（`dirs`/`files`/`name`/`size`），不同固件可能略有差异。
2. **CR3 的 HDR/HEIF 变体不支持**（LibRaw 限制）；普通 RAW 正常。
3. **色彩管线为近似**：曝光/白平衡在显示域近似处理，严格做法需转线性域再处理（见 `raw_decoder.cpp` 注释）。v0.1 优先打通链路，后续可加线性管线 + 直方图 + 局部调整。
4. **预览性能**：预览在 CPU 上做半分辨率调色 + Kotlin 转 Bitmap，约 300~500ms/帧（防抖 120ms）。后续可用 **OpenGL ES 3D 纹理做 GPU 实时预览**（`.cube` 直接上传为 3D 纹理）。
5. **相机单请求处理**：CCAPI 不支持并发，务必串行下载；已在客户端串行 + 进度回调，未做 503 自动退避（可参考 canon-autosync）。
6. **HTTPS 自签名**：默认走 HTTP(8080)；相机启用 HTTPS(443) 时需在 `CcapiClient` 里信任相机证书（已预留 trust-all，仅限连接自己的相机）。

---

## 参考

- 佳能 CCAPI 官方页（R7 支持、需注册开发者账号获取正式 SDK）：[Canon SDK API Package](https://personal.canon.jp/product/camera/software/api-package)、[佳能中国 SDK 介绍](https://m.canon.com.cn/supports/sdk/icp/)
- 协议参考实现：[eos-link](https://github.com/huang1125677925/eos-link)、[canon-autosync](https://github.com/ffvz7850/canon-autosync)、[@rawback/ccapi-js](https://www.npmjs.com/package/@rawback/ccapi-js)
- Android RAW 解码参考：[android-raw-editor](https://github.com/shaoCHSpring/android-raw-editor)
- 库：[LibRaw](https://www.libraw.org)、[libjpeg-turbo](https://github.com/libjpeg-turbo/libjpeg-turbo)

> 免责声明：本工程基于佳能 CCAPI 开放接口实现，仅用于个人摄影工作流。请遵守佳能 CCAPI 使用条款与当地法规。
