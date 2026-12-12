package com.rustrender.mixin;

import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Dynamic Mixin plugin that detects Sodium at launch and avoids vanilla SectionBuilder conflicts
 * while allowing RustRender to take over Sodium's pipeline and Video Settings screen cleanly.
 */
public final class RustRenderMixinPlugin implements IMixinConfigPlugin {
    private boolean sodiumDetected;

    @Override
    public void onLoad(String mixinPackage) {
        this.sodiumDetected = FabricLoader.getInstance().isModLoaded("sodium")
                || FabricLoader.getInstance().isModLoaded("embeddium");
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (sodiumDetected && mixinClassName.endsWith("SectionBuilderMixin")) {
            // Sodium replaces vanilla SectionBuilder; SodiumCompat handles chunk pipeline takeover cleanly.
            return false;
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
