# PicoPhotoSplat 开发交接文档

> 最后更新：2026-12-07。新会话先读这个文件即可接上全部上下文。

## 一、项目背景
参加 **PICO Space Program** 比赛（截止 2026-12-19 09:00），赛道：**Spatial 空间应用创作（Android Spatial SDK）**。
产品逻辑：照片/视频 → 服务端 SHARP 重建高斯模型 → 在 PICO 空间里 3D 查看。
Unity 版（f:/JR/Project/Gaussian Splatting）只做效果模板和服务器管线参考，不用于本赛道。

## 二、当前架构（2026-12-07 重构）
- **外壳**：PICO Spatial SDK 6.1.9，Kotlin + Jetpack Compose
- **两个空间容器**：
  - `DefaultWindowContainer` = 画廊页面（2D 窗口，Shared Space）
  - `Stage("ModelStage")` = 模型查看（无边界，Full Space，不受窗口裁剪）
- **3DGS 渲染**：SDK 原生 `GaussianSplattingComponent` + `GaussianSplattingResource`，放在 `SpatialView` 里
  - 支持 .spz/.ply/.sog/.spz4
  - 资源加载走 `LoadType.FROM_ASSETS`（assets 内路径，如 viewer/tree.spz）

### 为什么弃用 SplatKit（重要）
实测 SplatKit 0.1.0-beta.3 在 WindowContainer 里**只出帧不显影**：
- `BufferQueueProducer ... SurfaceView[...]#2 ... w*h = 2750*1875`（surface 已连接）
- `SplatKit: Vulkan GPU frame: resident 958139`、`stats fps=62 drawn=90707`（确实在渲染）
- 但窗口里始终黑屏 → SurfaceView 是独立 layer，不参与空间窗口合成
结论：**空间窗口容器里不要用 SurfaceView**，用 SDK 的 `SpatialView` 承载 3D。
SplatKit 依赖暂时留在 build.gradle.kts 兜底，确定不用后可移除（APK 84MB 大头是它的 .so）。

