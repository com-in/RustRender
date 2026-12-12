package com.rustrender.neoforge.gui;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.compat.SodiumCompat;
import com.rustrender.neoforge.config.RustRenderConfig;
import com.rustrender.neoforge.render.RustRenderBackend;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Sodium-inspired Modern 4-Tab Video Settings Screen for NeoForge 1.21.1.
 */
public final class RustRenderVideoOptionsScreen extends Screen {
    public static boolean bypassNextIntercept = false;

    private enum Tab {
        GENERAL("常规 General"),
        QUALITY("画质 Quality"),
        SHADERS("光影 Shaders"),
        PERFORMANCE("性能 Performance");

        final String label;
        Tab(String label) { this.label = label; }
    }

    private record OptionEntry(
            String title,
            String description,
            String impact,
            Supplier<String> valueSupplier,
            Runnable onClick) {}

    private final Screen parent;
    private final Options gameOptions;
    private Tab activeTab = Tab.GENERAL;
    private RustRenderConfig draft;
    private int draftRenderDistance;
    private int draftSimDistance;
    private int draftMaxFps;
    private boolean draftVsync;
    private int draftMipmap;
    private int draftBiomeBlend;
    private GraphicsStatus draftGraphics;
    private CloudStatus draftClouds;
    private int draftFov;
    private double draftGamma;

    private final List<OptionEntry> currentEntries = new ArrayList<>();
    private final List<Button> entryButtons = new ArrayList<>();
    private OptionEntry hoveredEntry = null;
    private boolean dirty = false;

    public RustRenderVideoOptionsScreen(Screen parent, Options gameOptions) {
        super(Component.literal("RustRender 视频设置 (NeoForge)"));
        this.parent = parent;
        this.gameOptions = gameOptions;
        resetDraftFromCurrent();
    }

    private void resetDraftFromCurrent() {
        this.draft = RustRenderNeoForgeMod.config().copy();
        this.draftRenderDistance = gameOptions.renderDistance().get();
        this.draftSimDistance = gameOptions.simulationDistance().get();
        this.draftMaxFps = gameOptions.framerateLimit().get();
        this.draftVsync = gameOptions.enableVsync().get();
        this.draftMipmap = gameOptions.mipmapLevels().get();
        this.draftBiomeBlend = gameOptions.biomeBlendRadius().get();
        this.draftGraphics = gameOptions.graphicsMode().get();
        this.draftClouds = gameOptions.cloudStatus().get();
        this.draftFov = gameOptions.fov().get();
        this.draftGamma = gameOptions.gamma().get();
        this.dirty = false;
    }

    @Override
    protected void init() {
        clearWidgets();
        currentEntries.clear();
        entryButtons.clear();

        int panelLeft = 20;
        int tabTop = 36;
        int tabWidth = 104;
        int tabGap = 6;

        for (int i = 0; i < Tab.values().length; i++) {
            Tab tab = Tab.values()[i];
            int x = panelLeft + i * (tabWidth + tabGap);
            String label = (tab == activeTab ? "▶ " : "") + tab.label;
            addRenderableWidget(Button.builder(Component.literal(label), btn -> {
                this.activeTab = tab;
                this.init();
            }).bounds(x, tabTop, tabWidth, 20).build());
        }

        buildTabEntries();

        int listWidth = Math.min(310, Math.max(220, this.width - 230));
        int listTop = 66;
        int rowHeight = 24;
        for (int i = 0; i < currentEntries.size(); i++) {
            OptionEntry entry = currentEntries.get(i);
            int y = listTop + i * (rowHeight + 4);
            if (y + rowHeight > this.height - 44) break;
            Button btn = Button.builder(
                    Component.literal(entry.title() + ":  " + entry.valueSupplier().get()),
                    b -> {
                        entry.onClick().run();
                        this.dirty = true;
                        this.init();
                    })
                    .bounds(panelLeft, y, listWidth, rowHeight)
                    .build();
            addRenderableWidget(btn);
            entryButtons.add(btn);
        }

        int bottomY = this.height - 30;
        addRenderableWidget(Button.builder(Component.literal("原版设置..."), b -> {
            bypassNextIntercept = true;
            Minecraft.getInstance().setScreen(new VideoSettingsScreen(this.parent, Minecraft.getInstance(), this.gameOptions));
        }).bounds(panelLeft, bottomY, 88, 20).build());

        int right = this.width - 20;
        addRenderableWidget(Button.builder(Component.literal("完成"), b -> {
            if (dirty) applyChanges();
            Minecraft.getInstance().setScreen(this.parent);
        }).bounds(right - 72, bottomY, 72, 20).build());

        Button applyBtn = Button.builder(Component.literal(dirty ? "应用 *" : "应用"), b -> {
            applyChanges();
            this.init();
        }).bounds(right - 150, bottomY, 72, 20).build();
        applyBtn.active = dirty;
        addRenderableWidget(applyBtn);

        Button undoBtn = Button.builder(Component.literal("撤销"), b -> {
            resetDraftFromCurrent();
            this.init();
        }).bounds(right - 228, bottomY, 72, 20).build();
        undoBtn.active = dirty;
        addRenderableWidget(undoBtn);
    }

