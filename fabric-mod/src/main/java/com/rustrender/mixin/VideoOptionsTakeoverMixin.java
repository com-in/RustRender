package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.gui.RustRenderVideoOptionsScreen;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.option.VideoOptionsScreen;
import net.minecraft.client.option.GameOptions;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Takes over Minecraft's Video Settings screen (and Sodium's SodiumOptionsGUI when Sodium is loaded)
 * so opening Video Settings launches RustRender's Sodium-style multi-tab Video Options screen.
 */
@Mixin(value = MinecraftClient.class, priority = 1500)
public abstract class VideoOptionsTakeoverMixin {
    @Shadow
    @Nullable
    public Screen currentScreen;

    @Shadow
    @Final
    public GameOptions options;

    @ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true)
    private Screen rustrender$takeoverVideoOptions(@Nullable Screen screen) {
        if (screen == null) {
            return null;
        }
        if (RustRenderVideoOptionsScreen.bypassNextIntercept) {
            RustRenderVideoOptionsScreen.bypassNextIntercept = false;
            return screen;
        }
        if (!RustRenderMod.isEnabled()) {
            return screen;
        }
        boolean isVanillaVideo = screen instanceof VideoOptionsScreen;
        String clsName = screen.getClass().getName();
        boolean isSodiumVideo = clsName.endsWith("SodiumOptionsGUI") || clsName.endsWith("VideoSettingsScreen");

        if (isVanillaVideo || isSodiumVideo) {
            return new RustRenderVideoOptionsScreen(this.currentScreen, this.options);
        }
        return screen;
    }
}