## 三、关键文件
| 文件 | 说明 |
|---|---|
| app/src/main/java/com/jiarui/photosplat/Main.kt | mainApp：DefaultWindowContainer(画廊) + Stage(ModelStage) |
| .../content/GalleryPage.kt | 画廊窗口；点卡片 `closeStage()` + `openStage(STAGE_ID, StageStyle.Mixed, bundle)` |
| .../content/ModelStagePage.kt | Stage 内容：SpatialView + 3DGS + AttachmentPanel 控制面板 |
| .../data/SplatCatalog.kt | 模型清单、STAGE_ID、EXTRA_AUTO_OPEN、SplatStore(assets→filesDir) |
| .../platform/LaunchActivity.kt | 默认窗口 SpatialLaunchActivity 子类 |
| app/src/main/AndroidManifest.xml | 只剩 LaunchActivity（默认窗口 YourPlanarWindowContainer） |
| app/src/main/assets/viewer/tree.spz | 秋日大树（96 万点，13MB） |
| app/src/main/assets/gallery/desk.spz, lake.spz | 办公室/湖畔（各约 100 万点） |
| app/src/main/assets/gallery/*.jpg | 画廊缩略图 |

## 四、SpatialView + 3DGS 关键写法
```kotlin
SpatialView(
    modifier = Modifier.fillMaxSize(),
    attachments = { AttachmentPanel(id = "panel") { /* Compose UI */ } },
    initial = { content, attachments ->
        val res = withContext(Dispatchers.IO) {
            GaussianSplattingResource("viewer/tree.spz", LoadType.FROM_ASSETS)
        }
        val node = Entity()
        node.components[GaussianSplattingComponent::class.java] = GaussianSplattingComponent().apply {
            gaussianSplattingResource = res
        }
        content.addEntity(node)
        val bounds = node.getVisualBounds(null)   // center / halfExtent
        // 按包围盒缩放到目标尺寸，再放到房间锚点
    },
)
```
坐标：Stage 原点在地面，y≈1.3 是视线高度；示例见 SDK 教程 Stage 3。
模型摆位参数在 ModelStagePage.kt 顶部：`ANCHOR = (0, 1.25, -2.2)`、`TARGET_SIZE_METERS = 1.6`。

## 五、构建与调试（终端命令）
```bash
cd E:/anzhuo/PicoPhotoSplat
export JAVA_HOME="C:/Program Files/Android/Android Studio/jbr"
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am force-stop com.jiarui.photosplat
adb shell am start -n com.jiarui.photosplat/.platform.LaunchActivity --es autoOpen tree
adb logcat -d | grep -E "PhotoSplat:"
```
调试自动进入：Intent extra `autoOpen=<modelId>`（tree/desk/expo），免去找卡片点击。
无手势时自动播一遍「捏合 → 粒子 → 展开」：Intent extra `autoPickup=true`。
注意 autoPickup 是用 getBooleanExtra 读的，**必须用 `--ez` 传布尔值**；用 `--es` 会当成字符串，
getBooleanExtra 读出来是 false，开关静默失效。正确写法：
```bash
adb shell am start -n com.jiarui.photosplat/.platform.LaunchActivity --es autoOpen tree --ez autoPickup true
```
设备断开时先 `adb kill-server; adb start-server`；头显休眠会掉连接。

## 六、当前状态与下一步
- [x] 模板构建通过、SplatKit 集成验证（结论：窗口内不可用）
- [x] 多窗口画廊代码完成（2026-12-04）
- [x] 改用 SDK 原生 3DGS + Stage（2026-12-07，编译通过）
- [ ] **待真机验证**（设备断连，未安装）：
  1. Stage 打开后模型是否完整悬浮在房间、不被裁剪
  2. 控制面板 AttachmentPanel 位置/可读性
  3. Mixed 样式下模型与真实环境融合是否正常
- [ ] 比赛硬性项：**多窗口**（Stage 打开时画廊窗口必须保留，交互体验 15 分）
- [x] 3D 交互：单指拖动移动 + 双手缩放/旋转（2026-12-08 实现，待真机验证）
- [ ] 照片上传流程（POST /v1/generate → 轮询 /v1/status/{id} → 下载 _core.ply → 转 spz）
- [ ] 30 分钟稳定性测试
- [ ] **GitHub 仓库 + Commit ID**（当前目录不是 git 仓库，必须做）
- [ ] 提交材料：图标 1024×1024、海报 2560×1440 + 1024×1024、详情图 2560×1440（单文件 ≤4~5MB）

## 七、比赛规则要点（pico-space-program-rules.pdf）
- 准入：可安装启动退出、核心功能真实可用、连续 30 分钟无崩溃卡死、无严重问题、无侵权、材料齐全
- 评分：创新 25 / 界面视觉 15 / 交互体验 15 / 功能设计 25 / 完成度 10 / 路演 10
- 交互体验明确「**多窗口是基本要求**」，并看 3D 内容、空间交互、空间音频、MR 特性
- 赛道归属看开发模式与核心体验，**不能仅凭是否能进 Full Space 判断** → 用 Stage 不改变归属
- 开源/可二次开发有额外加分

## 八、其他注意事项
- 服务器 192.168.5.61:8765（api_server.py）：/v1/latest、/v1/models/<id>_core.ply
- PICO 设备名 PB3A10MGL9240007B（USB 直连）
- 空间显示内容无法截屏（screencap 失败），只能靠日志 + 人眼看
- SDK 文档在 C:/Users/MirageLab/AppData/Local/PICO/sdk/6.1/agent-vault/spatial/
- 评委关注：多窗口（交互15分）、空间特性运用、30分钟稳定性、GitHub 仓库+Commit ID

## 九、2026-12-07 晚：本轮重要变更（覆盖前文部分描述）

### 已跑通
- 照片 → SHARP 重建 → 下载 PLY → Stage 查看，全链路真机验证通过（服务端 Tools/api_server.py，约 16s 出 1M 点）
- 浏览器窗口可打开 PC 版 B 站并播放视频（关键：主文档请求由应用自己按桌面请求头抓取，见下）
- OK 手势截图：取 <video> 原始帧，快门音 + 弹入动效，写入 DCIM/Screenshots
- git 仓库已初始化，首次提交 34e3fd0

### 浏览器 PC 版的关键做法
B 站会把移动 WebView 302 到 m 站。解决办法：
1. `shouldInterceptRequest` 拦截主文档 GET，用 HttpURLConnection 以桌面请求头自己抓 HTML
2. 处理 gzip（Content-Encoding），把 Set-Cookie 回灌 CookieManager
3. 拦截 `bilibili://` 等非 http scheme，避免"网页无法打开"
（仅主文档走自抓，子资源仍由 WebView 正常加载）

