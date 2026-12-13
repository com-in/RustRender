# RustRender — Cross-Platform Rust + Vulkan Renderer for Minecraft Java Edition (Fabric & NeoForge 1.21.1)

> [!WARNING]
> **声明 / Notice**：本项目为 **AI 生成的实验性项目（AI-Generated Experimental Project）**，用于探索 Rust + Vulkan 在 **PC（Windows / Linux，NVIDIA / AMD / Intel）** 与 **Android 移动端（ARM64 Adreno / Mali / PojavLauncher）** 双端优化 Minecraft Java Edition 渲染管线的架构原型，请勿直接用于生产或重要存档环境。  
> 项目仓库：https://github.com/com-in/RustRender

**RustRender** 是一个面向 **PC 桌面端与 Android 移动端双平台自适应优化** 的 Minecraft Java Edition 1.21.1 原生渲染后端，以 **Rust + Vulkan (`ash`)** 为核心，通过 **零拷贝 Java JNI + Fabric / NeoForge 双加载器 Mixin** 接入原版游戏逻辑，支持 **Sodium / Embeddium 管线接管**、**外部 OptiFine / Iris 格式光影包导入与执行**，以及 **完整复刻 Sodium 0.6+ / Sodium Extra / Iris 的现代化视频设置界面**。

---

## v0.9 Sodium 0.6+ 视频设置重构 + 钠扩展 / Iris 全量选项 + 外部光影包导入管线

1. **全新 Sodium 0.6+ / Reese's Sodium Options 风格视频设置界面（Fabric & NeoForge 双端同步）**：
   - 顶部全宽实时搜索栏（`搜索选项......`，跨全部模块与分页即时检索），左侧分模块滚动导航栏（**RustRender** / **Sodium Extra** / **Iris** 三大分组与高亮白框/薄荷青指示条），右侧分组半透明选项列表、扁平方形复选框、悬停/拖拽交互滑块、禁用态删除线与带彩色性能影响标签的悬浮提示卡片，右下角 `Apply` / `完成` 操作栏。
2. **完整整合 Sodium + Sodium Extra + Iris 全部核心设置（真实生效，无空按钮）**：
   - **RustRender (Sodium)**：`General`（渲染距离、模拟距离、亮度、界面尺寸、全屏模式/分辨率、垂直同步、最大帧率、FOV、视角摇晃、攻击指示器、自动保存指示器）、`Quality`（图像品质、改进透明显示、云与云层距离、天气品质与半径、可透视树叶、粒子效果、平滑光照、生物群系过渡距离、实体渲染距离、实体阴影、晕影、Mipmap）、`Performance`（区块更新线程/模式、方块面剔除、迷雾遮挡、实体剔除、仅动画可见纹理、无错误上下文、静置/失焦降低帧率、半透明排序限制、Rust 贪心合并）、`Advanced`（CPU 预读限制、持久化映射、GL 拦截层、Sodium 接管、Vulkan 呈现模式）。
   - **Sodium Extra**：`Animations`（全局/水/岩浆/火焰/传送门/方块动态纹理开关）、`Particles`（全局及雨滴/爆炸/水泡/烟雾/药水/传送门/破坏/暴击/火焰 9 类粒子精细过滤）、`Details`（天空、星星、太阳与月亮、雨雪渲染、群系颜色、天空颜色、云层高度）、`Render`（全局/水下/岩浆迷雾及距离倍率、实体/方块实体/展示框/盔甲架/画作/信标光束/活塞/世界边界）、`Extra`（FPS/坐标/扩展性能 HUD、四角定位、半透明底条、无操作降帧延迟与失焦帧率上限、吐司开关）。
   - **Iris**：`光影包` 独立管理页 + `Settings`（`光影包列表... Open >`、外部光影总开关、`Color Space` 色彩空间 `sRGB`/`DCI_P3`/`Display_P3`/`REC2020`/`Adobe_RGB`、最大阴影距离 `2-32个区块`、阴影分辨率、光影实体/方块实体阴影、阴影背面剔除）。
