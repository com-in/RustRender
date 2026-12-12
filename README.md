# RustRender — Mobile-First Rust + Vulkan Renderer for Minecraft Java Edition (Fabric 1.21.1)

> [!WARNING]
> **声明 / Notice**：本项目为 **AI 生成的实验性项目（AI-Generated Experimental Project）**，主要用于探索 Rust + Vulkan 在 Android 移动端（Adreno / Mali / PojavLauncher）优化 Minecraft Java Edition 渲染管线的可行性与架构原型，请勿直接用于生产或重要存档环境。  
> 项目仓库：https://github.com/com-in/RustRender

**RustRender** 是一个面向 **Android ARM64（Adreno / Mali GPU）与 PojavLauncher / Zalith / FCL 类启动器** 深度优化的 Minecraft Java Edition 原生渲染后端，以 **Rust + Vulkan (`ash`)** 为核心，通过 **零拷贝 Java JNI + Fabric 1.21.1 Mixin** 接入原版游戏逻辑。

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
2. **20 字节超紧凑区块顶点 + 2D 贪心合并（Greedy Meshing）+ 平滑 AO**
   - 相比原版 Minecraft 32 字节顶点格式，单顶点体积缩减 **37.5%**；结合贪心面合并与背面/遮挡面剔除，总显存与顶点读取带宽可降低 **65%–90%**。
   - 区块坐标采用 CPU 侧 `f64` 转相机相对 `f32` Push Constant，彻底消除远坐标抖动。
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
- `crates/rustrender-core` — Vulkan 渲染内核、WGSL->SPIR-V 1.0 编译、Greedy Mesher、7 条管线
- `crates/rustrender-jni` — 面向 Fabric 1.21.1 / PojavLauncher 的零拷贝 JNI 动态库
- `crates/rustrender-cli` — 真实 GPU 离屏渲染验证与性能基准测试套件
- `fabric-mod` — 完整 Fabric 1.21.1 Gradle 模组工程（Java 21 + 7 个客户端 Mixin）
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

### 4. 构建 Fabric 1.21.1 模组 JAR（需 JDK 21）

```powershell
cd fabric-mod
gradle build --max-workers=4
```

可选 JVM 启动参数：
- `-Drustrender.enabled=true|false` — 启用或回退至原版 OpenGL
- `-Drustrender.greedy=true|false` — 开关 Rust 2D 贪心网格合并
- `-Drustrender.hud=true|false` — 开关左上角轻量 FPS / 1% Low / P99 / VRAM 监控条