    private void buildTabEntries() {
        switch (activeTab) {
            case GENERAL -> {
                currentEntries.add(new OptionEntry(
                        "渲染距离", "控制可见区块半径（PC 最高 32 区块，移动端建议 8-12）。", "性能影响: 极高",
                        () -> draftRenderDistance + " 区块",
                        () -> draftRenderDistance = cycleInt(draftRenderDistance, new int[]{4, 6, 8, 10, 12, 16, 20, 24, 32})));
                currentEntries.add(new OptionEntry(
                        "模拟距离", "控制实体 AI 与红石刻更新范围。", "性能影响: 高 (CPU)",
                        () -> draftSimDistance + " 区块",
                        () -> draftSimDistance = cycleInt(draftSimDistance, new int[]{5, 6, 8, 10, 12, 16, 24})));
                currentEntries.add(new OptionEntry(
                        "最大帧率", "限制目标 FPS 或无限制（260=无上限）。", "性能影响: 中",
                        () -> draftMaxFps >= 260 ? "无限制" : draftMaxFps + " FPS",
                        () -> draftMaxFps = cycleInt(draftMaxFps, new int[]{30, 60, 90, 120, 144, 165, 240, 260})));
                currentEntries.add(new OptionEntry(
                        "垂直同步 (VSync)", "移动端开启配合 FIFO 省电控温；PC 建议关闭。", "性能影响: 延迟/温控",
                        () -> draftVsync ? "开启" : "关闭",
                        () -> draftVsync = !draftVsync));
                currentEntries.add(new OptionEntry(
                        "视场角 (FOV)", "调整镜头广角视野。", "性能影响: 低",
                        () -> draftFov + "°",
                        () -> draftFov = cycleInt(draftFov, new int[]{60, 70, 80, 90, 100, 110})));
                currentEntries.add(new OptionEntry(
                        "画面亮度", "调整游戏 Gamma 亮度。", "性能影响: 无",
                        () -> Math.round(draftGamma * 100) + "%",
                        () -> draftGamma = draftGamma >= 1.0 ? 0.0 : Math.min(1.0, Math.round((draftGamma + 0.25) * 100.0) / 100.0)));
                currentEntries.add(new OptionEntry(
                        "云层渲染", "关闭或流畅云可降低片元填充压力。", "性能影响: 低",
                        () -> switch (draftClouds) {
                            case OFF -> "关闭";
                            case FAST -> "流畅";
                            case FANCY -> "高品质";
                        },
                        () -> {
                            CloudStatus[] vals = CloudStatus.values();
                            draftClouds = vals[(draftClouds.ordinal() + 1) % vals.length];
                        }));
            }
            case QUALITY -> {
                currentEntries.add(new OptionEntry(
                        "图像品质", "切换流畅 / 高品质 / 极佳。", "性能影响: 中",
                        () -> switch (draftGraphics) {
                            case FAST -> "流畅";
                            case FANCY -> "高品质";
                            case FABULOUS -> "极佳";
                        },
                        () -> {
                            GraphicsStatus[] vals = GraphicsStatus.values();
                            draftGraphics = vals[(draftGraphics.ordinal() + 1) % vals.length];
                        }));
                currentEntries.add(new OptionEntry(
                        "Mipmap 等级", "减少远处方块纹理摩尔纹与闪烁。", "性能影响: 低",
                        () -> draftMipmap == 0 ? "关闭" : draftMipmap + "x",
                        () -> draftMipmap = (draftMipmap + 1) % 5));
                currentEntries.add(new OptionEntry(
                        "生物群系过渡", "群系色彩混合平滑半径。", "性能影响: 低",
                        () -> draftBiomeBlend == 0 ? "关闭" : (draftBiomeBlend * 2 + 1) + "x" + (draftBiomeBlend * 2 + 1),
                        () -> draftBiomeBlend = cycleInt(draftBiomeBlend, new int[]{0, 1, 2, 3, 5, 7})));
                currentEntries.add(new OptionEntry(
                        "Vulkan 呈现模式", "PC 推荐 MAILBOX/IMMEDIATE；手机端推荐自动/FIFO。", "性能影响: 延迟/发热",
                        () -> switch (draft.presentMode) {
                            case 1 -> "FIFO (垂直同步/省电)";
                            case 2 -> "MAILBOX (零撕裂低延迟)";
                            case 3 -> "IMMEDIATE (PC 无上限)";
                            default -> "自动 (按硬件档位)";
                        },
                        () -> draft.presentMode = (draft.presentMode + 1) % 4));
            }
            case SHADERS -> {
                currentEntries.add(new OptionEntry(
                        "原生光影预设", "RustRender 原生内置 Vulkan PBR 光影，无需 Iris/Oculus。", "性能影响: 中~高",
                        () -> switch (draft.shaderPreset) {
                            case 0 -> "关闭 (极速原版 Vulkan)";
                            case 1 -> "移动端低配 (512 阴影)";
                            case 2 -> "均衡 (1024 PCF 阴影)";
                            case 3 -> "PC 高画质 (2048 阴影)";
                            default -> "PC 极致 (4096 阴影)";
                        },
                        () -> draft.applyShaderPreset((draft.shaderPreset + 1) % 5)));
                currentEntries.add(new OptionEntry(
                        "光影总开关", "热切换原生光影（阴影、动态水、摇曳树叶、ACES）。", "性能影响: 高",
                        () -> draft.shadersEnabled ? "开启" : "关闭",
                        () -> draft.shadersEnabled = !draft.shadersEnabled));
                currentEntries.add(new OptionEntry(
                        "实时太阳阴影", "启用独立 Depth-Only MDI 阴影通道与 PCF 柔化。", "性能影响: 高",
                        () -> draft.shadowsEnabled ? "开启 (" + draft.shadowResolution + "px)" : "关闭",
                        () -> draft.shadowsEnabled = !draft.shadowsEnabled));
                currentEntries.add(new OptionEntry(
                        "阴影分辨率", "手机端建议 512/1024，PC 独显建议 2048/4096。", "性能影响: 中~高",
                        () -> draft.shadowResolution + "x" + draft.shadowResolution,
                        () -> draft.shadowResolution = cycleInt(draft.shadowResolution, new int[]{512, 1024, 2048, 4096})));
                currentEntries.add(new OptionEntry(
                        "动态水面反射", "波纹法线、菲涅尔天空反射与太阳高光闪烁。", "性能影响: 低",
                        () -> draft.waterWaveAmp <= 0.01f ? "关闭" : String.format("%.0f%%", draft.waterWaveAmp * 100),
                        () -> draft.waterWaveAmp = draft.waterWaveAmp >= 1.2f ? 0.0f : Math.round((draft.waterWaveAmp + 0.4f) * 10f) / 10f));
                currentEntries.add(new OptionEntry(
                        "树叶草丛摇曳", "顶点着色器驱动的植物随风摆动（含阴影联动）。", "性能影响: 极低",
                        () -> draft.foliageWaveAmp <= 0.01f ? "关闭" : String.format("%.0f%%", draft.foliageWaveAmp * 100),
                        () -> draft.foliageWaveAmp = draft.foliageWaveAmp >= 1.2f ? 0.0f : Math.round((draft.foliageWaveAmp + 0.4f) * 10f) / 10f));
                currentEntries.add(new OptionEntry(
                        "ACES 电影级色调映射", "防止高光过曝并增强电影级色彩层次。", "性能影响: 极低",
                        () -> draft.acesTonemap ? "开启" : "关闭",
                        () -> draft.acesTonemap = !draft.acesTonemap));
            }
            case PERFORMANCE -> {
                currentEntries.add(new OptionEntry(
                        "RustRender Vulkan 后端", "核心原生 Vulkan 渲染器（12B 顶点 + MDI + Early-Z）。", "性能影响: 极高",
                        () -> draft.vulkanEnabled ? "已启用" : "已禁用 (回退 GL)",
                        () -> draft.vulkanEnabled = !draft.vulkanEnabled));
                currentEntries.add(new OptionEntry(
                        "Rust 2D 贪心网格合并", "位掩码 4 线程贪心合并+AO，削减 50%~71% 显存与带宽。", "性能影响: 高 (省显存)",
                        () -> draft.greedyMeshing ? "开启" : "关闭",
                        () -> draft.greedyMeshing = !draft.greedyMeshing));
                currentEntries.add(new OptionEntry(
                        "Sodium / Embeddium 接管", "检测到钠或 Embeddium 时自动接管渲染管线。", "兼容性: 钠 0.6.x",
                        () -> switch (draft.sodiumTakeoverMode) {
                            case 0 -> "自动接管 (推荐)";
                            case 1 -> "强制接管";
                            default -> "仅原版模式";
                        },
                        () -> draft.sodiumTakeoverMode = (draft.sodiumTakeoverMode + 1) % 3));
                currentEntries.add(new OptionEntry(
                        "轻量性能监控 HUD", "左上角显示 FPS / 1% Low / P99 / 剔除区块 / 显存。", "性能影响: 极低",
                        () -> draft.showHudOverlay ? "开启" : "关闭",
                        () -> draft.showHudOverlay = !draft.showHudOverlay));
            }
        }
    }