### 模型摆放（对齐 Unity `RemoteModelPicker.ApplyPlacement`）
- 枢轴（拍摄原点）打开时固定用 Stage 初始位置（原点在用户脚下、-Z 为初始朝向）；只有「重新定位」才取当前头位，避免加载期间转头/移动导致模型跳位
- 场景：1:1 真实比例，最近面 ≥1.6m；小物件：targetSize/maxDim
- 坐标：SHARP PLY 为 OpenCV（y 下 / z 前），内置 spz 已是 y 上，需按来源区分
- z 方向按模型中心 z 的符号决定是否翻转（生成模型 z>0、内置 spz z<0）
- 面板放在视线前方 1.2m、低于眼 0.5m（模型下方），随缩放/重新定位更新；顶部拖动条可移动面板，复位会同时恢复面板位置与朝向
- 模型 3D 手势：单指拖动 + 双手缩放，不应用旋转；面板顶部「≡ 拖动面板」可移动面板，复位会恢复面板位置/朝向
- 模型切换不再 closeStage/openStage：画廊和上传页只更新 `ModelSelection.bundle`，Stage 内用 `key(sessionId)` 原地换模型，Stage 初始空间原点保持不变。首次打开模型仍会按当前头位对齐（Stage 的初始位置）；关闭 Stage 后重开才会重新对齐
- 若需要关闭 Stage/重启应用后仍固定在房间里同一位置，下一步需接 `WorldTrackingManager` 空间锚点
- 缩放上限 2.5×；面板实体必须 destroy，否则会残留挡住下一个模型

### 待办（优先级）
1. 推送到 GitHub（需要账号），拿到 Commit ID 填进比赛材料
2. 30 分钟稳定性：连续开关模型/浏览器、反复生成
3. 提交物料：图标 1024×1024、海报 2560×1440 + 1024×1024、详情图 2560×1440
4. B 站播放偶发失败时用"刷新"；不追求 100% 自动播放
5. 截图透明度/空洞属点密度限制，不要再调渲染参数


## 十、2026-12-08：3D 交互（拖动/缩放/旋转）

### 已实现
- `ModelStagePage.kt` 用 `detectSpatialTransformGesture` 统一处理拖动、双手缩放、双手旋转
  - 拖动：`dragAmount` 是视图局部像素，按 SDK 示例用 `PhysicalLengthConverter.dpToLength` 换算成米，x 向右、-y、z 累加到世界位移
  - 缩放：`scaleValue` 是增量，乘到 `zoom`（限制 0.2~2.5）
  - 旋转：`rotation` 是增量四元数，左乘累积到 `userRotation`
- 交互命中：给模型根实体加了一个**位于可视中心的子实体**，挂 `InteractableComponent + CollisionComponent`（盒形，尺寸=本地包围盒），`TargetEntity.hit(模型根)` 把命中归属到模型
- 旋转/缩放以模型可视中心为枢轴（`applyTransform` 里做枢轴补偿），不会绕拍摄原点甩出去
- 面板新增「复位」：清空位移/旋转并恢复 1×；「重新定位」也会清空手势叠加
- 摆放距离改为加载时测一次 `nearUnit`（近面距离/缩放），之后不再逐帧 `getVisualBounds`，update 回调已置空

### 待真机验证
1. 碰撞盒能否被手/射线命中（日志 `gesture begin/end`）
   - 若子实体碰撞盒收不到事件，退路：改为在 Stage 顶层建一个同步的碰撞实体（位置=模型可视中心，随 `applyTransform` 更新）