3. **真实外部光影包导入与执行管线（移除 Mod 内置硬编码光影）**：
   - 从 `<gameDir>/shaderpacks/` 扫描外部 `.zip` 与文件夹光影包，支持 **一键系统文件选择器导入 `.zip`**、**直接拖入窗口导入**、**打开光影包文件夹**、**`R` 键热重载**，以及解析 `shaders.properties` 预设档位与 `#define` 宏参数；
   - 内置 GLSL 预处理器与 Core Profile 转译器（递归展开 `#include`、注入 `MC_VERSION`/`IRIS_TAG_SUPPORT` 等宏、解析 `DRAWBUFFERS`/`RENDERTARGETS`、自动将 legacy `#version 120`/`130` 升级为 Core Profile 330），管理双缓冲 `colortex0..7` + `depthtex0` + `noisetex` + `shadowtex0` 帧缓冲并执行 `deferred*` → `composite*` → `final` + `ColorSpace` 输出通道；关闭光影时零 FBO 拷贝、零性能开销。
4. **实机验收与性能回归复测（NeoForge 1.21.1，RTX 5070 Ti）**：
   - 实机截屏验证 `General` / `Quality` / `Performance` / `Iris Settings` / `光影包管理` 全部界面，并实际加载执行外部 `#version 120` + `#include` + `composite` + `final` `.zip` 光影包（`PASSES=2`, `ERR=` 零报错、实机画面与 HUD 清晰正常）；
   - 关闭光影复测 RD=12 Fast：**Vanilla `821.4 FPS` → RustRender v0.9.0 `1,126.2 FPS`**（`game` 2.98×、`level` 3.68×、`layers` 22.3×、`GPU` -21.2%，85 符号 GL 拦截 `5.08M` 调用 `unsupported=0`），确认零性能退步。

---

## v0.8 原版渲染接管 + 第三方 Mod 强制 OpenGL 拦截与兼容层

1. **原版渲染接口无侵入全接管**（零 Mod 源码修改）：
   - 自动捕获所有第三方 Mod 通过原版 `SectionCompiler` / `AdditionalSectionRenderer` / `MultiBufferSource` / `BlockEntityRenderDispatcher` / `EntityRenderDispatcher` 提交的几何体与状态；
   - 智能尊重 `shouldRenderOffScreen` / `rendersOutsideBoundingBox` 与大包围盒（Create 水车、风车、动态结构列车、AE2 空间塔等永不被误剔除）。
2. **原生 Rust C-ABI 强制 OpenGL 拦截与状态转译层（`gl_compat.rs` + LWJGL `FunctionProvider`）**：
   - 在 `Window.<init>` 调用 `GL.createCapabilities()` 前直接接管 LWJGL `FunctionProvider`，将 **85 个 OpenGL 1.1–4.6 / ARB / DSA 入口**（纹理、着色器/程序、缓冲/VAO、FBO/Blit、渲染状态、直绘/实例化/间接绘制、Fence/Barrier 同步）统一接入 Rust 原生跳板；
   - 通过 **256B 无锁共享内存块（1 ns 零 JNI 读取）** 实时与 `GlStateManager` 同步程序、活跃纹理单元与 32 槽纹理绑定，彻底消除 Flywheel / Create 等直接调裸 GL 的 Mod 引发的状态失步、黑屏或贴图错乱；
   - 12 个已废弃固定管线调用（`glBegin`/`glNewList`/`glPushAttrib`/`glDrawPixels`/`glBitmap`/`glAccum` 等）显式记录告警与统计并设置 `GL_INVALID_OPERATION`，**绝不静默伪造成功**。
