# RustRender

> [!WARNING]
> **声明 / Notice**：本项目为 **AI 生成的实验性项目（AI-Generated Experimental Project）**，用于探索以 Rust + Vulkan / Native MDI 在 **PC（Windows / Linux，NVIDIA / AMD / Intel）** 与 **Android 移动端（ARM64 Adreno / Mali / PojavLauncher）** 优化 Minecraft Java Edition 渲染管线的架构原型。请勿直接用于生产或重要存档环境。  
> 项目仓库：https://github.com/com-in/RustRender

**RustRender** 是一个面向 **Minecraft Java Edition 1.21.1 & 1.21.11（Fabric & NeoForge 双加载器）** 的跨平台原生渲染器，以 **Rust + Vulkan (`ash`) / 16B Native MDI** 为核心，通过零拷贝 JNI 与客户端 Mixin 在保留原版游戏逻辑的前提下替换并加速渲染管线，同时提供 **Sodium 0.6+ / Sodium Extra / Iris 风格视频设置界面**、**外部光影包导入管线** 与 **第三方 Mod OpenGL 强制拦截兼容层**。

---

## 核心特性

### 1. 原生 Rust 高性能渲染管线
- **紧凑顶点与间接绘制（MDI）**：16 字节桌面端 / 12 字节移动端紧凑地形顶点，全局共享 192 KiB `UINT16` 四边形索引缓冲，千次区块 Draw Call 合并为每层 1 次 `MultiDrawIndirect`。
- **零停顿帧流水线**：4 槽环形缓冲区（Ring Buffer）消除转动视角时的 CPU-GPU 同步等待；顶点着色器轻量化光照与雾效采样；Rust 端 `FxHash` + 严格从前到后（Front-to-Back）排序最大化硬件 Early-Z / Hi-Z。
- **双阶段遮挡剔除**：O(1) 代数标记区块可见集 + 50 Hz 零分配 3D Amanatides-Woo 体素 DDA 射线剔除，跳过墙体与洞穴背后的不可见实体与方块实体。
- **Android TBDR 深度优化**：Depth Attachment 启用 `LAZILY_ALLOCATED` + `STORE_OP_DONT_CARE` 实现片上 Tile SRAM 零写回；Slab Arena 显存池（总 `vkAllocateMemory < 10` 次）、Swapchain Pre-Rotation 与 `VkPipelineCache` 磁盘持久化。

### 2. 第三方 Mod 兼容与 OpenGL 强制拦截层
- **原版渲染接口无侵入接管**：无需修改 Mod 源码，自动尊重 `shouldRenderOffScreen` / `getRenderBoundingBox()` 及大型多方块实体边界（Create 水车、风车、动态结构列车、AE2 空间塔等不误剔除）。
- **原生 Rust C-ABI OpenGL 拦截层（85 个核心符号）**：在 `GL.createCapabilities()` 之前替换 LWJGL `FunctionProvider`，拦截纹理、着色器/程序、VBO/VAO、FBO/Blit、渲染状态、直绘/实例化/间接绘制及 Fence/Barrier 同步。
- **零 JNI 状态同步**：256 字节无锁共享内存块（~1 ns 读取）实时与 `GlStateManager` 同步当前程序与 32 个纹理槽位，防止 Flywheel 等直接调用 OpenGL 的 Mod 引起状态失步。
- **严格透明的错误处理**：12 个已废弃固定管线调用（`glBegin` / `glNewList` / `glPushAttrib` / `glDrawPixels` 等）显式记录告警日志并设置 `GL_INVALID_OPERATION`，绝不静默伪造成功。

### 3. Sodium 0.6+ / Sodium Extra / Iris 风格视频设置界面
- **现代交互体验**：顶部全宽实时搜索栏（`搜索选项......`）、左侧分组滚动导航栏、扁平方形复选框、悬停/拖拽滑块、禁用态删除线与带彩色性能影响标签的悬浮提示卡。
- **全量设置整合（真实接入生效）**：
  - **RustRender (Sodium)**：`General`（渲染/模拟距离、亮度、界面尺寸、全屏模式与分辨率、垂直同步、最大帧率、FOV、攻击/保存指示器）、`Quality`（图像品质、改进透明显示、云与云层距离、天气品质/半径、可透视树叶、粒子、平滑光照、生物群系过渡、实体距离/阴影、晕影、Mipmap）、`Performance`（区块更新线程/模式、方块面剔除、迷雾遮挡、实体剔除、仅动画可见纹理、无错误上下文、静置/失焦降帧、半透明排序限制、Rust 贪心合并）、`Advanced`（CPU 预读、持久化映射、GL 拦截层、Sodium 接管、Vulkan 呈现模式）。
  - **Sodium Extra（钠扩展）**：`Animations`（全局/水/岩浆/火焰/传送门/方块纹理动画）、`Particles`（全局 + 9 类精细粒子过滤）、`Details`（天空、星星、日月、雨雪、群系/天空颜色、云层高度）、`Render`（全局/水下/岩浆迷雾及距离倍率、实体/方块实体/展示框/盔甲架/画作/信标光束/活塞/世界边界）、`Extra`（FPS/坐标/扩展性能 HUD、四角定位、半透明背景、降帧参数、吐司开关）。
  - **Iris**：`光影包` 独立管理页 + `Settings`（`光影包列表... Open >`、外部光影开关、`Color Space` `sRGB`/`DCI_P3`/`Display_P3`/`REC2020`/`Adobe_RGB`、最大阴影距离 `2–32` 区块、阴影分辨率、实体/方块实体阴影、阴影背面剔除）。

