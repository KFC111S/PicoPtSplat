# PICO TV 实时 2D→3D（SBS）能力分析与移植方案

> 分析对象：PICO 头显内 **PICO TV（抖音 XR）** `com.ss.android.picotv` 5.1.3（日志版本号 51304）
> 目标：在「拾境工作台」这类 PICO Spatial（Kotlin + Compose）应用内，为浏览器/视频播放提供实时立体观看能力。
> 说明：本文档基于 logcat 抓包与行为推断，未反编译/复用其私有二进制与模型；移植需使用公开可获得的模型与图形 API 自行实现。

---

## 1. 结论先行

PICO TV 的“实时立体观看”不是 PICO 系统级全局开关，而是 **应用内原生管线**，核心由三段组成：

1. **视频材质显示模式切换**：`MONO` ↔ `SIDE_BY_SIDE`（SBS）；
2. **逐帧深度估计**：在端侧用 QNN/Hexagon DSP 跑深度模型（约 30fps，队列上限 2，实测 dropped 0）；
3. **逐帧单目转双目 + SBS 渲染**：`Mono2StereoJNI` 用深度生成左右眼视差，`StereoSbsRenderer` 通过 OES/HardwareBuffer 输出 SBS 纹理（输出宽度 = 2 × 单眼宽度）。

移植目标不是复刻它的私有库，而是实现同构的 **“帧 → 深度 → 双目视差 → SBS 渲染”** 管线，并提供轻量降级方案（伪 3D 视差/屏幕纵深）。

---

## 2. 抓包证据（原始日志要点）

### 2.1 切换 2D/3D 瞬间
- 切到 2D：
  ```
  I/SpatialPack_VideoMaterial: setDimensionMode: MONO      （15:52:03.261，连续对多个 VideoMaterial 实例设置）
  ```
  随后 `Mono2StereoJNI` 帧处理中断约 1.8s，`StereoSbsRenderer` 不重建，直接显示原始视频纹理。
- 切回 3D：
  ```
  I/SpatialPack_VideoMaterial: setDimensionMode: SIDE_BY_SIDE
  I/SpatialPack_VideoMaterial: setCullingMode: BACK
  I/SpatialPack_VideoComponent: create a VideoComponent Instance with given MeshResource and VideoMaterial
  E/SpatialPack: Entity nullptr at ...VideoComponent_nativeSetDisplayMode !!!   // 有警告但功能正常
  I/XRAlgorithm StereoSbsRenderer: Init success: input=2160x1920, surface=2160x1920
  I/Mono2StereoJNI: setStringOption key=feathering, value=0, result=0
  I/Mono2StereoJNI: Processing frame, frame_idx=... frame_rate=30.000000
  ```

### 2.2 3D 管线运行期日志
- 管线版本与输入：`XRAlgorithm ... Proc begin: version 5.2.8.0730 mode 3 ... w:1080 h:1920 ... frame_rate 30`
- 深度推理：`Inferencer model: encoder status: NORMALPOWER`；`InferDepthLoop`、`depth_input_queue size: 1 max 2 dropped 0`、`depth_map_queue size: 2 max 2`
- 预处理：`Resize begin ... w=1080 h=1920` → `Resize end, ok=1`
- 推理后端：`QnnDsp <W> Logs will be sent to the system's default channel`（高通 Hexagon DSP / QNN）
- 性能统计：`Proc 2s stats: input 60~61 dropped 0 fps 30~30.5 window_ms 2000`，`Draw dur: 4.7~9ms`
- SBS 输出尺寸（左右拼接）：
  - 竖屏 1080×1920 → `2160x1920`
  - 横屏 1920×1080 → `3840x1080`
  - 高分辨率视频 → `4320x3840`、`7680x2160` 等
- 纹理通路：`AHB input format=... (OES)`，stride=1152/1920（HardwareBuffer/AHB + OES EGL 纹理）

### 2.3 进程开销
- 进程 RSS 约 **925 MB**（含播放器、WebView/业务、原生管线等整体占用，不能直接等同于本管线开销）。

---

## 3. 目标架构设计

### 3.1 总体数据流

```
视频源（WebView / Bilibili / 本地 MP4 / PICO TV 内容）
        │ 解码帧（SurfaceTexture / OES 纹理 / HardwareBuffer）
        ▼
┌──────────────────────────┐
│ Frame Pump（30fps）       │  尺寸/方向检测，按需选择宽高
└──────────┬───────────────┘
           ▼
┌──────────────────────────┐
│ Depth Estimator（端侧）   │  轻量深度模型（ONNX/TFLite/NCNN）
│  输入：RGB 480~720p       │  输出：单通道深度图（归一化）
└──────────┬───────────────┘
           ▼
┌──────────────────────────┐
│ Mono2Stereo（GLSL/Vulkan）│  按深度生成左右眼水平视差
│  左眼 = warp(-d*E)，右眼=warp(+d*E)
└──────────┬───────────────┘
           ▼
┌──────────────────────────┐
│ SBS Output / Renderer     │  MONO 模式：直通原纹理
│  SIDE_BY_SIDE 模式：拼接   │  交给 PICO Spatial VideoComponent /
└──────────────────────────┘  SpatialView 或自建 EGL Surface 渲染
```