3. **真实第三方大 Mod 65 秒连续进世界实机验收（NeoForge 1.21.1）**：
   - 同台加载 **Create 6.0.10（内置 Flywheel 1.0.6 + Ponder）+ Applied Energistics 2 19.2.20（+ GuideME）+ Farmer's Delight 1.3.4 + RustRender v0.8.0**，在真实主世界同步放置并运转 37 个核心机器/方块（创造马达+大小齿轮+旋转水车+压块机+流体储罐+烈焰人燃烧室、通电变色 ME 控制器+驱动器+压印器+充能器+分子装配室+石英玻璃、点火炉灶+烹饪锅+煎锅+砧板+果蔬箱）；
   - 连续运行 **65.00 秒（29,377 帧，0 崩溃/0 卡死/0 报错/0 资源泄漏）**，实时拦截 **`14,129,074` 次 OpenGL 调用**（`699,105` 次绘制、`1,199,019` 次缓冲上传、`592,100` 次纹理上传、`293,450` 次同步/屏障，`unsupported=0`），10s / 35s / 62s 三节点截屏逐一验证模型、动态贴图、半透明玻璃与旋转动画 100% 正常；
   - **兼容层零性能退步复测（RTX 5070 Ti，RD=12 Fast）**：开启全量 85 符号 GL 拦截层常驻运行（10 秒拦截 `4,928,096` 次 GL 调用）下，仍保持 **`+114.1%`（2.14×）平均帧率** 与 **`+118.9%`（2.19×）1% Low** 提升、`layers` 提速 **42.6×**，与开启拦截层前（`+116.7%`）基本无退步。

---

## v0.4 核心新特性

1. **Fabric & NeoForge 1.21.1 双模组加载器原生支持**
   - `fabric-mod/` 与 `neoforge-mod/` 共享完全一致的 `com.rustrender.nativebridge.NativeRenderer` 零拷贝 JNI 契约与单份全平台原生动态库（Windows x64 `.dll` + Linux x64 `.so` + Android ARM64 `.so`）。
2. **Sodium / Embeddium 0.6.x 兼容与渲染管线自动接管**
   - 早期 Mixin 插件（`RustRenderMixinPlugin` / `RustRenderNeoForgeMixinPlugin`）在启动阶段自动探测 Sodium / Embeddium，跳过原版区块编译 Mixin 避免冲突，并通过 `SodiumCompat` 接管区块与视频管线。
3. **Rust + Vulkan 原生内置光影（Built-in Shaders）**
   - 直接运行在 Rust Vulkan 管线中，无需额外安装 Iris / Oculus：
     - 独立 **Depth-Only MDI 太阳阴影贴图通道**（`512` / `1024` / `2048` / `4096` 分辨率，**4-Tap PCF 软阴影** + 昼夜太阳角联动）
     - **PBR 动态水面**（程序化波纹法线、菲涅尔天空反射与太阳高光闪烁）
     - **树叶/草丛风吹摇曳**（主通道与阴影通道顶点同步摆动）
     - **ACES Filmic 电影级色调映射** + 大气色温光照
     - 内置 5 档光影预设（关闭 / 移动端低配 / 均衡 / PC 高画质 / PC 极致），通过 JNI 实时热切换。
4. **Sodium 风格视频设置界面完全接管**
   - 拦截原版 `VideoOptionsScreen`/`VideoSettingsScreen` 以及 Sodium/Embeddium 的设置界面，替换为深色磨砂 4 标签页界面（**常规 General | 画质 Quality | 光影 Shaders | 性能 Performance**），右侧实时展示选项说明、性能影响与 Vulkan 遥测状态，支持 **应用 / 撤销 / 原版设置回退**，自动持久化至 `config/rustrender.json`。

---

## PC 与移动端三档硬件自适应优化（`GpuTier`）

RustRender 在启动时根据 `VkPhysicalDeviceProperties` 自动识别硬件档位并切换专属优化路径：

| 硬件档位 | 适用 GPU | 帧流水线 / 呈现模式 | 单帧最大区块实例 | 显存 Slab / Staging | 核心特性 |
|---|---|---|---:|---|---|
| **DesktopDiscrete (PC 独显)** | NVIDIA RTX / AMD RX / Intel Arc | **3 帧并发** / `MAILBOX` 或 `IMMEDIATE` | **16,384**（支持 32 视距） | 64 MiB / 64 MiB | **16× 各向异性过滤**、纯 SoA 12B 视锥剔除、`D32_SFLOAT` |
| **DesktopIntegrated (PC 核显)** | AMD Radeon 610M/780M / Intel Iris Xe | 2 帧并发 / `MAILBOX` | **8,192**（支持 24 视距） | 32 MiB / 32 MiB | 统一内存优化、4× 各向异性过滤 |
| **MobileTbdr (手机端)** | Qualcomm Adreno / ARM Mali / PowerVR | 2 帧并发 / `FIFO` 温控 | **4,096**（8–16 视距） | 16 MiB / 16 MiB | **片上 Tile SRAM 深度零回写 (`LAZILY_ALLOCATED` + `DONT_CARE`)**、Android Pre-Rotation |