### 4. 外部 OptiFine / Iris 光影包导入管线
- **仅加载外部光影包（不内置伪光影）**：扫描 `<游戏目录>/shaderpacks/` 下的 `.zip` 与文件夹光影包，支持 **一键系统文件选择器导入**、**直接拖入窗口导入**、**打开文件夹**、**`R` 键热重载**，并可解析 `shaders.properties` 预设档位与 `#define` 宏参数。
- **GLSL 预处理器与 Core Profile 转译器**：支持递归 `#include`、标准 MC/Iris 宏注入、`DRAWBUFFERS`/`RENDERTARGETS` 解析及 legacy `#version 120/130` 到 Core Profile 330 自动转译；双缓冲 `colortex0..7` + `depthtex0` + `noisetex` 执行 `deferred*` → `composite*` → `final` + `ColorSpace` 通道。关闭光影时零 FBO 拷贝、零性能开销。

---

## 硬件自适应档位（`GpuTier`）

启动时自动依据 `VkPhysicalDeviceProperties` 切换硬件档位（PC 可通过 `RUSTRENDER_PRESENT_MODE=immediate|mailbox|fifo` 覆盖呈现模式）：

| 硬件档位 | 适用 GPU | 并发 / 呈现模式 | 最大区块实例 | Slab / Staging | 关键策略 |
|---|---|---|---:|---|---|
| **DesktopDiscrete** | NVIDIA RTX / AMD RX / Intel Arc | 3 帧 / `MAILBOX` 或 `IMMEDIATE` | 16,384（最高 32 视距） | 64 / 64 MiB | 16× 各向异性、纯 SoA 视锥剔除、`D32_SFLOAT` |
| **DesktopIntegrated** | Radeon 610M/780M / Intel Iris Xe | 2 帧 / `MAILBOX` | 8,192（最高 24 视距） | 32 / 32 MiB | 统一内存优化、4× 各向异性 |
| **MobileTbdr** | Adreno / Mali / PowerVR | 2 帧 / `FIFO` 温控 | 4,096（8–16 视距） | 16 / 16 MiB | 片上 SRAM 深度零写回、Android Pre-Rotation |

---

## 实测数据与 Mod 兼容性验收

### 1. 真实 Minecraft 1.21.1 性能对比（无帧率上限、VSync 关闭、1280×720）

| 测试环境与场景 | 原版 1.21.1 | **RustRender** | 实测提升 |
|---|---:|---:|---:|
| **RTX 5070 Ti（外接独显直连）** | 1,258 FPS | **3,096 FPS** | **+146.1% (2.46×)** |
| **RTX 5070 Ti — 12 视距 Fast** | 837.0 FPS | **1,814.0 FPS** | **+116.7% (2.17×)** |
| **RTX 5070 Ti — 20 视距 Fast** | 460.2 FPS | **1,664.8 FPS** | **+261.8% (3.62×)** |
| **RTX 5070 Ti — 12 视距（含全量 GL 拦截层）** | 365.7 FPS | **782.8 FPS** | **+114.1% (2.14×)** |
| **Radeon 610M 核显 — 20 视距** | 204.3 FPS | **400.9 FPS** | **+96.2% (1.96×)** |
| **Radeon 610M 核显 — 28 视距** | 94.7 FPS | **279.5 FPS** | **+195.1% (2.95×)** |

> [!TIP]
> **双显卡笔记本（Optimus 混合输出）提示**：2.5K 全屏下混合输出每帧需经 PCIe 向核显拷贝画面，存在约 760 FPS 硬件上限；在显卡控制面板或笔记本控制中心开启 **独显直连（MUX Switch）** 或使用外接独显接口可释放完整性能。

### 2. 真实第三方 Mod 65 秒连续进世界验收（NeoForge 1.21.1）