2. 拖动方向是否符合直觉（尤其 z 深度）
3. 双手缩放时模型是否保持在原位（当前按近面固定距离的按钮逻辑会同时微调距离）
4. 旋转枢轴是否符合预期；场景模型（1:1）拖动是否过大

### 构建
- `./gradlew assembleDebug` 通过（2026-12-08）

## 十一、2026-12-08：作品沉淀到画廊

- `SplatCatalog.generatedModels(context)` 扫描 `filesDir/models/*.ply|*.spz`，按时间倒序生成卡片
- 画廊新增「我的作品」区（无作品时显示引导文案），生成过的模型可随时重新打开
- `UploadPage` 下载完成后把上传的 JPEG 另存为 `<id>.jpg` 作为缩略图
- 画廊缩略图按最长边 512 采样解码，避免 4K 截图解码卡顿
- 打开本地模型仍走 `modelPath` + `LoadType.FROM_STORAGE`
- 画廊每 3s 扫描一次目录，生成完成后无需重启应用即可看到新卡片
- 旧模型补齐缩略图（2026-12-08）：从服务端 `sharp_api_out/<id>.jpg` 缩放 640×400 后推到设备 `files/models/<id>.jpg`；仍缺图的卡片改为渐变占位 + “3D 高斯场景”，不再纯黑

## 十二、2026-12-08：定稿方案与工作台方向

### 产品定稿
- 名称改为「拾境工作台」：图片 → 高斯场景 → 手势裁切保留区域 → 描述/参考图 AI 融合 → 新高斯场景 → 保存项目与版本
- 长期方向：MR 世界模型创作平台；近期定位：空间草稿工具

### 服务端已具备（Tools/api_server.py）
- `POST /v1/generate` 图片 → SHARP；`GET /v1/status/<id>`；`GET /v1/models/<id>_core.ply`
- `POST /v1/cut`：按轴或平面裁切模型，支持 keep_positive / reset
- `POST /v1/edit`：prompt + strength 改图，返回 new_id 和 edited_url，并把改图自动排进 SHARP 生成队列
- `POST /v1/recut`：基于最近模型重新裁切
- 启动器：`C:\Users\MirageLab\Desktop\启动SHARP服务器.exe`（PyInstaller 打包，内部调用 `F:\Tools\envs\sharp\Scripts\python.exe`）
- WLAN 已是静态地址 `192.168.5.61`（Dhcp=Disabled），头显已可访问 `/v1/health`

### 本轮应用改动
- 全局改名「拾境工作台」，画廊副标题改为图片→场景→裁切→AI 再创作
- 「生成」和「浏览器」按钮先 `closeStage()` 回 Shared Space，避免 Full Space 挡住 PICO 系统界面
- 画廊三个示例：北京银杏树 / 办公室一角 / 游戏展会（用户网页上传，服务器 job `c76a79d4`，`_core.ply` 1M 点 → `expo.spz` 13.5MB；缩略图取上传原图中心裁切）
  - 转换命令：`npx @playcanvas/splat-transform c76a79d4_core.ply --filter-nan expo.spz`
- `SplatModel.yDown` 用于显式标记 OpenCV（y 下）来源；内置 spz 已由加载器转成 y 上，生成 PLY 仍走 `fromStorage` 翻转

### 待做（按定稿流程）
1. 3D 查看从 Stage 迁到 Volumetric WindowContainer，彻底不离开 Shared Space
2. 裁切 UI：在模型上定义平面/轴，调 `/v1/cut`，预览保留/删除与撤销
3. 描述输入 + 参考图 → `/v1/edit` → 预览改图 → 生成新场景
4. 项目/版本存储：素材、裁切、prompt、场景版本，可对比/回退
5. 语音输入、跨应用取图

## 十三、2026-12-08：切割（最终为预览图片上画线）

### 当前实现
- 控制面板「切割」→ 先下载服务端 `/v1/preview/<id>.png`（front, 760），在面前方图面板显示整张预览图
  - 面板 1600×1600、scale 1.0、距眼 1.4m；2400/1.35/0.9 会大到看不到全貌