    private void applyChanges() {
        gameOptions.renderDistance().set(draftRenderDistance);
        gameOptions.simulationDistance().set(draftSimDistance);
        gameOptions.framerateLimit().set(draftMaxFps);
        gameOptions.enableVsync().set(draftVsync);
        gameOptions.mipmapLevels().set(draftMipmap);
        gameOptions.biomeBlendRadius().set(draftBiomeBlend);
        gameOptions.graphicsMode().set(draftGraphics);
        gameOptions.cloudStatus().set(draftClouds);
        gameOptions.fov().set(draftFov);
        gameOptions.gamma().set(draftGamma);
        gameOptions.save();

        RustRenderNeoForgeMod.updateAndSaveConfig(draft);
        RustRenderBackend.getInstance().applyConfig(draft);
        this.dirty = false;
    }

    private static int cycleInt(int current, int[] options) {
        for (int opt : options) {
            if (opt > current) return opt;
        }
        return options[0];
    }

    @Override
    public void render(GuiGraphics ctx, int mouseX, int mouseY, float delta) {
        ctx.fill(0, 0, this.width, this.height, 0xCC0D1117);
        ctx.fill(0, 0, this.width, 30, 0xE6161B22);
        ctx.fill(0, 30, this.width, 31, 0xFF38BDF8);

        ctx.drawString(this.font, "RustRender 视频设置 (NeoForge Vulkan + 原生光影)", 20, 10, 0xFFF0F6FC, true);

        String badge = SodiumCompat.getStatusLabel() + (draft.shadersEnabled ? " | 光影: ON" : " | 光影: OFF");
        ctx.drawString(this.font, badge, this.width - this.font.width(badge) - 20, 10, 0xFF38BDF8, true);

        hoveredEntry = null;
        for (int i = 0; i < entryButtons.size(); i++) {
            if (entryButtons.get(i).isMouseOver(mouseX, mouseY)) {
                hoveredEntry = currentEntries.get(i);
                break;
            }
        }

        int listWidth = Math.min(310, Math.max(220, this.width - 230));
        int infoLeft = 20 + listWidth + 14;
        int infoRight = this.width - 20;
        if (infoRight - infoLeft >= 140) {
            ctx.fill(infoLeft, 66, infoRight, this.height - 44, 0xB8161B22);
            ctx.fill(infoLeft, 66, infoRight, 68, 0xFF38BDF8);

            int textX = infoLeft + 10;
            int maxW = (infoRight - infoLeft) - 20;
            if (hoveredEntry != null) {
                ctx.drawString(this.font, hoveredEntry.title(), textX, 76, 0xFF7DD3FC, true);
                int wy = 94;
                for (FormattedCharSequence line : this.font.split(Component.literal(hoveredEntry.description()), maxW)) {
                    ctx.drawString(this.font, line, textX, wy, 0xFFE2E8F0, true);
                    wy += 11;
                }
                ctx.drawString(this.font, hoveredEntry.impact(), textX, Math.max(148, wy + 8), 0xFFFBBF24, true);
            } else {
                ctx.drawString(this.font, "硬件与引擎状态", textX, 76, 0xFF7DD3FC, true);
                RustRenderBackend b = RustRenderBackend.getInstance();
                var mdi = b.terrainMdi();
                ctx.drawString(this.font, "Rust MDI: " + (b.isInitialized() ? "运行中 (16B)" : "待机"), textX, 96, 0xFF4ADE80, true);
                ctx.drawString(this.font, String.format("FPS: %d | Arena: %.1fMB", Minecraft.getInstance().getFps(), mdi.lastArenaUsedMb), textX, 112, 0xFFE2E8F0, true);
                ctx.drawString(this.font, String.format("Sec: %d/%d | Cmds: %d", mdi.lastDrawnSections, mdi.lastDrawnSections + mdi.lastCulledSections, mdi.lastDrawCommands), textX, 128, 0xFFE2E8F0, true);
                int wy = 150;
                for (FormattedCharSequence line : this.font.split(Component.literal("悬停左侧任意选项可查看详细说明与性能影响。"), maxW)) {
                    ctx.drawString(this.font, line, textX, wy, 0xFF94A3B8, true);
                    wy += 11;
                }
            }
        }

        super.render(ctx, mouseX, mouseY, delta);
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(this.parent);
    }
}