| 验收项目 | 结果 |
|---|---|
| 加载 Mod 组合 | **Create 6.0.10（+ Flywheel 1.0.6 + Ponder）+ Applied Energistics 2 19.2.20（+ GuideME）+ Farmer's Delight 1.3.4** |
| 实机运转场景 | 37 个核心机器与方块同屏运转（旋转水车/齿轮/机械压机/流体罐、变色 RGB ME 控制器/驱动器/装配室/石英玻璃、炉灶/厨锅/切菜板） |
| 稳定性与拦截统计 | 连续运行 **65.00 秒（29,377 帧，平均 451.9 FPS）**，拦截 **`14,129,074` 次 OpenGL 调用**（`unsupported = 0`），**0 崩溃 / 0 黑屏 / 0 缺模 / 0 显存泄漏** |
| 外部光影包实机验收 | 成功加载并运行外部 `#version 120` + `#include` + `composite` + `final` `.zip` 光影包（`PASSES = 2`，0 报错，世界与 HUD 渲染正常） |

---

## 项目结构

```text
RustRender/
├── .cargo/config.toml            # 锁定 4 线程编译上限与 Android ARM64 NEON 配置
├── crates/
│   ├── rustrender-core/          # Rust + Ash Vulkan 内核、Greedy Mesher、16B MDI、85 符号 GL 兼容层
│   ├── rustrender-jni/           # 零拷贝 JNI 动态库 (Windows x64 / Linux x64 / Android ARM64)
│   └── rustrender-cli/           # 独立 GPU 离屏渲染验证与微基准工具
├── fabric-mod/                   # Fabric 1.21.1 模组工程（Java 21、Mixin、Sodium/Iris UI、外部光影管线）
├── neoforge-mod/                 # NeoForge 1.21.1 模组工程（Java 21、Mixin、Sodium/Iris UI、外部光影管线）
├── fabric-mod-1.21.11/           # Fabric 1.21.11 模组工程（Blaze3D 2.0 适配、官方映射、完整 UI 与光影管线）
├── neoforge-mod-1.21.11/         # NeoForge 1.21.11 模组工程（NeoForge 21.11.48、Blaze3D 2.0 适配）
├── build-windows.ps1             # Windows 本机测试 / 基准 / JNI 编译脚本
└── build-android.ps1             # Android ARM64 NDK 交叉编译脚本（PojavLauncher）
```

---

## 安装与使用

1. 前往 [GitHub Actions](https://github.com/com-in/RustRender/actions) 或本地编译获取对应版本与加载器的通用 JAR（内嵌 Windows x64 / Linux x64 / Android ARM64 原生库）：
   - **Fabric 1.21.1 / 1.21.11**：`rustrender-fabric-1.21.1-*.jar` / `rustrender-fabric-1.21.11-*.jar` 放入 `.minecraft/mods/`
   - **NeoForge 1.21.1 / 1.21.11**：`rustrender-neoforge-1.21.1-*.jar` / `rustrender-neoforge-1.21.11-*.jar` 放入 `.minecraft/mods/`
   - **Android（PojavLauncher）**：使用 Fabric 1.21.1 环境，放入 `mods/` 目录即可自动加载内嵌的 `aarch64` 原生库
2. **导入外部光影包**：进入 `选项 → 视频设置 → Iris → 光影包`，点击 **「导入光影包...」** 选择 `.zip` 文件，或直接将 `.zip` / 文件夹光影包拖入窗口（或放入 `.minecraft/shaderpacks/`），选中后点击 **Apply** 生效。
3. **可选 JVM 启动参数**：
   - `-Drustrender.enabled=true|false` — 开关 RustRender（关闭时安全回退原版）
   - `-Drustrender.greedy=true|false` — 开关 Rust 2D 贪心网格合并
   - `-Drustrender.hud=true|false` — 开关轻量性能监控叠加层

---

## 从源码构建（默认限制 4 线程，防止宿主机卡死）

```powershell
# 1. 编译原生 JNI 库（Windows / Linux，已通过 .cargo/config.toml 锁定 4 线程）
cargo build -p rustrender-jni --release -j 4
# Windows 便捷脚本（自动定位 MSVC / Windows SDK）：
.\build-windows.ps1 -Mode release-jni -Jobs 4

# 2. 交叉编译 Android ARM64 原生库（需安装 Android NDK 并设置 ANDROID_NDK_HOME）
.\build-android.ps1 -Jobs 4 -AndroidApiLevel 26

# 3. 构建 Fabric / NeoForge 1.21.1 模组 JAR（需 JDK 21）
cd fabric-mod   && gradle build --max-workers=4
cd neoforge-mod && gradle build --max-workers=4
```