- 在图片上画线，选「保留上方/下方」或「左侧/右侧」；App 把归一化线段 POST `/v1/cut2d`
- 服务端用生成预览时的同一台相机把模型投影到图片，按线保留一侧，写 `<id>_cut.ply`；App 下载后原地重载并下载新预览更新 `CutSession`
- 生成窗口并排显示「原图」和「切割结果 · AI 改图素材」；`CutSession` 保存 job/原模型/裁切模型/预览图，供后续 `/v1/edit` 图文生图
- `撤销切割` 调 `/v1/cut` reset，恢复原始 `<id>.ply`

### 服务端（不在本 git 仓库，位于 Unity 项目 Tools）
- `api_server.py`：新增 `/v1/cut2d`；preview handler 保存 `preview_meta`；preview/cut/cut2d 在服务重启后从 outdir 恢复任务；`/v1/models/<id>_cut.ply` 可下载
- `ply_cut.py`：`cut_screen()` 按预览相机投影 + 图片画线裁切
- 服务器通过桌面 `启动SHARP服务器.exe` 启动；头显无线 ADB 已配好

### 状态/待办
- 最后一次本地提交 `210d4fa`（缩小切割图片面板）；代码已推到 `2479fd1`，`210d4fa` 因 GitHub 连接超时未推
- 上传失败自动重试 3 次已加（服务器重启期间不再直接报 Failed to connect）
- 图片面板现在应能看到整张预览；若仍超出视野继续调小/后移
- 下一步：切割结果图接 `/v1/edit` 做图文生图 → 生成新高斯场景 → 项目/版本保存

## 十四、2026-12-08：PinchDrop 式拾取（照片 → 粒子 → 张开手展开）

### 交互
- 打开模型不再直接出现：Stage 里先在胸口高度、前方 0.7m 放一张照片卡片（模型缩略图 + 白色底板）
- 手掌进入卡片范围（外扩 12cm、离平面 22cm 内）并捏合（拇指/食指 <3.5cm）才触发；空中随便捏不触发
- 照片隐藏，约 405 个 2.4mm 小方块（按照片网格采样、27 个颜色桶实例化渲染）飞向手心，终点朝头方向偏移 4.5cm，停在手掌前面
- 粒子到手后张开手（指尖 >5cm）：模型展开；小物件从掌心长大，场景以"离用户最近的角"为枢轴、近面从掌心推到 1.6m 最终位置，避免点云扫过相机
- 面板在拾取阶段只显示提示 + 「直接显示」「退出」；没有缩略图的老模型自动直接显示

### 关键坑
- **手部关节是全局坐标**，SpatialView 内容坐标有约 25cm 偏移；必须先建一个 identity 子实体，用 `root.convertPositionFrom(joint.position, null)` 转换，否则粒子会落在键盘/桌子附近
- **3DGS 默认 enablePerformanceMode=true**，相机/模型快速移动时会闪烁；设 false 后画面稳定（GPU 开销变高）
- 场景不能从拍摄原点缩放（原点在用户身后，点云会扫过相机，边缘拉成长条）；必须用近面枢轴
- 粒子数量：1000 个实例化点 + 每帧 update 会明显卡；现在 405 个、每 3 帧更新、方块几何

### 模型数据
- 部分老模型边缘有深色毛边/长条，是模型内的大尺度高斯点；测试过滤了 `67c7f7d9` 中 >4cm 的 1951 个点，生成 `F:\Tools\sharp_api_out\67c7f7d9c.ply`，推到设备外部目录 `/sdcard/Android/data/com.jiarui.photosplat/files/67c7f7d9c.ply`，用 `-e autoOpenPath` 打开对比
- 应用内 models 目录无法用 run-as 从 /sdcard 复制（scoped storage 拒绝），需要走应用自身下载或外部目录调试
- 过滤脚本：`F:\Tools\sharp_api_out\_filter_big.py`

### 待办
- 确认标准渲染模式下是否流畅；若太卡，考虑降点数而不是开回性能模式
- 若大尺度点过滤有效，把过滤加到服务端生成流程，并批量清理老模型
- 粒子位置/大小继续按头显实际观感微调