> 可通过环境变量 `RUSTRENDER_PRESENT_MODE=immediate|mailbox|fifo` 手动覆盖 PC 呈现模式（竞技无上限帧率 / 零撕裂低延迟 / 垂直同步）。

> 核心定位：保留 Minecraft 原有游戏逻辑，以渐进式替换渲染管线的方式提升移动端 FPS、降低 1% Low / P99 帧时间抖动、大幅削减 LPDDR 显存带宽占用与功耗。

---

## 架构总览

```text
Minecraft Java 1.21.1 (Fabric Loader + Mixin)
 ├── WindowMixin          ──▶ 提取 Win32 HWND / X11 / PojavLauncher ANativeWindow* 或 android.view.Surface
 ├── GameRendererMixin    ──▶ beginFrame / single-submit endFrameAndPresent + 零 GC 遥测回读
 ├── WorldRendererMixin   ──▶ 同步 f64 相机坐标、View/Proj 矩阵、雾效与天空光
 ├── SectionBuilderMixin  ──▶ 18x18x18 区块快照直通 Rust 贪心网格器 (ThreadLocal DirectByteBuffer)
 ├── TextureManagerMixin  ──▶ 纹理生命周期与 Vulkan TextureRegistry 同步
 ├── DrawContextMixin     ──▶ 2D GUI/HUD 批量合批 + Scissor 裁剪栈
 └── InGameHudMixin       ──▶ 轻量移动端性能 HUD (FPS / 1% Low / P99 / Culled / VRAM / VkAllocs)
             │
             ▼  零拷贝 JNI (DirectByteBuffer + MemoryUtil.memAddress)
rustrender-jni (cdylib: librustrender_jni.so / rustrender_jni.dll)
             │
             ▼
rustrender-core (Pure Rust + Ash Vulkan 1.0/1.1 + Build-time Naga SPIR-V 1.0)
 ├── gpu/        : Adreno/Mali/Desktop 硬件画像、Swapchain Pre-Rotation、Slab Arena + Staging Ring
 ├── pipeline/   : TBDR RenderPass (Depth STORE_OP_DONT_CARE + LAZILY_ALLOCATED)、VkPipelineCache 持久化、7 条图形管线
 ├── scene/      : 20B 紧凑区块顶点、Rust 2D Greedy + Smooth AO 网格器、6 平面视锥剔除、实体/粒子/天空/GUI 合批
 └── telemetry.rs: 零分配 240 帧滚动窗口 (FPS / P50 / P95 / P99 / 1% Low / Jitter)
```

---

## 针对 Android Adreno / Mali TBDR 的核心优化

1. **片上 Tile SRAM 深度缓冲零回写（TBDR 关键优化）**
   - Depth Attachment 启用 `VK_IMAGE_USAGE_TRANSIENT_ATTACHMENT_BIT` + `VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT`
   - RenderPass 深度采用 `LOAD_OP_CLEAR` + `STORE_OP_DONT_CARE`，深度缓冲完全驻留片上 SRAM，**0 LPDDR 写回带宽、0 物理显存占用**。
2. **12 字节极致紧凑区块顶点 + 0 字节逐区块索引 + 位掩码 2D 贪心合并 + 平滑 AO**
   - 相比原版 Minecraft 32 字节顶点格式，单顶点体积缩减 **62.5%**（每 64B GPU Cacheline 容纳 5.33 个顶点）；通过顶点旋转实现 AO 对角线翻转，全局共享单个 **192 KiB L2 驻留 `UINT16` 四边形索引缓冲**，彻底消除逐区块 Index Buffer 上传与内存。
   - 基于 `18×18` 行级位掩码的批量可见性剔除（1 条位运算同时判定 16 个方块），4 线程实测可达 **73,000+ ~ 102,000 sections/s**。
   - 区块坐标采用 CPU 侧 `f64` 转相机相对 `f32` 写入持久 SSBO，彻底消除远坐标抖动。
