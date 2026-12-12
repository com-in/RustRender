package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.gui.RustRenderVideoOptionsScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Takes over Minecraft's Video Settings screen (and Sodium/Embeddium's options screen) on NeoForge 1.21.1.
 */
@Mixin(value = Minecraft.class, priority = 1500)
public abstract class VideoOptionsTakeoverMixin {
    @Shadow
    @Nullable
    public Screen screen;

    @Shadow
    @Final
    public Options options;

    @ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true)
    private Screen rustrender$takeoverVideoSettings(@Nullable Screen nextScreen) {
        if (nextScreen == null) return null;
        if (RustRenderVideoOptionsScreen.bypassNextIntercept) {
            RustRenderVideoOptionsScreen.bypassNextIntercept = false;
            return nextScreen;
        }
        if (!RustRenderNeoForgeMod.isEnabled()) {
            return nextScreen;
        }
        boolean isVanillaVideo = nextScreen instanceof VideoSettingsScreen;
        String clsName = nextScreen.getClass().getName();
        boolean isSodiumVideo = clsName.endsWith("SodiumOptionsGUI")
                || clsName.endsWith("EmbeddiumVideoOptionsScreen");

        if (isVanillaVideo || isSodiumVideo) {
            return new RustRenderVideoOptionsScreen(this.screen, this.options);
        }
        return nextScreen;
    }
}
