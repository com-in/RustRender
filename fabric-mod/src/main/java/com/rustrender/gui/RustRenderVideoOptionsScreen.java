package com.rustrender.gui;

import com.rustrender.RustRenderMod;
import com.rustrender.config.RustRenderConfig;
import com.rustrender.render.RustRenderBackend;
import com.rustrender.shader.ExternalShaderPipeline;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.option.VideoOptionsScreen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.option.AttackIndicator;
import net.minecraft.client.option.CloudRenderMode;
import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.GraphicsMode;
import net.minecraft.client.option.ParticlesMode;
import net.minecraft.client.render.ChunkBuilderMode;
import net.minecraft.client.util.Monitor;
import net.minecraft.client.util.VideoMode;
import net.minecraft.client.util.Window;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

/**
 * Modern Sodium 0.6+ / Reese's Sodium Options style Video Settings Screen for Fabric 1.21.1.
 */
public final class RustRenderVideoOptionsScreen extends Screen {
    public static boolean bypassNextIntercept = false;

    private static final int COL_PANEL_BG = 0xAD000000;
    private static final int COL_ROW_BG = 0xA6000000;
    private static final int COL_ROW_HOVER = 0xCC1B2028;
    private static final int COL_MINT = 0xFF94E4D3;
    private static final int COL_AMBER = 0xFFF5C26B;
    private static final int COL_IRIS = 0xFFE07BFF;
    private static final int COL_TEXT = 0xFFF2F5FA;
    private static final int COL_TEXT_DIM = 0xFF8C94A0;
    private static final int COL_BORDER_DIM = 0x885C6470;
    private static final int COL_SCROLL_THUMB = 0xCCCDD5E0;

    private enum Page {
        GENERAL("General", "RustRender", COL_MINT, false),
        QUALITY("Quality", "RustRender", COL_MINT, false),
        PERFORMANCE("Performance", "RustRender", COL_MINT, false),
        ADVANCED("Advanced", "RustRender", COL_MINT, false),
        EXTRA_ANIMATIONS("Animations", "Sodium Extra", COL_AMBER, false),
        EXTRA_PARTICLES("Particles", "Sodium Extra", COL_AMBER, false),
        EXTRA_DETAILS("Details", "Sodium Extra", COL_AMBER, false),
        EXTRA_RENDER("Render", "Sodium Extra", COL_AMBER, false),
        EXTRA_MISC("Extra", "Sodium Extra", COL_AMBER, false),
        IRIS_PACKS("光影包", "Iris", COL_IRIS, true),
        IRIS_SETTINGS("Settings", "Iris", COL_IRIS, false);

        final String label;
        final String group;
        final int accent;
        final boolean opensShaderScreen;

        Page(String label, String group, int accent, boolean opensShaderScreen) {
            this.label = label;
            this.group = group;
            this.accent = accent;
            this.opensShaderScreen = opensShaderScreen;
        }
    }

    private enum Impact {
        NONE("无", 0xFF94A3B8),
        LOW("低", 0xFF4ADE80),
        MEDIUM("中", 0xFFFACC15),
        HIGH("高", 0xFFFB923C),
        VARIES("视情况而定", 0xFF38BDF8);

        final String label;
        final int color;
        Impact(String label, int color) { this.label = label; this.color = color; }
    }

    private enum ControlKind { CHECKBOX, SLIDER, CYCLE, LINK }

    private static final class OptionItem {
        final Page page;
        final int groupIdx;
        final String title, searchKeywords, description;
        final Impact impact;
        final ControlKind kind;
        final BooleanSupplier enabledSupplier;

        BooleanSupplier boolGet;
        Consumer<Boolean> boolSet;
        IntSupplier intGet;
        IntConsumer intSet;
        int minVal, maxVal, stepVal;
        Supplier<String> valueText;
        Runnable onLeftClick, onRightClick;

        int lastX, lastY, lastW, lastH;
        boolean visibleInViewport;

        private OptionItem(Page page, int groupIdx, String title, String kw,
                           String desc, Impact impact, ControlKind kind, BooleanSupplier enabled) {
            this.page = page;
            this.groupIdx = groupIdx;
            this.title = title;
            this.searchKeywords = (title + " " + kw + " " + page.label + " " + page.group).toLowerCase(Locale.ROOT);
            this.description = desc;
            this.impact = impact;
            this.kind = kind;
            this.enabledSupplier = enabled != null ? enabled : () -> true;
        }

        static OptionItem checkbox(Page page, int group, String title, String kw, String desc, Impact impact,
                                   BooleanSupplier get, Consumer<Boolean> set) {
            OptionItem o = new OptionItem(page, group, title, kw, desc, impact, ControlKind.CHECKBOX, null);
            o.boolGet = get; o.boolSet = set;
            return o;
        }

        static OptionItem slider(Page page, int group, String title, String kw, String desc, Impact impact,
                                 int min, int max, int step, IntSupplier get, IntConsumer set,
                                 Supplier<String> fmt, BooleanSupplier enabled) {
            OptionItem o = new OptionItem(page, group, title, kw, desc, impact, ControlKind.SLIDER, enabled);
            o.minVal = min; o.maxVal = max; o.stepVal = Math.max(1, step);
            o.intGet = get; o.intSet = set; o.valueText = fmt;
            return o;
        }

        static OptionItem cycle(Page page, int group, String title, String kw, String desc, Impact impact,
                                Supplier<String> fmt, Runnable next, Runnable prev, BooleanSupplier enabled) {
            OptionItem o = new OptionItem(page, group, title, kw, desc, impact, ControlKind.CYCLE, enabled);
            o.valueText = fmt; o.onLeftClick = next; o.onRightClick = prev != null ? prev : next;
            return o;
        }

        static OptionItem link(Page page, int group, String title, String kw, String desc, Impact impact,
                               Supplier<String> linkText, Runnable onOpen) {
            OptionItem o = new OptionItem(page, group, title, kw, desc, impact, ControlKind.LINK, null);
            o.valueText = linkText; o.onLeftClick = onOpen; o.onRightClick = onOpen;
            return o;
        }
    }

    private record SidebarEntry(boolean isHeader, String groupName, String label, int accent, Page page,
                                int x, int y, int w, int h) {}