### 3.2 与 PICO Spatial SDK 的集成点

日志中 PICO TV 使用的是 Spatial SDK 的 `SpatialPack` 组件：
- `SpatialPack_VideoMaterial.setDimensionMode(MONO | SIDE_BY_SIDE)`
- `SpatialPack_VideoComponent`、`VideoComponent_nativeSetDisplayMode`
- `SpatialView` / Compose 渲染层

**需在你们的 PICO Spatial SDK 版本中确认上述 VideoMaterial/VideoComponent 是否公开可用**：
- **路线 A（SDK 原生支持）**：若 `VideoMaterial` 支持 `setDimensionMode(SIDE_BY_SIDE)`，直接把实时管线输出成 SBS 的 `Surface/SurfaceTexture` 喂给它，工作量最小；`MONO` 时直接播放原始视频。
- **路线 B（自绘 SpatialView + GL）**：在 Compose 的 `SpatialView` 中自建 EGL/OES 渲染器，或使用 Android `SurfaceView` 作为贴图源，把左右眼分别绘制到全屏/窗口面板（类似屏内 SBS 播放器）。
- **路线 C（仅全屏 3D 模式）**：用 PICO 全屏 Stage 的立体相机（左/右眼投影矩阵）分别渲染左眼/右眼视差图像，不走 SBS 拼接，直接双目立体，观感更自然但侵入性更大。

推荐先验证路线 A，不可用则走 B。

---

## 4. 模块拆分与实现计划

### 阶段 0：可行性验证（1~2 天）
- 在测试页面（PICO TV 同款竖屏/横屏视频）验证：
  1. 当前工程使用的 Spatial SDK 版本能否调用 `VideoMaterial.setDimensionMode`；日志是否出现同样的 SBS 模式；
  2. 获取视频帧：WebView 内视频可用 `WebView` 截帧/MediaProjection？注意 WebView 硬件视频不参与 `PixelCopy`，可能需要屏幕捕获/后台播放器方案；本地视频用 MediaPlayer/ExoPlayer + SurfaceTexture 最可控。
- 产出：可播放本地 MP4 并在 `MONO/SBS` 间切换的 Demo。

### 阶段 1：端侧深度推理模块（1 周）
- 模型选型（需实测精度/速度/内存）：
  - Depth Anything V2 Small / Distill（ONNX，输入 448~518，输出深度质量较好）；
  - MiDaS Small / FastDepth（更轻，质量一般）；
  - 若 PICO 开放 SpatialML/SecureMR/OpenMR 算子，可评估把轻量深度模型跑在 NPU 上（接近 PICO TV 的 QNN 方案）。
- 推理运行时：ONNX Runtime (NNAPI/GPU) 或 TFLite GPU/NNAPI；输入 resize 到 480p~720p（竖屏按短边 480 或宽 360~540）。
- 异步双缓冲队列：最多积压 2 帧，超时丢帧（对齐 PICO TV 的 `max 2 dropped 0` 指标）；首次启动模型预热约 2~8s（PICO TV 日志 `startup_elapsed_ms` 约 8.7s）。
- 输出：`depth: Float16/Float32 [H,W]` 或 8-bit 深度纹理。

### 阶段 2：Mono2Stereo + SBS 渲染（3~5 天）
- 在 OpenGL ES 3.0/GLSL 中实现一次绘制两路视口：
  - 顶点/片元 shader 根据深度 `d` 对 UV 做水平偏移 `u ± d * strength / width`；
  - 左眼/右眼渲染到 SBS 纹理左右两半（或直接两眼视口），输出分辨率保持原始宽高比；
  - 可选深度平滑/feathering（PICO TV 有本地/远端 feather 参数，日志中 `feathering=0`），减少边缘撕裂；
  - 用 `HardwareBuffer`/OES External Texture 避免多余拷贝。
- 可变参数（先固定默认值，后续做面板滑条）：
  - `strength`（视差/3D 强度，0~1）
  - `convergence`（会聚平面深度）
  - `feathering`（边缘羽化）
  - `depth_near/far` 归一化范围
- 性能目标：1080×1920@30fps 下逐帧总延迟 ≤ 33ms，掉帧率 <5%，新增内存 <150MB（不含模型）。

### 阶段 3：接入现有 App（3~5 天）
- 入口：在浏览器/视频播放界面增加「3D 立体」按钮（或播放器控制条开关）；
- 状态：复用 PICO TV 的 `MONO / SIDE_BY_SIDE` 语义；切换时建立/释放 SBS 管线，避免长时间占用；
- 生命周期：页面退出/切换视频/窗口最小化时释放推理会话与 GL 资源；后台/暂停时停止逐帧处理；
- 错误降级：深度模型加载失败或帧率过低时自动回退到 MONO 或伪 3D 屏幕纵深，不影响正常观看；
- 音频与同步：音频继续走原播放器，视频延迟需与音频对齐（若深度管线引入 1~2 帧延迟，可用播放器时间戳校正或允许 ≤50ms 音画偏差）。