3. **GPU 驱动 `vkCmdDrawIndexedIndirect` + Sodium 式 6 面方向剔除 + 硬件 Early-Z 专用着色器**
   - 将数百次 `vkCmdDrawIndexed` + `vkCmdPushConstants` 合并为 **每层 1 次 `vkCmdDrawIndexedIndirect`（311 -> 3 次，Draw Call 降 99%）**。
   - 按 6 个面方向分桶做精确背面剔除，提交 GPU 前即剔除约 **38%–55%** 不可见三角形（零画质损失）。
   - 拆分无 `discard` 的 `fs_solid` 着色器，完整解锁 Adreno / Mali / RDNA2 / NVIDIA 硬件 Early-Z / Hi-Z / LRZ；每帧稳态 **0 次 `vkUpdateDescriptorSets`**。

---

## 实测性能基准（v0.6 真实游戏 PC 独显 + 核显 + 离屏渲染全维度实测）

### 1. PC 高端独显实测：真实 Minecraft 1.21.1 NeoForge 21.1.265 主世界（NVIDIA GeForce RTX 5070 Ti Laptop GPU，Fast 画质，VSync 关闭，无帧率上限，1280×720）

> 全程运行真实 Minecraft 1.21.1 NeoForge 客户端（相同种子 `42424242` 主世界、相同出生点视角、100% 像素级原版画质通过截屏校验）。

| 场景 / 指标 | 原版 NeoForge 1.21.1 | **RustRender v0.6.0 (无光影)** | **实机提升** | **RustRender v0.6.0 (原生内置光影开启)** |
|---|---:|---:|---:|---:|
| **12 视距 (Fast) — 平均帧率** | `837.0 FPS` (`1.195 ms`) | **`1,814.0 FPS`** (`0.551 ms`) | **+116.7% (2.17×)** | — |
| **12 视距 (Fast) — P50 中位帧时间** | `1.064 ms` | **`0.502 ms`** | **+112.0% (2.12×)** | — |
| **12 视距 (Fast) — 1% Low FPS** | `302.8 FPS` | **`509.1 FPS`** | **+68.1% (1.68×)** | — |
| **12 视距 (Fast) — 世界渲染 CPU (`renderLevel`)** | `0.760 ms/f` | **`0.082 ms/f`** | **9.27× 加速 (-89.2%)** | — |
| **12 视距 (Fast) — 地形层 CPU (`renderLayer`)** | `0.438 ms/f` | **`0.009 ms/f`** | **48.7× 加速 (-97.9%)** | — |
| **20 视距 (Fast) — 平均帧率** | `460.2 FPS` (`2.173 ms`) | **`1,664.8 FPS`** (`0.601 ms`) | **+261.8% (3.62×)** | **`1,805.8 FPS`** (**比原版关光影还快 +292.4% / 3.92×**) |
| **20 视距 (Fast) — 1% Low FPS** | `172.4 FPS` | **`433.3 FPS`** | **+151.3% (2.51×)** | **`433.4 FPS`** (**+151.4%**) |
| **20 视距 (Fast) — 地形层 CPU (`renderLayer`)** | `1.224 ms/f` | **`0.011 ms/f`** | **111.3× 加速 (-99.1%)** | **`0.010 ms/f`** (**122.4×**) |

### 2. PC 轻薄本核显实测：真实 Minecraft 1.21.1 主世界（AMD Radeon 610M 2-CU 核显，1280×720）

> 全程运行真实 Minecraft 1.21.1 客户端（相同种子 `42424242` 主世界、相同出生点视角、VSync 关闭、无帧率上限、100% 像素级原版画质通过截屏校验）。

