package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.bench.RealGameBench;
import com.rustrender.neoforge.config.RustRenderConfig;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Handles Gui vignette toggle, optional coordinates overlay (off by default),
 * and frame benchmark instrumentation for NeoForge 1.21.1.
 */
@Mixin(Gui.class)
public abstract class GuiMixin {
    @Unique private long rustrender$tGuiStart = 0L;

    @Inject(method = "renderVignette", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipVignetteIfDisabled(GuiGraphics ctx, Entity entity, CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isEnabled() && !RustRenderNeoForgeMod.config().vignette) {
            ci.cancel();
        }
    }

    @Inject(method = "render", at = @At("HEAD"))
    private void rustrender$preGui(GuiGraphics ctx, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (RealGameBench.ENABLED) {
            rustrender$tGuiStart = System.nanoTime();
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void rustrender$postGui(GuiGraphics ctx, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (RealGameBench.ENABLED) {
            RealGameBench.addGuiRenderNs(System.nanoTime() - rustrender$tGuiStart);
        }
        if (!RustRenderNeoForgeMod.isActive()) return;
        RustRenderConfig cfg = RustRenderNeoForgeMod.config();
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
        int x = switch (cfg.overlayCorner) {
            case 1, 3 -> sw - tw - 6;
            default -> 6;
        };
        int y = switch (cfg.overlayCorner) {
            case 2, 3 -> sh - 14;
            default -> 6;
        };
        if (cfg.hudTextBackground) {
            ctx.fill(x - 3, y - 2, x + tw + 3, y + 10, 0x88000000);
        }
        ctx.drawString(mc.font, coords, x, y, 0xFFE8F4FF, true);
    }
}