    private record FlatButton(int x, int y, int w, int h, String label, boolean enabled, boolean accent, Runnable onClick) {
        boolean hit(double mx, double my) {
            return enabled && mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private final Screen parent;
    private final GameOptions gameOptions;
    private Page activePage = Page.GENERAL;
    private TextFieldWidget searchBox;
    private String searchQuery = "";

    private RustRenderConfig draft;
    private int draftRenderDistance, draftSimDistance, draftGammaPct, draftGuiScale;
    private boolean draftVsync, draftBobView, draftAutosaveIndicator, draftAmbientOcclusion, draftEntityShadows;
    private int draftMaxFps, draftFov, draftBiomeBlend, draftEntityDistPct, draftMipmap;
    private AttackIndicator draftAttackIndicator;
    private GraphicsMode draftGraphics;
    private CloudRenderMode draftClouds;
    private ParticlesMode draftParticles;
    private ChunkBuilderMode draftChunkBuilderMode;
    private final List<VideoMode> videoModes = new ArrayList<>();

    private final List<OptionItem> allOptions = new ArrayList<>();
    private final List<OptionItem> visibleOptions = new ArrayList<>();
    private final List<SidebarEntry> sidebarEntries = new ArrayList<>();
    private final List<FlatButton> footerButtons = new ArrayList<>();

    private double sidebarScroll = 0.0, contentScroll = 0.0;
    private int sidebarContentH = 0, rightContentH = 0;
    private OptionItem draggingSlider = null, hoveredOption = null;
    private boolean dirty = false;

    public RustRenderVideoOptionsScreen(Screen parent, GameOptions gameOptions) {
        super(Text.literal("RustRender 视频设置"));
        this.parent = parent;
        this.gameOptions = gameOptions;
        loadMonitorModes();
        resetDraftFromCurrent();
        registerAllOptions();
    }

    private void loadMonitorModes() {
        videoModes.clear();
        try {
            Window win = MinecraftClient.getInstance().getWindow();
            Monitor mon = win.getMonitor();
            if (mon != null) {
                for (int i = 0; i < mon.getVideoModeCount(); i++) videoModes.add(mon.getVideoMode(i));
            }
        } catch (Throwable ignored) {}
    }

    private void resetDraftFromCurrent() {
        this.draft = RustRenderMod.config().copy();
        this.draftRenderDistance = gameOptions.getViewDistance().getValue();
        this.draftSimDistance = gameOptions.getSimulationDistance().getValue();
        this.draftGammaPct = (int) Math.round(gameOptions.getGamma().getValue() * 100.0);
        this.draftGuiScale = gameOptions.getGuiScale().getValue();
        this.draftVsync = gameOptions.getEnableVsync().getValue();
        this.draftMaxFps = gameOptions.getMaxFps().getValue();
        this.draftFov = gameOptions.getFov().getValue();
        this.draftBobView = gameOptions.getBobView().getValue();
        this.draftAttackIndicator = gameOptions.getAttackIndicator().getValue();
        this.draftAutosaveIndicator = gameOptions.getShowAutosaveIndicator().getValue();
        this.draftGraphics = gameOptions.getGraphicsMode().getValue();
        this.draftClouds = gameOptions.getCloudRenderMode().getValue();
        this.draftParticles = gameOptions.getParticles().getValue();
        this.draftAmbientOcclusion = gameOptions.getAo().getValue();
        this.draftBiomeBlend = gameOptions.getBiomeBlendRadius().getValue();
        this.draftEntityDistPct = (int) Math.round(gameOptions.getEntityDistanceScaling().getValue() * 100.0);
        this.draftEntityShadows = gameOptions.getEntityShadows().getValue();
        this.draftMipmap = gameOptions.getMipmapLevels().getValue();
        this.draftChunkBuilderMode = gameOptions.getChunkBuilderMode().getValue();
        if (gameOptions.getFullscreen().getValue() && this.draft.fullscreenMode == 0) this.draft.fullscreenMode = 1;
        this.dirty = false;
    }

    private void markDirty() { this.dirty = true; }

    private void registerAllOptions() {
        allOptions.clear();

        // ==================== SODIUM: GENERAL ====================
        allOptions.add(OptionItem.slider(Page.GENERAL, 0, "渲染距离", "render distance view chunks",
                "控制可见区块加载与渲染半径。值越高视野越远，但显存与负载也会增加。", Impact.HIGH,
                2, 32, 1, () -> draftRenderDistance, v -> { draftRenderDistance = v; markDirty(); },
                () -> draftRenderDistance + "个区块", null));

        allOptions.add(OptionItem.slider(Page.GENERAL, 0, "模拟距离", "simulation distance tick ai",
                "控制实体 AI、红石与作物刻更新半径。降低可减轻 CPU 负担。", Impact.HIGH,
                5, 32, 1, () -> draftSimDistance, v -> { draftSimDistance = v; markDirty(); },
                () -> draftSimDistance + "个区块", null));

        allOptions.add(OptionItem.slider(Page.GENERAL, 0, "亮度", "brightness gamma",
                "调整游戏整体画面亮度（Gamma 值）。", Impact.NONE,
                0, 100, 5, () -> draftGammaPct, v -> { draftGammaPct = v; markDirty(); },
                () -> draftGammaPct == 0 ? "昏暗" : (draftGammaPct == 50 ? "默认" : (draftGammaPct == 100 ? "明亮" : draftGammaPct + "%")), null));

        allOptions.add(OptionItem.slider(Page.GENERAL, 1, "界面尺寸", "gui scale ui size",
                "控制菜单与 HUD 界面的缩放倍率（0 为自动）。", Impact.NONE,
                0, 4, 1, () -> draftGuiScale, v -> { draftGuiScale = v; markDirty(); },
                () -> draftGuiScale == 0 ? "自动" : draftGuiScale + "x", null));

        allOptions.add(OptionItem.cycle(Page.GENERAL, 1, "Fullscreen Mode", "fullscreen borderless window 全屏模式",
                "切换窗口模式、独占全屏或无边框全屏。", Impact.LOW,
                () -> switch (draft.fullscreenMode) { case 1 -> "Fullscreen"; case 2 -> "Borderless"; default -> "Off"; },
                () -> { draft.fullscreenMode = (draft.fullscreenMode + 1) % 3; markDirty(); },
                () -> { draft.fullscreenMode = (draft.fullscreenMode + 2) % 3; markDirty(); }, null));

        allOptions.add(OptionItem.slider(Page.GENERAL, 1, "全屏分辨率", "fullscreen resolution monitor mode",
                "在全屏模式下选择显示器分辨率与刷新率（窗口模式不可用）。", Impact.MEDIUM,
                -1, Math.max(-1, videoModes.size() - 1), 1,
                () -> draft.fullscreenResolutionIdx, v -> { draft.fullscreenResolutionIdx = v; markDirty(); },
                () -> {
                    if (draft.fullscreenResolutionIdx < 0 || draft.fullscreenResolutionIdx >= videoModes.size()) return "当前默认";
                    VideoMode vm = videoModes.get(draft.fullscreenResolutionIdx);
                    return vm.getWidth() + "x" + vm.getHeight() + " @" + vm.getRefreshRate() + "Hz";
                }, () -> draft.fullscreenMode == 1 && !videoModes.isEmpty()));

        allOptions.add(OptionItem.checkbox(Page.GENERAL, 1, "垂直同步", "vsync vertical sync",
                "使帧率与显示器刷新率同步以消除撕裂；PC 追求极限 FPS 建议关闭。", Impact.VARIES,
                () -> draftVsync, v -> { draftVsync = v; markDirty(); }));

        allOptions.add(OptionItem.slider(Page.GENERAL, 1, "最大帧率", "max fps framerate limit",
                "限制渲染帧率上限（拉满至 260 即无限制）。", Impact.VARIES,
                10, 260, 10, () -> draftMaxFps, v -> { draftMaxFps = v; markDirty(); },
                () -> draftMaxFps >= 260 ? "无限制" : draftMaxFps + " fps", null));

        allOptions.add(OptionItem.slider(Page.GENERAL, 2, "视野 (FOV)", "fov field of view",
                "调整游戏摄像机的水平视场角度。", Impact.LOW,
                30, 110, 1, () -> draftFov, v -> { draftFov = v; markDirty(); },
                () -> draftFov == 70 ? "正常 (70)" : (draftFov == 110 ? "广角 (110)" : String.valueOf(draftFov)), null));

        allOptions.add(OptionItem.checkbox(Page.GENERAL, 2, "视角摇晃", "view bobbing",
                "行走时启用或关闭第一人称视角上下晃动。", Impact.NONE,
                () -> draftBobView, v -> { draftBobView = v; markDirty(); }));

        allOptions.add(OptionItem.cycle(Page.GENERAL, 2, "攻击指示器", "attack indicator crosshair hotbar",
                "选择武器攻击冷却指示器的显示位置。", Impact.NONE,
                () -> switch (draftAttackIndicator) { case OFF -> "关闭"; case CROSSHAIR -> "十字准星"; case HOTBAR -> "快捷栏"; },
                () -> { var a = AttackIndicator.values(); draftAttackIndicator = a[(draftAttackIndicator.ordinal() + 1) % a.length]; markDirty(); },
                () -> { var a = AttackIndicator.values(); draftAttackIndicator = a[(draftAttackIndicator.ordinal() + a.length - 1) % a.length]; markDirty(); }, null));

        allOptions.add(OptionItem.checkbox(Page.GENERAL, 2, "自动保存指示器", "autosave indicator",
                "世界自动保存时在屏幕右下角显示提示图标。", Impact.NONE,
                () -> draftAutosaveIndicator, v -> { draftAutosaveIndicator = v; markDirty(); }));

        // ==================== SODIUM: QUALITY ====================
        allOptions.add(OptionItem.cycle(Page.QUALITY, 0, "图像品质", "graphics quality fast fancy fabulous",
                "全局切换流畅 / 高品质 / 极佳画质预设。", Impact.HIGH,
                () -> switch (draftGraphics) { case FAST -> "流畅"; case FANCY -> "高品质"; case FABULOUS -> "极佳"; },
                () -> { var a = GraphicsMode.values(); draftGraphics = a[(draftGraphics.ordinal() + 1) % a.length]; markDirty(); },
                () -> { var a = GraphicsMode.values(); draftGraphics = a[(draftGraphics.ordinal() + a.length - 1) % a.length]; markDirty(); }, null));

        allOptions.add(OptionItem.checkbox(Page.QUALITY, 0, "改进透明显示", "improved transparency fabulous translucent",
                "使用高精度半透明排序避免水体、玻璃与云层混合伪影。", Impact.MEDIUM,
                () -> draft.improvedTransparency, v -> { draft.improvedTransparency = v; markDirty(); }));

        allOptions.add(OptionItem.cycle(Page.QUALITY, 1, "云", "clouds status",
                "控制云层渲染模式（关闭 / 流畅 / 高品质）。", Impact.LOW,
                () -> switch (draftClouds) { case OFF -> "关闭"; case FAST -> "流畅"; case FANCY -> "高品质"; },
                () -> { var a = CloudRenderMode.values(); draftClouds = a[(draftClouds.ordinal() + 1) % a.length]; markDirty(); },
                () -> { var a = CloudRenderMode.values(); draftClouds = a[(draftClouds.ordinal() + a.length - 1) % a.length]; markDirty(); }, null));

        allOptions.add(OptionItem.slider(Page.QUALITY, 1, "云层距离", "cloud distance range",
                "控制天空中可见云层的渲染距离半径（区块）。", Impact.LOW,
                2, 128, 2, () -> draft.cloudDistance, v -> { draft.cloudDistance = v; markDirty(); },
                () -> draft.cloudDistance + "个区块", () -> draftClouds != CloudRenderMode.OFF));

        allOptions.add(OptionItem.cycle(Page.QUALITY, 1, "天气品质", "weather quality rain snow",
                "控制雨雪天气粒子的渲染品质。", Impact.LOW,
                () -> switch (draft.weatherQuality) { case 1 -> "流畅"; case 2 -> "高品质"; default -> "默认"; },
                () -> { draft.weatherQuality = (draft.weatherQuality + 1) % 3; markDirty(); },
                () -> { draft.weatherQuality = (draft.weatherQuality + 2) % 3; markDirty(); }, null));

        allOptions.add(OptionItem.slider(Page.QUALITY, 1, "天气效果半径", "weather radius rain snow",
                "控制玩家周围雨雪效果的渲染半径。", Impact.LOW,
                3, 10, 1, () -> draft.weatherRadius, v -> { draft.weatherRadius = v; markDirty(); },
                () -> String.valueOf(draft.weatherRadius), null));

        allOptions.add(OptionItem.checkbox(Page.QUALITY, 1, "可透视树叶", "fancy leaves transparent foliage",
                "开启后树叶呈现半透空镂空效果；关闭后变为不透明方块。", Impact.MEDIUM,
                () -> draft.fancyLeaves, v -> { draft.fancyLeaves = v; markDirty(); }));

        allOptions.add(OptionItem.cycle(Page.QUALITY, 1, "粒子效果", "particles all decreased minimal",
                "控制原版粒子生成频率。", Impact.MEDIUM,
                () -> switch (draftParticles) { case ALL -> "全部"; case DECREASED -> "少量"; case MINIMAL -> "最少"; },
                () -> { var a = ParticlesMode.values(); draftParticles = a[(draftParticles.ordinal() + 1) % a.length]; markDirty(); },
                () -> { var a = ParticlesMode.values(); draftParticles = a[(draftParticles.ordinal() + a.length - 1) % a.length]; markDirty(); }, null));

        allOptions.add(OptionItem.checkbox(Page.QUALITY, 1, "平滑光照", "smooth lighting ambient occlusion",
                "启用方块角落与表面的环境光遮蔽平滑过渡。", Impact.LOW,
                () -> draftAmbientOcclusion, v -> { draftAmbientOcclusion = v; markDirty(); }));

        allOptions.add(OptionItem.slider(Page.QUALITY, 1, "生物群系过渡距离", "biome blend radius",
                "控制相邻生物群系草地/树叶/水色的混合平滑范围。", Impact.LOW,
                0, 7, 1, () -> draftBiomeBlend, v -> { draftBiomeBlend = v; markDirty(); },
                () -> draftBiomeBlend == 0 ? "关闭" : (draftBiomeBlend * 2 + 1) + "x" + (draftBiomeBlend * 2 + 1) + " Blocks", null));

        allOptions.add(OptionItem.slider(Page.QUALITY, 1, "实体渲染距离", "entity distance scaling",
                "调整生物与实体的最远可见距离百分比。", Impact.MEDIUM,
                50, 500, 25, () -> draftEntityDistPct, v -> { draftEntityDistPct = v; markDirty(); },
                () -> draftEntityDistPct + "%", null));

        allOptions.add(OptionItem.checkbox(Page.QUALITY, 1, "实体阴影", "entity shadows",
                "在实体脚下渲染柔和圆形投影。", Impact.LOW,
                () -> draftEntityShadows, v -> { draftEntityShadows = v; markDirty(); }));

        allOptions.add(OptionItem.checkbox(Page.QUALITY, 1, "晕影效果", "vignette dark corners",
                "在暗处或屏幕四角渲染暗角过渡效果。", Impact.LOW,
                () -> draft.vignette, v -> { draft.vignette = v; markDirty(); }));

        allOptions.add(OptionItem.slider(Page.QUALITY, 2, "Mipmap 等级", "mipmap levels texture filtering",
                "提升远处方块纹理平滑度并减少像素闪烁。", Impact.MEDIUM,
                0, 4, 1, () -> draftMipmap, v -> { draftMipmap = v; markDirty(); },
                () -> draftMipmap == 0 ? "关闭" : draftMipmap + "x", null));

        // ==================== SODIUM: PERFORMANCE ====================
        allOptions.add(OptionItem.slider(Page.PERFORMANCE, 0, "Chunk Update Threads", "chunk builder threads 区块更新线程",
                "区块网格构建后台线程数（Default 为自动分配）。", Impact.VARIES,
                0, 8, 1, () -> draft.chunkUpdateThreads, v -> { draft.chunkUpdateThreads = v; markDirty(); },
                () -> draft.chunkUpdateThreads == 0 ? "Default" : String.valueOf(draft.chunkUpdateThreads), null));

        allOptions.add(OptionItem.cycle(Page.PERFORMANCE, 0, "Chunk Updates", "chunk defer updates 区块更新模式",
                "控制区块重新编译的调度策略（Deferred / Nearby / Threaded）。", Impact.HIGH,
                () -> switch (draftChunkBuilderMode) { case NONE -> "Deferred"; case PLAYER_AFFECTED -> "Nearby"; case NEARBY -> "Threaded"; },
                () -> { var a = ChunkBuilderMode.values(); draftChunkBuilderMode = a[(draftChunkBuilderMode.ordinal() + 1) % a.length]; markDirty(); },
                () -> { var a = ChunkBuilderMode.values(); draftChunkBuilderMode = a[(draftChunkBuilderMode.ordinal() + a.length - 1) % a.length]; markDirty(); }, null));

        allOptions.add(OptionItem.checkbox(Page.PERFORMANCE, 1, "Use Block Face Culling", "block face culling 方块面剔除",
                "剔除背向摄像机或被完全遮挡的方块面。", Impact.MEDIUM,
                () -> draft.useBlockFaceCulling, v -> { draft.useBlockFaceCulling = v; markDirty(); }));

        allOptions.add(OptionItem.checkbox(Page.PERFORMANCE, 1, "Use Fog Occlusion", "fog occlusion culling 迷雾遮挡",
                "跳过隐藏在迷雾之后的远景区块绘制。", Impact.MEDIUM,
                () -> draft.useFogOcclusion, v -> { draft.useFogOcclusion = v; markDirty(); }));

        allOptions.add(OptionItem.checkbox(Page.PERFORMANCE, 1, "Use Entity Culling", "entity culling 实体剔除",
                "跳过位于不可见区块或洞穴遮挡背后的实体与方块实体。", Impact.HIGH,
                () -> draft.useEntityCulling, v -> { draft.useEntityCulling = v; markDirty(); }));

        allOptions.add(OptionItem.checkbox(Page.PERFORMANCE, 1, "Animate Only Visible Textures", "animate visible textures 仅动画可见纹理",
                "仅更新当前可见的动态方块纹理以节省显存带宽。", Impact.MEDIUM,
                () -> draft.animateOnlyVisibleTextures, v -> { draft.animateOnlyVisibleTextures = v; markDirty(); }));

        allOptions.add(OptionItem.checkbox(Page.PERFORMANCE, 1, "Use No Error Context", "no error context gl 无错误上下文",
                "启用驱动无错误快速路径降低驱动校验开销。", Impact.LOW,
                () -> draft.useNoErrorContext, v -> { draft.useNoErrorContext = v; markDirty(); }));

        allOptions.add(OptionItem.cycle(Page.PERFORMANCE, 1, "降低帧率", "reduce fps idle minimized afk",
                "当窗口最小化或长时间无操作时自动降低帧率省电控温。", Impact.LOW,
                () -> switch (draft.reduceFpsWhen) { case 0 -> "关闭"; case 1 -> "最小化时"; default -> "无操作时"; },
                () -> { draft.reduceFpsWhen = (draft.reduceFpsWhen + 1) % 3; markDirty(); },
                () -> { draft.reduceFpsWhen = (draft.reduceFpsWhen + 2) % 3; markDirty(); }, null));

        allOptions.add(OptionItem.cycle(Page.PERFORMANCE, 2, "Block Transparency Limits", "transparency sort limits 半透明限制",
                "限制半透明面排序预算防止大量玻璃/水体掉帧。", Impact.LOW,
                () -> switch (draft.blockTransparencyLimits) { case 1 -> "Strict"; case 2 -> "Unlimited"; default -> "Safe"; },
                () -> { draft.blockTransparencyLimits = (draft.blockTransparencyLimits + 1) % 3; markDirty(); },
                () -> { draft.blockTransparencyLimits = (draft.blockTransparencyLimits + 2) % 3; markDirty(); }, null));

        allOptions.add(OptionItem.checkbox(Page.PERFORMANCE, 2, "Rust 2D 贪心网格合并", "greedy meshing rust arena",
                "在 Rust 侧执行位掩码贪心合并与 16B 顶点压缩。", Impact.HIGH,
                () -> draft.greedyMeshing, v -> { draft.greedyMeshing = v; markDirty(); }));

        allOptions.add(OptionItem.checkbox(Page.PERFORMANCE, 2, "RustRender 原生渲染后端", "rustrender mdi vulkan engine",
                "启用 Rust 16B MDI 间接绘制与 3D 遮挡剔除。", Impact.HIGH,
                () -> draft.vulkanEnabled, v -> { draft.vulkanEnabled = v; markDirty(); }));

        // ==================== SODIUM: ADVANCED ====================
        allOptions.add(OptionItem.slider(Page.ADVANCED, 0, "CPU 渲染预读限制", "cpu render ahead limit",
                "限制 CPU 领先 GPU 的最大排队帧数。", Impact.LOW,
                0, 9, 1, () -> draft.cpuRenderAheadLimit, v -> { draft.cpuRenderAheadLimit = v; markDirty(); },
                () -> draft.cpuRenderAheadLimit + " 帧", null));

        allOptions.add(OptionItem.checkbox(Page.ADVANCED, 0, "持久化缓冲映射", "persistent mapping buffer storage",
                "使用环形缓冲区消除动态缓冲上传同步停顿。", Impact.MEDIUM,
                () -> draft.usePersistentMapping, v -> { draft.usePersistentMapping = v; markDirty(); }));

        allOptions.add(OptionItem.checkbox(Page.ADVANCED, 0, "OpenGL 兼容强制拦截层", "gl compat interception mod flywheel create",
                "通过 Rust C-ABI 接管 85 个 OpenGL 符号并同步第三方 Mod 状态。", Impact.NONE,
                () -> draft.glCompatInterception, v -> { draft.glCompatInterception = v; markDirty(); }));

        allOptions.add(OptionItem.cycle(Page.ADVANCED, 1, "Sodium / Embeddium 接管", "sodium embeddium takeover",
                "当共存钠时的渲染接管策略。", Impact.LOW,
                () -> switch (draft.sodiumTakeoverMode) { case 1 -> "强制接管"; case 2 -> "仅原版模式"; default -> "自动接管"; },
                () -> { draft.sodiumTakeoverMode = (draft.sodiumTakeoverMode + 1) % 3; markDirty(); },
                () -> { draft.sodiumTakeoverMode = (draft.sodiumTakeoverMode + 2) % 3; markDirty(); }, null));

        allOptions.add(OptionItem.cycle(Page.ADVANCED, 1, "Vulkan 呈现模式", "vulkan present mode fifo mailbox immediate",
                "控制移动端/Vulkan 交换链呈现模式。", Impact.VARIES,
                () -> switch (draft.presentMode) { case 1 -> "FIFO (省电)"; case 2 -> "MAILBOX (低延迟)"; case 3 -> "IMMEDIATE (无上限)"; default -> "自动"; },
                () -> { draft.presentMode = (draft.presentMode + 1) % 4; markDirty(); },
                () -> { draft.presentMode = (draft.presentMode + 3) % 4; markDirty(); }, null));

        allOptions.add(OptionItem.link(Page.ADVANCED, 2, "原版视频设置界面...", "vanilla video settings",
                "临时打开 Minecraft 原版视频设置屏幕。", Impact.NONE,
                () -> "Open >", () -> {
                    bypassNextIntercept = true;
                    MinecraftClient.getInstance().setScreen(new VideoOptionsScreen(this.parent, MinecraftClient.getInstance(), this.gameOptions));
                }));

        // ==================== SODIUM EXTRA: ANIMATIONS ====================
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_ANIMATIONS, 0, "全部纹理动画", "all animations sodium extra",
                "总开关：控制所有动态方块/流体纹理动画。", Impact.MEDIUM,
                () -> draft.animAll, v -> { draft.animAll = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_ANIMATIONS, 1, "水流动画", "water animation",
                "控制水流纹理动画。", Impact.LOW,
                () -> draft.animWater, v -> { draft.animWater = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_ANIMATIONS, 1, "岩浆动画", "lava animation",
                "控制岩浆纹理动画。", Impact.LOW,
                () -> draft.animLava, v -> { draft.animLava = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_ANIMATIONS, 1, "火焰动画", "fire animation",
                "控制火焰与灵魂火纹理动画。", Impact.LOW,
                () -> draft.animFire, v -> { draft.animFire = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_ANIMATIONS, 1, "传送门动画", "portal animation",
                "控制下界传送门漩涡动画。", Impact.LOW,
                () -> draft.animPortal, v -> { draft.animPortal = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_ANIMATIONS, 1, "方块动态纹理", "block animations prismarine magma sculk",
                "控制海晶石、岩浆块、幽匿等动态方块纹理。", Impact.LOW,
                () -> draft.animBlock, v -> { draft.animBlock = v; markDirty(); }));

        // ==================== SODIUM EXTRA: PARTICLES ====================
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_PARTICLES, 0, "全部粒子渲染", "all particles extra",
                "总开关：完全开启或禁用世界中所有粒子。", Impact.MEDIUM,
                () -> draft.particleAll, v -> { draft.particleAll = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_PARTICLES, 1, "雨滴飞溅粒子", "rain splash particles",
                "控制雨滴落地水花粒子。", Impact.LOW,
                () -> draft.particleRainSplash, v -> { draft.particleRainSplash = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_PARTICLES, 1, "爆炸粒子", "explosion particles",
                "控制 TNT 与爆炸烟云粒子。", Impact.MEDIUM,
                () -> draft.particleExplosion, v -> { draft.particleExplosion = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_PARTICLES, 1, "水下气泡粒子", "water bubble particles",
                "控制气泡柱与水花粒子。", Impact.LOW,
                () -> draft.particleWater, v -> { draft.particleWater = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_PARTICLES, 1, "烟雾粒子", "smoke campfire particles",
                "控制火把、熔炉与营火烟雾粒子。", Impact.LOW,
                () -> draft.particleSmoke, v -> { draft.particleSmoke = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_PARTICLES, 1, "药水效果粒子", "potion spell particles",
                "控制药水状态泡泡粒子。", Impact.LOW,
                () -> draft.particlePotion, v -> { draft.particlePotion = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_PARTICLES, 1, "传送门粒子", "portal enderman particles",
                "控制传送门与末影人粒子。", Impact.LOW,
                () -> draft.particlePortal, v -> { draft.particlePortal = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_PARTICLES, 1, "方块破坏粒子", "block break terrain particles",
                "控制挖掘方块碎屑粒子。", Impact.LOW,
                () -> draft.particleBlockBreak, v -> { draft.particleBlockBreak = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_PARTICLES, 1, "暴击与伤害粒子", "crit damage heart particles",
                "控制攻击暴击与伤害粒子。", Impact.LOW,
                () -> draft.particleDamage, v -> { draft.particleDamage = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_PARTICLES, 1, "火焰与熔岩粒子", "flame lava particles",
                "控制火焰与熔岩火星粒子。", Impact.LOW,
                () -> draft.particleFire, v -> { draft.particleFire = v; markDirty(); }));

        // ==================== SODIUM EXTRA: DETAILS ====================
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_DETAILS, 0, "天空渲染", "sky render details",
                "开启或关闭天空穹顶渲染。", Impact.LOW,
                () -> draft.detailSky, v -> { draft.detailSky = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_DETAILS, 0, "星星", "stars night sky",
                "在夜晚天空中渲染星星。", Impact.LOW,
                () -> draft.detailStars, v -> { draft.detailStars = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_DETAILS, 0, "太阳与月亮", "sun moon celestial",
                "渲染太阳与月相。", Impact.LOW,
                () -> draft.detailSunMoon, v -> { draft.detailSunMoon = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_DETAILS, 0, "雨雪天气渲染", "rain snow weather render",
                "控制雨雪幕布是否渲染。", Impact.MEDIUM,
                () -> draft.detailRainSnow, v -> { draft.detailRainSnow = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_DETAILS, 1, "生物群系颜色", "biome colors",
                "按群系为草地/树叶/水体着色。", Impact.LOW,
                () -> draft.detailBiomeColors, v -> { draft.detailBiomeColors = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_DETAILS, 1, "天空颜色渐变", "sky colors",
                "按群系与时间计算天空渐变色。", Impact.LOW,
                () -> draft.detailSkyColors, v -> { draft.detailSkyColors = v; markDirty(); }));
        allOptions.add(OptionItem.slider(
                Page.EXTRA_DETAILS, 2, "云层高度", "cloud height y level",
                "自定义主世界云层海拔高度。", Impact.NONE,
                64, 384, 4, () -> draft.cloudHeight, v -> { draft.cloudHeight = v; markDirty(); },
                () -> "Y=" + draft.cloudHeight, null));

        // ==================== SODIUM EXTRA: RENDER ====================
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_RENDER, 0, "全局迷雾", "fog render global",
                "开启或关闭地形与环境迷雾。", Impact.LOW,
                () -> draft.renderFog, v -> { draft.renderFog = v; markDirty(); }));
        allOptions.add(OptionItem.slider(
                Page.EXTRA_RENDER, 0, "迷雾距离倍率", "fog distance multiplier",
                "缩放地形迷雾起始与终止距离百分比。", Impact.NONE,
                50, 300, 10, () -> draft.fogDistanceMultiplier,
                v -> { draft.fogDistanceMultiplier = v; markDirty(); },
                () -> draft.fogDistanceMultiplier + "%", () -> draft.renderFog));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_RENDER, 0, "水下迷雾", "underwater fog",
                "潜入水中时渲染水下迷雾。", Impact.NONE,
                () -> draft.renderUnderwaterFog, v -> { draft.renderUnderwaterFog = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_RENDER, 0, "岩浆迷雾", "lava fog",
                "浸入岩浆时渲染岩浆迷雾。", Impact.NONE,
                () -> draft.renderLavaFog, v -> { draft.renderLavaFog = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_RENDER, 1, "实体渲染", "render entities",
                "控制普通生物与实体渲染。", Impact.HIGH,
                () -> draft.renderEntities, v -> { draft.renderEntities = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_RENDER, 1, "方块实体渲染", "render block entities",
                "控制箱子、告示牌与方块实体渲染。", Impact.HIGH,
                () -> draft.renderBlockEntities, v -> { draft.renderBlockEntities = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_RENDER, 1, "物品展示框", "item frames render",
                "在大型仓库关闭可提升帧率。", Impact.MEDIUM,
                () -> draft.renderItemFrames, v -> { draft.renderItemFrames = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_RENDER, 1, "盔甲架", "armor stands render",
                "控制盔甲架渲染。", Impact.LOW,
                () -> draft.renderArmorStands, v -> { draft.renderArmorStands = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_RENDER, 1, "画作", "paintings render",
                "控制挂墙画作渲染。", Impact.LOW,
                () -> draft.renderPaintings, v -> { draft.renderPaintings = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_RENDER, 2, "信标光束", "beacon beams render",
                "控制信标光柱渲染。", Impact.LOW,
                () -> draft.renderBeaconBeams, v -> { draft.renderBeaconBeams = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_RENDER, 2, "活塞运动动画", "piston moving render",
                "控制伸缩中活塞的渲染。", Impact.LOW,
                () -> draft.renderPistons, v -> { draft.renderPistons = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_RENDER, 2, "世界边界", "world border render",
                "控制世界边界光墙渲染。", Impact.LOW,
                () -> draft.renderWorldBorder, v -> { draft.renderWorldBorder = v; markDirty(); }));

        // ==================== SODIUM EXTRA: EXTRA ====================
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_MISC, 0, "显示 FPS 与性能叠加层", "show fps hud overlay",
                "在屏幕角落轻量显示 FPS 与引擎统计。", Impact.NONE,
                () -> draft.showHudOverlay, v -> { draft.showHudOverlay = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_MISC, 0, "显示玩家坐标", "show coordinates xyz",
                "在叠加层中同步显示 XYZ 坐标。", Impact.NONE,
                () -> draft.showCoords, v -> { draft.showCoords = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_MISC, 0, "显示扩展性能数据", "extended fps sec culled arena",
                "显示区块数、剔除率与 Arena 显存。", Impact.NONE,
                () -> draft.showExtendedFps, v -> { draft.showExtendedFps = v; markDirty(); }));
        allOptions.add(OptionItem.cycle(
                Page.EXTRA_MISC, 0, "叠加层位置", "overlay corner",
                "选择叠加层停靠角落。", Impact.NONE,
                () -> switch (draft.overlayCorner) {
                    case 1 -> "右上角";
                    case 2 -> "左下角";
                    case 3 -> "右下角";
                    default -> "左上角";
                },
                () -> { draft.overlayCorner = (draft.overlayCorner + 1) % 4; markDirty(); },
                () -> { draft.overlayCorner = (draft.overlayCorner + 3) % 4; markDirty(); }, null));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_MISC, 0, "叠加层半透明背景", "hud text background",
                "为叠加层绘制半透明底条。", Impact.NONE,
                () -> draft.hudTextBackground, v -> { draft.hudTextBackground = v; markDirty(); }));
        allOptions.add(OptionItem.slider(
                Page.EXTRA_MISC, 1, "无操作降帧延迟", "idle afk delay seconds",
                "静置多少秒后触发节能降帧。", Impact.NONE,
                10, 300, 10, () -> draft.idleFpsDelaySec,
                v -> { draft.idleFpsDelaySec = v; markDirty(); },
                () -> draft.idleFpsDelaySec + " 秒", null));
        allOptions.add(OptionItem.slider(
                Page.EXTRA_MISC, 1, "失焦/节能帧率上限", "unfocused fps limit",
                "窗口失焦时的帧率上限。", Impact.NONE,
                5, 60, 5, () -> draft.unfocusedFpsLimit,
                v -> { draft.unfocusedFpsLimit = v; markDirty(); },
                () -> draft.unfocusedFpsLimit + " fps", null));
        allOptions.add(OptionItem.checkbox(
                Page.EXTRA_MISC, 2, "显示游戏吐司通知", "show toasts",
                "允许显示进度与配方弹窗通知。", Impact.NONE,
                () -> draft.showToasts, v -> { draft.showToasts = v; markDirty(); }));

        // ==================== IRIS: SHADER SETTINGS ====================
        allOptions.add(OptionItem.link(
                Page.IRIS_SETTINGS, 0, "光影包列表...", "shader packs list import zip iris",
                "打开外部光影包管理器：导入 .zip / 文件夹光影包并配置光影参数。", Impact.VARIES,
                () -> "Open >", () -> MinecraftClient.getInstance().setScreen(new RustRenderShaderPackScreen(this))));
        allOptions.add(OptionItem.checkbox(
                Page.IRIS_SETTINGS, 0, "启用外部光影包", "enable shaders toggle iris",
                "开启或关闭当前选中的外部光影包（不内置伪光影）。", Impact.HIGH,
                () -> draft.shadersEnabled, v -> { draft.shadersEnabled = v; markDirty(); }));
        allOptions.add(OptionItem.cycle(
                Page.IRIS_SETTINGS, 1, "Color Space", "color space srgb dci p3 rec2020 adobe rgb 色彩空间",
                "选择光影最终输出色彩空间（sRGB / DCI_P3 / Display_P3 / REC2020 / Adobe_RGB）。", Impact.NONE,
                () -> RustRenderConfig.colorSpaceName(draft.colorSpace),
                () -> { draft.colorSpace = (draft.colorSpace + 1) % 5; markDirty(); },
                () -> { draft.colorSpace = (draft.colorSpace + 4) % 5; markDirty(); }, null));
        allOptions.add(OptionItem.slider(
                Page.IRIS_SETTINGS, 1, "最大阴影距离", "max shadow distance chunks iris",
                "限制外部光影包阴影贴图覆盖的最大区块半径。", Impact.HIGH,
                2, 32, 1, () -> draft.maxShadowDistance,
                v -> { draft.maxShadowDistance = v; markDirty(); },
                () -> draft.maxShadowDistance + "个区块", null));
        allOptions.add(OptionItem.cycle(
                Page.IRIS_SETTINGS, 2, "阴影贴图分辨率", "shadow map resolution",
                "为外部光影包提供默认阴影分辨率提示。", Impact.HIGH,
                () -> draft.shadowResolution + "x" + draft.shadowResolution,
                () -> {
                    int[] arr = {512, 1024, 2048, 4096};
                    int next = arr[0];
                    for (int a : arr) {
                        if (a > draft.shadowResolution) {
                            next = a;
                            break;
                        }
                    }
                    draft.shadowResolution = next;
                    markDirty();
                },
                () -> {
                    int[] arr = {512, 1024, 2048, 4096};
                    int prev = arr[arr.length - 1];
                    for (int i = arr.length - 1; i >= 0; i--) {
                        if (arr[i] < draft.shadowResolution) {
                            prev = arr[i];
                            break;
                        }
                    }
                    draft.shadowResolution = prev;
                    markDirty();
                }, null));
        allOptions.add(OptionItem.checkbox(
                Page.IRIS_SETTINGS, 2, "光影实体阴影", "shader entity shadows",
                "在外部光影阴影通道中包含实体投影。", Impact.MEDIUM,
                () -> draft.shaderEntityShadows, v -> { draft.shaderEntityShadows = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.IRIS_SETTINGS, 2, "光影方块实体阴影", "shader block entity shadows",
                "在外部光影阴影通道中包含方块实体投影。", Impact.MEDIUM,
                () -> draft.shaderBlockEntityShadows, v -> { draft.shaderBlockEntityShadows = v; markDirty(); }));
        allOptions.add(OptionItem.checkbox(
                Page.IRIS_SETTINGS, 2, "阴影通道背面剔除", "shadow backface culling",
                "在阴影渲染中启用背面剔除减少开销。", Impact.LOW,
                () -> draft.shadowBackfaceCulling, v -> { draft.shadowBackfaceCulling = v; markDirty(); }));
    }

    @Override
    protected void init() {
        clearChildren();
        int searchX = 12, searchY = 10, searchW = this.width - 24, searchH = 22;
        String prevSearch = this.searchBox != null ? this.searchBox.getText() : this.searchQuery;
        this.searchBox = new TextFieldWidget(this.textRenderer, searchX + 6, searchY + 6, searchW - 12, searchH - 8, Text.literal("搜索选项"));
        this.searchBox.setDrawsBackground(false);
        this.searchBox.setMaxLength(64);
        this.searchBox.setText(prevSearch);
        this.searchBox.setPlaceholder(Text.literal("搜索选项......").withColor(0xFF6B7280));
        this.searchBox.setChangedListener(text -> {
            this.searchQuery = text != null ? text.trim() : "";
            this.contentScroll = 0.0;
            rebuildVisibleOptions();
        });
        addSelectableChild(this.searchBox);
        rebuildVisibleOptions();
    }

    private void rebuildVisibleOptions() {
        visibleOptions.clear();
        String q = searchQuery.toLowerCase(Locale.ROOT);
        for (OptionItem opt : allOptions) {
            if (!q.isEmpty()) {
                if (opt.searchKeywords.contains(q) || opt.description.toLowerCase(Locale.ROOT).contains(q)) {
                    visibleOptions.add(opt);
                }
            } else if (opt.page == activePage) {
                visibleOptions.add(opt);
            }
        }
    }

    private void rebuildFooterButtons() {
        footerButtons.clear();
        int bottomY = this.height - 28;
        int right = this.width - 12;

        footerButtons.add(new FlatButton(right - 78, bottomY, 78, 20, "完成", true, false, () -> {
            if (dirty) applyChanges();
            MinecraftClient.getInstance().setScreen(this.parent);
        }));
        footerButtons.add(new FlatButton(right - 162, bottomY, 78, 20, "Apply", dirty, dirty, this::applyChanges));
        if (dirty) {
            footerButtons.add(new FlatButton(right - 236, bottomY, 68, 20, "撤销", true, false, () -> {
                resetDraftFromCurrent();
                rebuildVisibleOptions();
            }));
        }
    }

    private void applyChanges() {
        boolean needRebuild = (draftRenderDistance != gameOptions.getViewDistance().getValue())
                || (draftBiomeBlend != gameOptions.getBiomeBlendRadius().getValue())
                || (draftAmbientOcclusion != gameOptions.getAo().getValue())
                || (draftGraphics != gameOptions.getGraphicsMode().getValue())
                || (draft.fancyLeaves != RustRenderMod.config().fancyLeaves)
                || (draft.greedyMeshing != RustRenderMod.config().greedyMeshing)
                || (draft.useBlockFaceCulling != RustRenderMod.config().useBlockFaceCulling);

        gameOptions.getViewDistance().setValue(draftRenderDistance);
        gameOptions.getSimulationDistance().setValue(draftSimDistance);
        gameOptions.getGamma().setValue(draftGammaPct / 100.0);
        gameOptions.getGuiScale().setValue(draftGuiScale);
        gameOptions.getEnableVsync().setValue(draftVsync);
        gameOptions.getMaxFps().setValue(draftMaxFps);
        gameOptions.getFov().setValue(draftFov);
        gameOptions.getBobView().setValue(draftBobView);
        gameOptions.getAttackIndicator().setValue(draftAttackIndicator);
        gameOptions.getShowAutosaveIndicator().setValue(draftAutosaveIndicator);
        gameOptions.getGraphicsMode().setValue(draftGraphics);
        gameOptions.getCloudRenderMode().setValue(draftClouds);
        gameOptions.getParticles().setValue(draftParticles);
        gameOptions.getAo().setValue(draftAmbientOcclusion);
        gameOptions.getBiomeBlendRadius().setValue(draftBiomeBlend);
        gameOptions.getEntityDistanceScaling().setValue(draftEntityDistPct / 100.0);
        gameOptions.getEntityShadows().setValue(draftEntityShadows);
        gameOptions.getMipmapLevels().setValue(draftMipmap);
        gameOptions.getChunkBuilderMode().setValue(draftChunkBuilderMode);

        MinecraftClient mc = MinecraftClient.getInstance();
        Window win = mc.getWindow();
        boolean wantFs = draft.fullscreenMode != 0;
        if (wantFs && draft.fullscreenMode == 1
                && draft.fullscreenResolutionIdx >= 0 && draft.fullscreenResolutionIdx < videoModes.size()) {
            win.setFullscreenVideoMode(Optional.of(videoModes.get(draft.fullscreenResolutionIdx)));
            win.applyFullscreenVideoMode();
        }
        if (gameOptions.getFullscreen().getValue() != wantFs) {
            gameOptions.getFullscreen().setValue(wantFs);
            if (win.isFullscreen() != wantFs) win.toggleFullscreen();
        }
        gameOptions.write();

        RustRenderConfig currentLive = RustRenderMod.config();
        draft.selectedShaderPack = currentLive.selectedShaderPack;
        draft.shaderPackOptions = new LinkedHashMap<>(currentLive.shaderPackOptions);

        RustRenderMod.updateAndSaveConfig(draft);
        RustRenderBackend.getInstance().applyConfig(draft);
        ExternalShaderPipeline.getInstance().ensureSynced(draft);

        if (needRebuild && mc.worldRenderer != null) mc.worldRenderer.reload();
        mc.onResolutionChanged();
        this.dirty = false;
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        this.renderBackground(ctx, mouseX, mouseY, delta);
        rebuildFooterButtons();

        int searchX = 12, searchY = 10, searchW = this.width - 24, searchH = 22;
        ctx.fill(searchX, searchY, searchX + searchW, searchY + searchH, 0xBB000000);
        if (this.searchBox.isFocused()) ctx.drawBorder(searchX, searchY, searchW, searchH, COL_MINT);
        this.searchBox.render(ctx, mouseX, mouseY, delta);
        if (!searchQuery.isEmpty()) {
            String badge = visibleOptions.size() + " 项匹配";
            ctx.drawText(this.textRenderer, badge, searchX + searchW - this.textRenderer.getWidth(badge) - 8, searchY + 7, COL_MINT, false);
        }

        int panelTop = 40, panelBottom = this.height - 34;
        int sideLeft = 12;
        int sideWidth = Math.min(156, Math.max(122, this.width / 4));
        int sideRight = sideLeft + sideWidth;
        int sideSbX = sideRight + 4;
        int rightLeft = sideSbX + 12;
        int rightSbX = this.width - 18;
        int rightRight = rightSbX - 4;

        renderSidebar(ctx, sideLeft, panelTop, sideRight, panelBottom, sideSbX, mouseX, mouseY);
        renderOptionsPanel(ctx, rightLeft, panelTop, rightRight, panelBottom, rightSbX, mouseX, mouseY);

        for (FlatButton b : footerButtons) {
            boolean hover = b.hit(mouseX, mouseY);
            int bg = !b.enabled ? 0x6606080B : (hover ? 0xDD1A2029 : 0xB8000000);
            ctx.fill(b.x, b.y, b.x + b.w, b.y + b.h, bg);
            if (hover || b.accent) ctx.drawBorder(b.x, b.y, b.w, b.h, b.accent ? COL_MINT : 0xCCFFFFFF);
            int tc = !b.enabled ? 0xFF6B7280 : (b.accent ? COL_MINT : COL_TEXT);
            int tw = this.textRenderer.getWidth(b.label);
            ctx.drawTextWithShadow(this.textRenderer, b.label, b.x + (b.w - tw) / 2, b.y + 6, tc);
        }

        if (hoveredOption != null && draggingSlider == null) {
            renderTooltipCard(ctx, hoveredOption, mouseX, mouseY);
        }
    }

    private void renderSidebar(DrawContext ctx, int left, int top, int right, int bottom, int sbX, int mouseX, int mouseY) {
        sidebarEntries.clear();
        int viewH = bottom - top;
        int y = top - (int) sidebarScroll;

        ctx.enableScissor(left, top, right, bottom);
        String lastGroup = "";
        for (Page p : Page.values()) {
            if (!p.group.equals(lastGroup)) {
                if (!lastGroup.isEmpty()) y += 5;
                lastGroup = p.group;
                int headerH = 22;
                ctx.fill(left, y, right, y + headerH, 0xCC000000);
                String emblem = p.accent == COL_MINT ? "●" : (p.accent == COL_AMBER ? "◆" : "◈");
                ctx.drawTextWithShadow(this.textRenderer, emblem, left + 7, y + 7, p.accent);
                ctx.drawTextWithShadow(this.textRenderer, p.group, left + 19, y + 7, p.accent);
                sidebarEntries.add(new SidebarEntry(true, p.group, p.group, p.accent, null, left, y, right - left, headerH));
                y += headerH + 1;
            }
            int rowH = 20;
            boolean selected = searchQuery.isEmpty() && p == activePage;
            boolean hover = mouseX >= left && mouseX < right && mouseY >= Math.max(top, y) && mouseY < Math.min(bottom, y + rowH);
            ctx.fill(left, y, right, y + rowH, selected ? 0xD80A0F14 : (hover ? COL_ROW_HOVER : COL_PANEL_BG));
            if (selected) {
                ctx.fill(left, y, left + 2, y + rowH, p.accent);
                ctx.drawBorder(left, y, right - left, rowH, 0xFFFFFFFF);
            }
            ctx.drawTextWithShadow(this.textRenderer, p.label, left + 12, y + 6, selected ? 0xFFFFFFFF : p.accent);
            sidebarEntries.add(new SidebarEntry(false, p.group, p.label, p.accent, p, left, y, right - left, rowH));
            y += rowH + 1;
        }
        ctx.disableScissor();

        sidebarContentH = (y + (int) sidebarScroll) - top;
        int maxScroll = Math.max(0, sidebarContentH - viewH);
        if (sidebarScroll > maxScroll) sidebarScroll = maxScroll;
        if (sidebarScroll < 0) sidebarScroll = 0;
        drawScrollbar(ctx, sbX, top, 8, viewH, sidebarScroll, sidebarContentH);
    }

    private void renderOptionsPanel(DrawContext ctx, int left, int top, int right, int bottom, int sbX, int mouseX, int mouseY) {
        int viewH = bottom - top;
        int rowH = 22;
        int y = top - (int) contentScroll;
        hoveredOption = null;

        ctx.enableScissor(left, top, right, bottom);
        if (visibleOptions.isEmpty()) {
            ctx.fill(left, top, right, top + 36, COL_ROW_BG);
            ctx.drawCenteredTextWithShadow(this.textRenderer, "未找到匹配 \"" + searchQuery + "\" 的选项", (left + right) / 2, top + 14, COL_TEXT_DIM);
        } else {
            int lastGroup = -1;
            Page lastPage = null;
            for (OptionItem opt : visibleOptions) {
                if (lastPage != null && (opt.page != lastPage || opt.groupIdx != lastGroup)) y += 6;
                lastPage = opt.page;
                lastGroup = opt.groupIdx;

                opt.lastX = left; opt.lastY = y; opt.lastW = right - left; opt.lastH = rowH;
                opt.visibleInViewport = (y + rowH > top) && (y < bottom);
                if (opt.visibleInViewport) {
                    boolean enabled = opt.enabledSupplier.getAsBoolean();
                    boolean hover = mouseX >= left && mouseX < right && mouseY >= Math.max(top, y) && mouseY < Math.min(bottom, y + rowH);
                    if (hover) hoveredOption = opt;
                    ctx.fill(left, y, right, y + rowH, hover ? COL_ROW_HOVER : COL_ROW_BG);
                    if (hover && enabled) ctx.fill(left, y, left + 2, y + rowH, opt.page.accent);

                    int titleColor = enabled ? COL_TEXT : 0xFF707884;
                    ctx.drawTextWithShadow(this.textRenderer, opt.title, left + 8, y + 7, titleColor);
                    if (!enabled) {
                        int tw = this.textRenderer.getWidth(opt.title);
                        ctx.fill(left + 8, y + 11, left + 8 + tw, y + 12, 0xCC707884);
                    }
                    renderOptionControl(ctx, opt, left, y, right - left, rowH, enabled, hover || draggingSlider == opt);
                }
                y += rowH + 1;
            }
        }
        ctx.disableScissor();

        rightContentH = (y + (int) contentScroll) - top;
        int maxScroll = Math.max(0, rightContentH - viewH);
        if (contentScroll > maxScroll) contentScroll = maxScroll;
        if (contentScroll < 0) contentScroll = 0;
        drawScrollbar(ctx, sbX, top, 8, viewH, contentScroll, rightContentH);
    }

    private void renderOptionControl(DrawContext ctx, OptionItem opt, int x, int y, int w, int h, boolean enabled, boolean activeHover) {
        int rightEdge = x + w - 10;
        switch (opt.kind) {
            case CHECKBOX -> {
                boolean checked = opt.boolGet.getAsBoolean();
                int boxSize = 10, bx = rightEdge - boxSize, by = y + (h - boxSize) / 2;
                ctx.drawBorder(bx, by, boxSize, boxSize, enabled ? (checked ? COL_MINT : 0xFFE5E7EB) : 0xFF646C78);
                if (checked) ctx.fill(bx + 2, by + 2, bx + boxSize - 2, by + boxSize - 2, enabled ? COL_MINT : 0xFF646C78);
            }
            case SLIDER -> {
                String valStr = opt.valueText.get();
                int vw = this.textRenderer.getWidth(valStr);
                if (activeHover && enabled) {
                    int trackW = Math.min(130, Math.max(72, w / 3));
                    int trackX = rightEdge - vw - 10 - trackW;
                    int trackY = y + h / 2 - 1;
                    ctx.fill(trackX, trackY, trackX + trackW, trackY + 2, 0x8894A3B8);
                    float frac = opt.maxVal > opt.minVal ? (float) (opt.intGet.getAsInt() - opt.minVal) / (opt.maxVal - opt.minVal) : 0f;
                    int fillX = trackX + Math.round(Math.max(0f, Math.min(1f, frac)) * trackW);
                    ctx.fill(trackX, trackY, fillX, trackY + 2, COL_MINT);
                    ctx.fill(fillX - 2, y + 5, fillX + 2, y + h - 5, 0xFFFFFFFF);
                }
                ctx.drawTextWithShadow(this.textRenderer, valStr, rightEdge - vw, y + 7, enabled ? COL_TEXT : COL_TEXT_DIM);
            }
            case CYCLE -> {
                String valStr = opt.valueText.get();
                int vw = this.textRenderer.getWidth(valStr);
                ctx.drawTextWithShadow(this.textRenderer, valStr, rightEdge - vw, y + 7, enabled ? (activeHover ? COL_MINT : COL_TEXT) : COL_TEXT_DIM);
            }
            case LINK -> {
                String valStr = opt.valueText.get();
                int vw = this.textRenderer.getWidth(valStr);
                int vx = rightEdge - vw;
                int col = activeHover ? COL_MINT : 0xFFFFFFFF;
                ctx.drawTextWithShadow(this.textRenderer, valStr, vx, y + 7, col);
                ctx.fill(vx, y + 16, vx + Math.min(vw, this.textRenderer.getWidth("Open")), y + 17, col);
            }
        }
    }

    private void drawScrollbar(DrawContext ctx, int x, int y, int w, int h, double scroll, int contentH) {
        ctx.fill(x, y, x + w, y + h, 0x66000000);
        ctx.drawBorder(x, y, w, h, COL_BORDER_DIM);
        int maxScroll = Math.max(0, contentH - h);
        if (contentH > 0) {
            int thumbH = maxScroll == 0 ? h - 2 : Math.max(22, (int) ((double) h * h / Math.max(h, contentH)));
            int thumbY = y + 1 + (maxScroll > 0 ? (int) ((h - 2 - thumbH) * (scroll / maxScroll)) : 0);
            ctx.fill(x + 1, thumbY, x + w - 1, thumbY + thumbH, COL_SCROLL_THUMB);
        }
    }

    private void renderTooltipCard(DrawContext ctx, OptionItem opt, int mouseX, int mouseY) {
        int cardW = Math.min(240, this.width / 2 - 20);
        if (cardW < 140) return;
        List<OrderedText> lines = this.textRenderer.wrapLines(Text.literal(opt.description), cardW - 14);
        int cardH = 26 + lines.size() * 10 + 14;
        int tx = Math.min(mouseX + 12, this.width - cardW - 10);
        int ty = mouseY + 18;
        if (ty + cardH > this.height - 34) ty = Math.max(38, mouseY - cardH - 10);

        ctx.fill(tx, ty, tx + cardW, ty + cardH, 0xEE0B0E14);
        ctx.drawBorder(tx, ty, cardW, cardH, opt.page.accent);
        ctx.drawTextWithShadow(this.textRenderer, opt.title, tx + 7, ty + 6, opt.page.accent);
        int ly = ty + 19;
        for (OrderedText line : lines) {
            ctx.drawText(this.textRenderer, line, tx + 7, ly, 0xFFE2E8F0, false);
            ly += 10;
        }
        ctx.drawTextWithShadow(this.textRenderer, "性能影响: " + opt.impact.label, tx + 7, ly + 4, opt.impact.color);
    }

    private void updateSliderFromMouse(OptionItem opt, double mouseX) {
        int rightEdge = opt.lastX + opt.lastW - 10;
        int vw = this.textRenderer.getWidth(opt.valueText.get());
        int trackW = Math.min(130, Math.max(72, opt.lastW / 3));
        int trackX = rightEdge - vw - 10 - trackW;
        double frac = Math.max(0.0, Math.min(1.0, (mouseX - trackX) / (double) trackW));
        int raw = opt.minVal + (int) Math.round(frac * (opt.maxVal - opt.minVal));
        int snapped = Math.max(opt.minVal, Math.min(opt.maxVal, opt.minVal + Math.round((float) (raw - opt.minVal) / opt.stepVal) * opt.stepVal));
        if (snapped != opt.intGet.getAsInt()) opt.intSet.accept(snapped);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (mouseX >= 12 && mouseX < this.width - 12 && mouseY >= 10 && mouseY < 32) {
            this.searchBox.setFocused(true);
            return this.searchBox.mouseClicked(mouseX, mouseY, button);
        } else {
            this.searchBox.setFocused(false);
        }
        for (FlatButton b : footerButtons) {
            if (b.hit(mouseX, mouseY)) { b.onClick.run(); return true; }
        }
        int panelTop = 40, panelBottom = this.height - 34;
        if (mouseY >= panelTop && mouseY < panelBottom) {
            for (SidebarEntry se : sidebarEntries) {
                if (!se.isHeader && se.page != null
                        && mouseX >= se.x && mouseX < se.x + se.w && mouseY >= se.y && mouseY < se.y + se.h) {
                    if (se.page.opensShaderScreen) {
                        MinecraftClient.getInstance().setScreen(new RustRenderShaderPackScreen(this));
                        return true;
                    }
                    this.activePage = se.page;
                    this.searchQuery = "";
                    this.searchBox.setText("");
                    this.contentScroll = 0.0;
                    rebuildVisibleOptions();
                    return true;
                }
            }
            for (OptionItem opt : visibleOptions) {
                if (!opt.visibleInViewport) continue;
                if (mouseX >= opt.lastX && mouseX < opt.lastX + opt.lastW && mouseY >= opt.lastY && mouseY < opt.lastY + opt.lastH) {
                    if (!opt.enabledSupplier.getAsBoolean()) return true;
                    switch (opt.kind) {
                        case CHECKBOX -> opt.boolSet.accept(!opt.boolGet.getAsBoolean());
                        case SLIDER -> { draggingSlider = opt; updateSliderFromMouse(opt, mouseX); }
                        case CYCLE -> { if (button == 1) opt.onRightClick.run(); else opt.onLeftClick.run(); }
                        case LINK -> opt.onLeftClick.run();
                    }
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (draggingSlider != null) { updateSliderFromMouse(draggingSlider, mouseX); return true; }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        draggingSlider = null;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        int sideRight = 12 + Math.min(156, Math.max(122, this.width / 4)) + 12;
        if (mouseX < sideRight) {
            sidebarScroll = Math.max(0.0, sidebarScroll - verticalAmount * 20.0);
        } else if (hasShiftDown() && hoveredOption != null && hoveredOption.kind == ControlKind.SLIDER && hoveredOption.enabledSupplier.getAsBoolean()) {
            int d = (verticalAmount > 0 ? 1 : -1) * hoveredOption.stepVal;
            hoveredOption.intSet.accept(Math.max(hoveredOption.minVal, Math.min(hoveredOption.maxVal, hoveredOption.intGet.getAsInt() + d)));
        } else {
            contentScroll = Math.max(0.0, contentScroll - verticalAmount * 22.0);
        }
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && !searchQuery.isEmpty()) {
            searchQuery = "";
            searchBox.setText("");
            searchBox.setFocused(false);
            rebuildVisibleOptions();
            return true;
        }
        if (this.searchBox.isFocused()) return this.searchBox.keyPressed(keyCode, scanCode, modifiers);
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        if (this.searchBox.isFocused()) return this.searchBox.charTyped(chr, modifiers);
        return super.charTyped(chr, modifiers);
    }

    @Override
    public void close() {
        MinecraftClient.getInstance().setScreen(this.parent);
    }
}