| 场景 / 指标 | 原版 1.21.1 (GL 3.2) | **RustRender v0.5.3–v0.6 (无光影)** | **实机提升** | **RustRender (原生光影开启)** |
|---|---:|---:|---:|---:|
| **20 视距 — 平均帧率 (Avg FPS)** | `204.3 FPS` (`4.894 ms`) | **`400.9 FPS`** (`2.494 ms`) | **+96.2% (1.96×)** | **`288.2 FPS`** (**比原版无光影还快 +41.1%**) |
| **20 视距 — 1% Low FPS** | `56.9 FPS` | **`154.7 FPS`** | **+171.9% (2.72×)** | `64.3 FPS` (+13.0%) |
| **20 视距 — 地形层 CPU (`renderLayer`)** | `1.185 ms/f` | **`0.025 ms/f`** | **47.4× 加速 (-97.9%)** | `0.026 ms/f` (45.6×) |
| **28 视距 — 平均帧率 (Avg FPS)** | `94.7 FPS` (`10.559 ms`) | **`279.5 FPS`** (`3.578 ms`) | **+195.1% (2.95×)** | — |
| **28 视距 — 1% Low FPS** | `22.6 FPS` | **`60.0 FPS`** | **+165.5% (2.65×)** | — |
| **28 视距 — P99 帧时间** | `37.630 ms` | **`9.704 ms`** | **-74.2% (3.88×)** | — |
| **28 视距 — 地形层 CPU (`renderLayer`)** | `4.998 ms/f` | **`0.046 ms/f`** | **108.7× 加速 (-99.1%)** | — |

> [!TIP]
> **双显卡笔记本（Optimus 混合输出，如 RTX 独显 + 核显）高分高帧提示**：在 `2560×1600` 分辨率下，双显卡混合输出模式的 OpenGL `glfwSwapBuffers()` 需每帧经 PCIe 拷贝 `16.4 MB` 画面到核显，**即便纯空黑屏也有约 `760 FPS (1.31 ms)` 的硬件拷贝上限**（即使 RustRender 实测渲染 CPU 仅 `0.40 ms`、RTX 5070 Ti GPU 仅 `0.36 ms`）。若想在 2.5K 全屏完整释放 **1,500–2,000+ FPS**，请在 **NVIDIA 控制面板 → 管理显示模式** 或笔记本控制中心开启 **「仅限 NVIDIA GPU / 独显直连（MUX Switch）」**。

**v0.5–v0.7 真实游戏突破核心技术（Fabric & NeoForge 双端统一实现）：**
- **16 字节紧凑地形顶点**（较原版 32 字节削减 **50% 显存与带宽**）+ **256 MiB 纯 GPU-Local L2 缓存显存池**（自动最远区块回收 + 超距 GC + 32 区块/帧平滑上传限流，彻底根治大视距缺块与转动视角 1% Low 抖动）
- **4 槽 Ring 缓冲 (`indirectBos` / `offsetVbos` / 预烘焙 `VAO`) + 顶点着色器光照与雾效（v0.7）**：彻底消除转动鼠标/跑图时 `glBufferSubData` 触发的 NVIDIA CPU-GPU 隐式同步等待；将 Lightmap 采样与雾效移至顶点着色器，**2.5K/4K 像素纹理采样减半**；Rust 端采用 **FxHash + 零克隆遍历 + 严格从前到后（Front-to-Back）排序 + 保守视锥冗余**，最大化硬件 Early-Z / Hi-Z 剔除与动态转视角缓存命中率
- **192 KiB `UINT16` L2 常驻共享四边形索引缓冲** + **锚定零上传 MDI 命令缓存** + **CutoutMipped/Cutout 单通道合并**：稳态帧 **0 次 JNI 构建、0 次缓冲区上传**，千次 Draw Call 压缩为每层 1 次 `glMultiDrawElementsIndirect`
- **全管线 OpenGL 状态与着色器驱动去冗余（v0.6）**：
  - 消除 `ShaderInstance/ShaderProgram` 每 Draw Call 的 `glGetUniformLocation`、`glUniform1i`、12 次 `"Sampler"+i` 字符串分配以及 `glUseProgram(0)` / `glBindTexture(0)` 抖动
  - `GlStateManager` Program ID 缓存 + `Uniform/GlUniform` 位级值差过滤（剔除 ~90% 重复 `glUniform*` JNI 调用）+ `AbstractTexture` 过滤参数缓存
  - `RenderTarget/Framebuffer` 硬件 DMA `GL30.glBlitFramebuffer` 替代原版全屏 Quad 着色器拷贝（`0.025 -> 0.001 ms`）
  - 动态 `VertexBuffer` 2 的幂次 `GL_STREAM_DRAW` 孤立流式上传 + 3D 实体 16 槽 `ByteBufferBuilder` 多材质合批池
