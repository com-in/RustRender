package com.rustrender.neoforge.gui;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.config.RustRenderConfig;
import com.rustrender.neoforge.render.RustRenderBackend;
import com.rustrender.neoforge.shader.ExternalShaderPipeline;
import com.rustrender.neoforge.shader.ShaderPackManager;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * Iris-style External Shader Pack Selection, Import (.zip / folder / drag-and-drop),
 * and Pack Option / Profile Configuration Screen for NeoForge 1.21.1.
 */
public final class RustRenderShaderPackScreen extends Screen {
    private static final int BG_PANEL = 0xB8000000;
    private static final int BG_ROW = 0xAA0A0D12;
    private static final int BG_ROW_HOVER = 0xCC18202B;
    private static final int BG_ROW_ACTIVE = 0xCC132926;
    private static final int ACCENT_IRIS = 0xFFE07BFF;
    private static final int ACCENT_MINT = 0xFF94E4D3;
    private static final int BORDER_DIM = 0x88555F6E;

    private final Screen parent;
    private List<ShaderPackManager.ShaderPackEntry> packs = new ArrayList<>();
    private String selectedPack;
    private boolean shadersEnabled;
    private Map<String, String> draftPackOptions = new LinkedHashMap<>();
    private boolean showingPackConfig = false;
    private boolean dirty = false;
    private double scrollY = 0.0;
    private String toastMessage = "";
    private long toastExpireMs = 0L;

