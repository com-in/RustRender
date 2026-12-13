package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.config.RustRenderConfig;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Gui.class)
public abstract class GuiMixin {
    @Inject(method = "renderVignette", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipVignetteIfDisabled(GuiGraphics ctx, Entity entity, CallbackInfo ci) {
        if (RustRenderMod.isEnabled() && !RustRenderMod.config().vignette) {
            ci.cancel();
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void rustrender$optionalCoordsOverlay(GuiGraphics ctx, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (!RustRenderMod.isActive()) return;
        RustRenderConfig cfg = RustRenderMod.config();
        if (!cfg.showCoords) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui || mc.getDebugOverlay().showDebugScreen() || mc.player == null) return;

        String coords = String.format("XYZ: %d, %d, %d",
                (int) Math.floor(mc.player.getX()),
                (int) Math.floor(mc.player.getY()),
                (int) Math.floor(mc.player.getZ()));
        int tw = mc.font.width(coords);
        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();
        int x = switch (cfg.overlayCorner) { case 1, 3 -> sw - tw - 6; default -> 6; };
        int y = switch (cfg.overlayCorner) { case 2, 3 -> sh - 14; default -> 6; };
        if (cfg.hudTextBackground) {
            ctx.fill(x - 3, y - 2, x + tw + 3, y + 10, 0x88000000);
        }
        ctx.drawString(mc.font, coords, x, y, 0xFFE8F4FF, true);
    }
}