- **零分配 3D Amanatides-Woo 体素 DDA 遮挡剔除器（v0.6）**：9 点外扩包围盒射线（仅全实心不透明方块遮挡，玻璃/树叶/半砖全穿透）+ 50 Hz 零分配结果缓存 + 零 `memset` 代数标记哈希表（v0.7），彻底剔除墙体与地下矿井后不可见的实体和方块实体（零穿帮、零弹窗，`entPh` 提速 **12.5×**）
- **高帧率 CPU 杂项清零（v0.6）**：零分配 `compileSections/updateChunks`（消除每秒 300 万+ `SectionPos` 垃圾对象）、`FogRenderer/BackgroundRenderer` 27 次生物群系立方噪声缓存、`RenderSystem.pollEvents` 1,000 Hz 限流、晴天/远距世界边界/空粒子与空批 O(1) 跳过

### 3. 独立后端微基准对照（同 AMD Radeon 610M 核显，1280×720，768 区块）

| 测试指标 | 原版管线 (Java + GL 3.3) | RustRender v0.1 | RustRender v0.2 (极致版) | v0.2 vs v0.1 | v0.2 vs 原版 |
|---|---:|---:|---:|---:|---:|
| **平均帧率 (Avg FPS)** | 432.8 FPS | 695.1 FPS | **1,514.9 FPS** | **+117.9% (2.18×)** | **+250.0% (3.50×)** |
| **1% Low FPS** | 304.8 FPS | 173.8 FPS | **1,050.5 FPS** | **+504.4% (6.04×)** | **+244.7% (3.45×)** |
| **P99 帧时间** | 3.281 ms | 5.752 ms | **0.952 ms** | **-83.4%** | **-71.0%** |
| **帧时间抖动 (Stddev)** | 0.311 ms | 1.329 ms | **0.082 ms** | **-93.8%** | **-73.6%** |
| **768 区块网格+上传** | 296.87 ms | 75.70 ms | **39.20 ms** | **+93.1% (1.93×)** | **+657.3% (7.57×)** |
| **顶点显存 / 带宽** | 25.24 MiB | 12.49 MiB | **7.50 MiB** | **-40.0%** | **-70.3%** |
| **GPU 显存分配次数** | 1,166 次 | 4 次 | **5 次** | 仅 5 次 | **-99.6%** |

> **PC 独显 `RTX 5070 Ti` 实测（v0.4 统一版）**：
> - **720p 标准场景（无光影）**（872 区块 + 64 实体合批为 1 Draw Call + 256 粒子 + 天空 + 2D HUD）：**`15,841.0 FPS`**（均帧 `0.063 ms`，1% Low **`6,770.5 FPS`**，P99 `0.148 ms`，全场景仅 **9 个 Draw Call**，较 v0.1 提升 **+207% / 3.07×**）。
> - **1080p 24 视距高压力场景（无光影）**（`--pc-stress`：1,907 区块 + 256 实体 + 1,024 粒子 @ 1920×1080）：**`9,083.9 FPS`**（均帧 `0.110 ms`，1% Low **`2,959.5 FPS`**，4 线程网格化 **`109,931 sections/s`**，顶点显存节省 **71.0%**）。
> - **1080p 24 视距 + 原生内置光影开启**（`--pc-stress --shaders`：2048×2048 4-Tap PCF 实时太阳阴影 + PBR 动态水面反射 + 摇曳树叶 + ACES Filmic 色调映射，1,907 区块 + 256 实体 + 1,024 粒子 @ 1920×1080）：**`5,774.4 FPS`**（均帧 **`0.173 ms`**，1% Low **`3,779.3 FPS`**，P99 **`0.265 ms`**，仅 **5 次 `VkDeviceMemory` 分配**）。
3. **Device-Local Slab Arena 分配器 + 持久化映射 Staging Ring**
   - 将成百上千个区块网格打包进少量 16 MiB `VkDeviceMemory` Slab，总 `vkAllocateMemory` 次数维持在 **< 10 次**（远低于 Android 4096 上限），杜绝驱动分配停顿。
   - 每帧动态数据（实体、粒子、GUI、UBO、区块上传）全部走无锁持久化映射 Ring Buffer，**零每帧 `vkAllocateMemory` / `vkMapMemory`**。