    private record ActionBtn(int x, int y, int w, int h, String label, boolean enabled, boolean accent, Runnable onClick) {
        boolean hit(double mx, double my) {
            return enabled && mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private final List<ActionBtn> buttons = new ArrayList<>();

    public RustRenderShaderPackScreen(Screen parent) {
        super(Component.literal("光影包 (External Shader Packs)"));
        this.parent = parent;
        RustRenderConfig cfg = RustRenderNeoForgeMod.config();
        this.selectedPack = cfg.selectedShaderPack != null ? cfg.selectedShaderPack : "";
        this.shadersEnabled = cfg.shadersEnabled;
        this.draftPackOptions = new LinkedHashMap<>(cfg.shaderPackOptions);
        refreshPacks();
    }

    private void refreshPacks() {
        this.packs = ShaderPackManager.listShaderPacks();
    }

    private void showToast(String msg) {
        this.toastMessage = msg;
        this.toastExpireMs = System.currentTimeMillis() + 4500L;
    }

    private void rebuildButtons() {
        buttons.clear();
        int topY = 10;
        int right = this.width - 14;

        // Top right toggles
        buttons.add(new ActionBtn(right - 96, topY, 96, 20,
                shadersEnabled ? "光影: 开启" : "光影: 关闭", true, shadersEnabled, () -> {
            shadersEnabled = !shadersEnabled;
            dirty = true;
        }));
        buttons.add(new ActionBtn(right - 172, topY, 70, 20, "刷新", true, false, () -> {
            refreshPacks();
            showToast("已刷新 shaderpacks 列表 (" + packs.size() + " 个)");
        }));

        // Bottom bar
        int bottomY = this.height - 28;
        int bx = 14;
        buttons.add(new ActionBtn(bx, bottomY, 96, 20, "导入光影包...", true, true, () -> {
            showToast("正在打开系统文件选择器...");
            ShaderPackManager.pickAndImportShaderPackAsync(
                    importedName -> {
                        refreshPacks();
                        this.selectedPack = importedName;
                        this.shadersEnabled = true;
                        this.dirty = true;
                        showToast("已导入: " + importedName + " (点击 Apply 生效)");
                    },
                    err -> showToast("导入失败: " + err));
        }));
        bx += 102;
        buttons.add(new ActionBtn(bx, bottomY, 84, 20, "打开文件夹", true, false, ShaderPackManager::openShaderPacksFolder));
        bx += 90;

        ShaderPackManager.LoadedPack loaded = ExternalShaderPipeline.getInstance().getLoadedPack();
        boolean hasPackOpts = loaded != null && (!loaded.options().isEmpty() || !loaded.profiles().isEmpty());
        buttons.add(new ActionBtn(bx, bottomY, 92, 20,
                showingPackConfig ? "返回列表" : "光影包设置...", hasPackOpts || showingPackConfig, false, () -> {
            showingPackConfig = !showingPackConfig;
            scrollY = 0.0;
        }));
        bx += 98;
        buttons.add(new ActionBtn(bx, bottomY, 64, 20, "重载 (R)", !selectedPack.isEmpty(), false, () -> {
            applyChanges();
            showToast("已重载光影包: " + selectedPack);
        }));

        // Bottom-right Apply & Done
        buttons.add(new ActionBtn(right - 74, bottomY, 74, 20, "完成", true, false, () -> {
            if (dirty) applyChanges();
            Minecraft.getInstance().setScreen(this.parent);
        }));
        buttons.add(new ActionBtn(right - 154, bottomY, 74, 20, "Apply", dirty, dirty, this::applyChanges));
    }

    private void applyChanges() {
        RustRenderConfig updated = RustRenderNeoForgeMod.config().copy();
        updated.selectedShaderPack = this.selectedPack;
        updated.shadersEnabled = this.shadersEnabled && !this.selectedPack.isEmpty();
        updated.shaderPackOptions = new LinkedHashMap<>(this.draftPackOptions);
        RustRenderNeoForgeMod.updateAndSaveConfig(updated);
        RustRenderBackend.getInstance().applyConfig(updated);
        ExternalShaderPipeline.getInstance().ensureSynced(updated);
        this.dirty = false;
        showToast(ExternalShaderPipeline.getInstance().getLastStatusMessage());
    }

    @Override
    public void onFilesDrop(List<Path> paths) {
        if (paths == null || paths.isEmpty()) return;
        String lastImported = null;
        for (Path p : paths) {
            try {
                lastImported = ShaderPackManager.importShaderPack(p);
            } catch (Exception e) {
                showToast("拖入导入失败: " + e.getMessage());
            }
        }
        if (lastImported != null) {
            refreshPacks();
            this.selectedPack = lastImported;
            this.shadersEnabled = true;
            this.dirty = true;
            showToast("拖入导入成功: " + lastImported + " (点击 Apply 生效)");
        }
    }

    @Override
    public void render(GuiGraphics ctx, int mouseX, int mouseY, float delta) {
        this.renderBackground(ctx, mouseX, mouseY, delta);
        rebuildButtons();

        // Top header bar
        ctx.fill(14, 8, this.width - 14, 34, BG_PANEL);
        ctx.fill(14, 33, this.width - 14, 34, ACCENT_IRIS);
        ctx.drawString(this.font, "◈ 光影包管理 (External Shader Packs)", 22, 16, ACCENT_IRIS, true);

        // Status strip
        ExternalShaderPipeline pipe = ExternalShaderPipeline.getInstance();
        String statusText = (System.currentTimeMillis() < toastExpireMs && !toastMessage.isEmpty())
                ? toastMessage
                : pipe.getLastStatusMessage() + "  |  目录: shaderpacks/";
        int statusColor = !pipe.getLastError().isEmpty() && System.currentTimeMillis() >= toastExpireMs
                ? 0xFFFF8A8A : 0xFFB8C4D4;
        ctx.fill(14, 38, this.width - 14, 54, 0x99000000);
        ctx.drawString(this.font, statusText, 22, 42, statusColor, false);

        int listLeft = 14;
        int listTop = 58;
        int listRight = this.width - 24;
        int listBottom = this.height - 36;
        ctx.fill(listLeft, listTop, listRight, listBottom, BG_PANEL);

        ctx.enableScissor(listLeft, listTop, listRight, listBottom);
        int contentHeight;
        if (showingPackConfig) {
            contentHeight = renderPackOptionsList(ctx, listLeft, listTop, listRight, mouseX, mouseY);
        } else {
            contentHeight = renderPackList(ctx, listLeft, listTop, listRight, mouseX, mouseY);
        }
        ctx.disableScissor();

        // Scrollbar
        int viewH = listBottom - listTop;
        int maxScroll = Math.max(0, contentHeight - viewH);
        if (scrollY > maxScroll) scrollY = maxScroll;
        if (scrollY < 0) scrollY = 0;

        int sbX = this.width - 20;
        ctx.fill(sbX, listTop, sbX + 6, listBottom, 0x66000000);
        ctx.renderOutline(sbX, listTop, 6, viewH, BORDER_DIM);
        if (contentHeight > 0) {
            int thumbH = Math.max(20, (int) ((double) viewH * viewH / Math.max(viewH, contentHeight)));
            int thumbY = listTop + (maxScroll > 0 ? (int) ((viewH - thumbH) * (scrollY / maxScroll)) : 0);
            ctx.fill(sbX + 1, thumbY + 1, sbX + 5, thumbY + thumbH - 1, 0xCCCDD6E4);
        }

        // Render buttons
        for (ActionBtn b : buttons) {
            boolean hover = b.hit(mouseX, mouseY);
            int bg = !b.enabled ? 0x66080A0D : (hover ? 0xDD1E2633 : BG_PANEL);
            ctx.fill(b.x, b.y, b.x + b.w, b.y + b.h, bg);
            int border = !b.enabled ? 0x44444444 : (b.accent ? ACCENT_MINT : (hover ? 0xFFFFFFFF : BORDER_DIM));
            ctx.renderOutline(b.x, b.y, b.w, b.h, border);
            int textColor = !b.enabled ? 0xFF666E7A : (b.accent ? ACCENT_MINT : 0xFFF0F4FA);
            int tw = this.font.width(b.label);
            ctx.drawString(this.font, b.label, b.x + (b.w - tw) / 2, b.y + 6, textColor, true);
        }
    }

    private int renderPackList(GuiGraphics ctx, int left, int top, int right, int mouseX, int mouseY) {
        int rowH = 26;
        int y = top + 4 - (int) scrollY;

        // Row 0: (Off / Vanilla)
        boolean offSelected = selectedPack.isEmpty() || !shadersEnabled;
        boolean offHover = mouseX >= left + 4 && mouseX < right - 4 && mouseY >= y && mouseY < y + rowH;
        drawPackRow(ctx, left + 4, y, right - left - 8, rowH,
                "(关闭光影 / 原生 RustRender 极速模式)", "零后处理开销", offSelected, offHover);
        y += rowH + 2;

        if (packs.isEmpty()) {
            ctx.drawCenteredString(this.font,
                    "shaderpacks 文件夹暂无光影包 —— 可直接拖入 .zip 光影包，或点击下方「导入光影包...」",
                    (left + right) / 2, y + 24, 0xFF94A3B8);
            return (y + 52) - (top - (int) scrollY);
        }

        for (ShaderPackManager.ShaderPackEntry entry : packs) {
            boolean isSel = shadersEnabled && entry.name().equals(selectedPack);
            boolean hover = mouseX >= left + 4 && mouseX < right - 4 && mouseY >= y && mouseY < y + rowH;
            String szText = entry.sizeBytes() >= 1024L * 1024L
                    ? String.format("%.1f MB", entry.sizeBytes() / (1024.0 * 1024.0))
                    : String.format("%d KB", Math.max(1L, entry.sizeBytes() / 1024L));
            String tag = entry.isZip()
                    ? String.format("[ZIP %s]%s", szText, entry.hasShadersDir() ? "" : " (未检测到shaders/)")
                    : (entry.hasShadersDir() ? "[DIR]" : "[DIR 无shaders/]");
            drawPackRow(ctx, left + 4, y, right - left - 8, rowH, entry.name(), tag, isSel, hover);
            y += rowH + 2;
        }
        return (y + 6) - (top - (int) scrollY);
    }

    private void drawPackRow(GuiGraphics ctx, int x, int y, int w, int h, String title, String meta, boolean selected, boolean hover) {
        int bg = selected ? BG_ROW_ACTIVE : (hover ? BG_ROW_HOVER : BG_ROW);
        ctx.fill(x, y, x + w, y + h, bg);
        if (selected) {
            ctx.fill(x, y, x + 2, y + h, ACCENT_MINT);
            ctx.renderOutline(x, y, w, h, 0xAA94E4D3);
        } else if (hover) {
            ctx.renderOutline(x, y, w, h, 0x88FFFFFF);
        }
        ctx.drawString(this.font, title, x + 10, y + 9, selected ? ACCENT_MINT : 0xFFE8EEF5, true);
        int mw = this.font.width(meta);
        ctx.drawString(this.font, meta, x + w - mw - 10, y + 9, 0xFF9AA7B8, false);
    }

    private int renderPackOptionsList(GuiGraphics ctx, int left, int top, int right, int mouseX, int mouseY) {
        ShaderPackManager.LoadedPack loaded = ExternalShaderPipeline.getInstance().getLoadedPack();
        if (loaded == null) return 40;
        int rowH = 22;
        int y = top + 4 - (int) scrollY;

        if (!loaded.profiles().isEmpty()) {
            ctx.drawString(this.font, "光影预设档位 (shaders.properties Profiles)", left + 10, y + 4, ACCENT_IRIS, true);
            y += 18;
            for (String prof : loaded.profiles().keySet()) {
                boolean hover = mouseX >= left + 4 && mouseX < right - 4 && mouseY >= y && mouseY < y + rowH;
                drawPackRow(ctx, left + 4, y, right - left - 8, rowH, "应用预设: " + prof, "点击应用", false, hover);
                y += rowH + 2;
            }
            y += 6;
        }

        ctx.drawString(this.font, "光影宏参数 (#define Options - 共 " + loaded.options().size() + " 项)", left + 10, y + 4, ACCENT_MINT, true);
        y += 18;
        for (ShaderPackManager.ShaderOption opt : loaded.options()) {
            String cur = draftPackOptions.getOrDefault(opt.key(), opt.defaultValue());
            boolean hover = mouseX >= left + 4 && mouseX < right - 4 && mouseY >= y && mouseY < y + rowH;
            boolean modified = draftPackOptions.containsKey(opt.key());
            drawPackRow(ctx, left + 4, y, right - left - 8, rowH, opt.key(), cur, modified, hover);
            y += rowH + 2;
        }
        return (y + 8) - (top - (int) scrollY);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        for (ActionBtn b : buttons) {
            if (b.hit(mouseX, mouseY)) {
                b.onClick.run();
                return true;
            }
        }

        int listLeft = 14;
        int listTop = 58;
        int listRight = this.width - 24;
        int listBottom = this.height - 36;
        if (mouseX >= listLeft && mouseX < listRight && mouseY >= listTop && mouseY < listBottom) {
            if (!showingPackConfig) {
                int rowH = 26;
                int relY = (int) (mouseY - listTop + scrollY - 4);
                int idx = relY / (rowH + 2);
                if (idx == 0) {
                    selectedPack = "";
                    shadersEnabled = false;
                    dirty = true;
                    return true;
                } else if (idx >= 1 && idx <= packs.size()) {
                    ShaderPackManager.ShaderPackEntry entry = packs.get(idx - 1);
                    selectedPack = entry.name();
                    shadersEnabled = true;
                    dirty = true;
                    return true;
                }
            } else {
                handlePackOptionClick(mouseY, listTop);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private void handlePackOptionClick(double mouseY, int listTop) {
        ShaderPackManager.LoadedPack loaded = ExternalShaderPipeline.getInstance().getLoadedPack();
        if (loaded == null) return;
        int rowH = 22;
        int y = listTop + 4 - (int) scrollY;

        if (!loaded.profiles().isEmpty()) {
            y += 18;
            for (Map.Entry<String, Map<String, String>> pe : loaded.profiles().entrySet()) {
                if (mouseY >= y && mouseY < y + rowH) {
                    draftPackOptions.putAll(pe.getValue());
                    dirty = true;
                    showToast("已选择预设档位: " + pe.getKey() + " (点击 Apply 生效)");
                    return;
                }
                y += rowH + 2;
            }
            y += 6;
        }
        y += 18;
        for (ShaderPackManager.ShaderOption opt : loaded.options()) {
            if (mouseY >= y && mouseY < y + rowH) {
                String cur = draftPackOptions.getOrDefault(opt.key(), opt.defaultValue());
                List<String> vals = opt.allowedValues();
                int idx = vals.indexOf(cur);
                String next = vals.get((idx + 1) % vals.size());
                draftPackOptions.put(opt.key(), next);
                dirty = true;
                return;
            }
            y += rowH + 2;
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollYDelta) {
        this.scrollY = Math.max(0.0, this.scrollY - scrollYDelta * 22.0);
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_R && !selectedPack.isEmpty()) {
            applyChanges();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(this.parent);
    }
}
