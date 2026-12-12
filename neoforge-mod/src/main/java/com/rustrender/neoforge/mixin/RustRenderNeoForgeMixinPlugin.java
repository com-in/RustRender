package com.rustrender.neoforge.mixin;

import java.util.List;
import java.util.Set;
import net.neoforged.fml.loading.LoadingModList;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Early NeoForge Mixin plugin: detects Sodium / Embeddium at bootstrap and skips
 * vanilla SectionCompilerMixin so RustRender cleanly takes over Sodium's pipeline with zero conflicts.
 */
public final class RustRenderNeoForgeMixinPlugin implements IMixinConfigPlugin {
    private boolean sodiumDetected;

    @Override
    public void onLoad(String mixinPackage) {
        LoadingModList mods = LoadingModList.get();
        this.sodiumDetected = mods != null
                && (mods.getModFileById("sodium") != null || mods.getModFileById("embeddium") != null);
    }

    @Override
    public String getRefMapperConfig() { return null; }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (sodiumDetected && mixinClassName.endsWith("SectionCompilerMixin")) {
            return false;
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() { return null; }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