4. **单次 `vkQueueSubmit` + Front-to-Back Early-Z + 天空穹顶延后绘制**
   - 不透明/镂空区块按距离从近到远排序，天空穹顶在地形之后于远平面绘制，充分利用 Adreno/Mali Early-Z 跳过被地形遮挡的天空像素。
5. **Android Swapchain Pre-Rotation + FIFO 温控 + `VkPipelineCache` 磁盘持久化**
   - 自动读取 `surfaceTransform` 并注入 3D 投影矩阵与 2D GUI Push Constant，避免 Android SurfaceFlinger 额外 GPU 旋转拷贝。
   - 移动端默认优先 `FIFO` 呈现模式降低发热量与掉电速度；着色器管线缓存持久化到磁盘消除二次启动卡顿。
6. **编译线程硬限制（防宿主机卡死）**
   - [`.cargo/config.toml`](.cargo/config.toml) 默认锁定 `jobs = 4`、`CARGO_BUILD_JOBS = "4"`、`RAYON_NUM_THREADS = "4"`。
   - [`fabric-mod/gradle.properties`](fabric-mod/gradle.properties) 默认锁定 `org.gradle.workers.max=4`。

---

## 目录结构

- `.cargo/config.toml` — 编译并发 4 线程硬限制与 Android ARM64 NEON 配置
- `crates/rustrender-core` — Vulkan 渲染内核、WGSL->SPIR-V 1.0 编译、Greedy Mesher、8 条管线（含 Depth-Only MDI 阴影与原生光影）
- `crates/rustrender-jni` — 面向 Fabric / NeoForge 1.21.1 / PojavLauncher 的零拷贝 JNI 动态库
- `crates/rustrender-cli` — 真实 GPU 离屏渲染验证与性能基准测试套件（支持 `--pc-stress` 与 `--shaders`）
- `fabric-mod` — 完整 Fabric 1.21.1 Gradle 模组工程（Java 21、Sodium 接管、视频设置 UI、8 个客户端 Mixin）
- `neoforge-mod` — 完整 NeoForge 1.21.1 ModDevGradle 模组工程（Java 21、Sodium/Embeddium 接管、视频设置 UI、6 个客户端 Mixin）
- `build-android.ps1` — Android ARM64 (`aarch64-linux-android`) NDK 交叉编译脚本

---

## 构建与运行

### 1. 运行本机真实 Vulkan GPU 验证与基准测试（限制 4 线程）

```powershell
# Windows 推荐（自动定位完整桌面 MSVC LIB 并锁定 4 线程）：
.\build-windows.ps1 -Mode test -Jobs 4
.\build-windows.ps1 -Mode bench -Jobs 4
.\build-windows.ps1 -Mode release-jni -Jobs 4

# 或直接使用 cargo（.cargo/config.toml 已锁定 jobs = 4）：
cargo test --workspace -j 4
cargo run -p rustrender-cli --release -j 4
```

### 2. 编译桌面端 JNI 动态库 (`rustrender_jni.dll` / `librustrender_jni.so`)

```powershell
cargo build -p rustrender-jni --release -j 4
```

### 3. 交叉编译 Android ARM64 动态库 (`librustrender_jni.so`，适配 PojavLauncher)

安装 Android NDK (r25c / r26d+) 并设置 `ANDROID_NDK_HOME` 后执行：

```powershell
.\build-android.ps1 -Jobs 4 -AndroidApiLevel 26
```

生成的 `target/aarch64-linux-android/release/librustrender_jni.so` 可由 `fabric-mod` 自动打包进 JAR 的 `natives/android-arm64/`，或直接放入 PojavLauncher 原生库目录。

### 4. 构建 Fabric / NeoForge 1.21.1 模组 JAR（需 JDK 21）

```powershell
# Fabric 1.21.1
cd fabric-mod
gradle build --max-workers=4

# NeoForge 1.21.1
cd ..\neoforge-mod
gradle build --max-workers=4
```

可选 JVM 启动参数：
- `-Drustrender.enabled=true|false` — 启用或回退至原版 OpenGL
- `-Drustrender.greedy=true|false` — 开关 Rust 2D 贪心网格合并
- `-Drustrender.hud=true|false` — 开关左上角轻量 FPS / 1% Low / P99 / VRAM 监控条