### 阶段 4：测试与验收
- 设备：PICO 4 Ultra / Space Pro / 当前比赛头显（记录 OS 版本与 SDK 版本）。
- 用例：竖屏 9:16、横屏 16:9、4K 视频、快速切换 2D/3D、连续观看 30 分钟、快速滑动多个视频。
- 指标采集（对应我们抓到的日志字段，自建埋点）：
  - fps / dropped / drop_rate / 2s window stats
  - 单帧 pipeline 延迟（decode 时间戳 → 输出帧时间戳）
  - 切换耗时（MONO ↔ SBS，目标 ≤300ms，PICO TV 实测约 0.1~1.8s 视情况）
  - GPU/DSP 占用、进程内存增量、设备温度/降频
  - 视觉对比：与 PICO TV 同视频的立体效果对比截图。

---

## 5. 降级方案（推荐同时实现，比赛兜底）

### 方案 D1：伪 3D 屏幕（零推理，1~2 天）
- 不跑深度模型，把视频平面放到 VR 空间固定深度（如 1.6m），利用头显双目视差自然呈现立体屏幕；
- 可选：在 shader 中对整个平面做轻微曲面/随视线微移动（非真实深度）；
- 优点：性能几乎零开销、30/60fps 稳定；缺点：视频内部人物/场景没有前后层次，不是真 3D；
- 用途：低端设备、模型加载失败、性能不足时的自动降级。

### 方案 D2：离线转 SBS 视频（PC 4060 可用）
- PC 上用 Depth Anything V2 + ffmpeg 把视频离线生成左右眼 SBS MP4；
- 头显端直接按 SBS 播放，零实时推理压力；
- 适合演示前预处理的短视频/B 站片段，不适合任意实时视频流。

### 方案 D3：接入已有实现/播放器
- PICO Store 的 Thru3D 等第三方播放器已支持 2D→3D/SBS 播放（需将视频导入其片库）；
- 若只是“自己看”而非集成进 App，可作为验证立体效果/对比观感的参考，不满足 App 内一键播放需求。

---

## 6. 风险与合规

1. **SDK 能力不确定**：`VideoMaterial.setDimensionMode` 是 PICO TV 日志中观察到的，是否对所有合作方/开发包开放需先验证；若不可用，改走自绘 EGL/SpatialView。
2. **WebView 视频帧获取**：B 站网页视频在 WebView 中为硬件合成，常规 PixelCopy/WebView draw 可能拿不到帧，可能只能走“本地播放器/投屏/录屏捕获”路线；若必须在 B 站网页实时转，需要评估 MediaProjection 或内置浏览器改用可控播放器。
3. **端侧算力**：PICO TV 用了高通 QNN/DSP，自研只能依赖 GPU/NPU（NNAPI），4050/XR2 芯片上轻量模型可能只能 480p@15~24fps；需实测后调低深度分辨率并降级。
4. **画质**：深度估计逐帧运行可能有抖动/闪烁，需要时域平滑（EMA/光流）和边缘羽化。
5. **合规**：不要反编译、复制或分发 PICO TV 的 native 库/模型/资源；只参考公开日志体现的架构思路，模型请使用许可允许的开源权重（Depth Anything、MiDaS 等核对 LICENSE）。
6. **耗电发热**：长时间 3D 播放增加功耗，需在 UI 提示并提供一键关闭 3D。

---

## 7. 里程碑建议（比赛前可落地的最小路径）

| 优先级 | 内容 | 预计 |
|---|---|---|
| P0 | 确认 Spatial SDK 的 VideoMaterial/SBS 能力；本地 MP4 播放 + 一键 MONO/SBS 切换（用预置或静态 SBS 测试） | 1~2 天 |
| P0 | 端侧轻量深度模型跑通（离线单帧 → SBS 渲染，先 15fps 也行） | 2~4 天 |
| P1 | 实时 30fps 管线 + 异步丢帧 + 切换清理 | 3~5 天 |
| P1 | 浏览器/视频页接入与降级（伪 3D 屏幕兜底） | 2~3 天 |
| P2 | 性能调优（NNAPI/NPU、分辨率自适应）、30 分钟稳定性 | 视情况 |

---

## 8. 附：日志采集命令（复现/验证用）

```bash
# 清空并抓取 PICO TV 或自研 App 的立体管线日志
adb logcat -c
adb logcat -v time | grep -E "VideoMaterial|VideoComponent|Mono2Stereo|StereoSbs|XRAlgorithm|QnnDsp|DisplayMode" > stereo.log

# 关键过滤
grep -E "setDimensionMode|Init success|setStringOption|Proc 2s stats|Processing frame|dropped" stereo.log
```
