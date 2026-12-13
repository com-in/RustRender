package com.rustrender.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.rustrender.RustRenderMod;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Unified RustRender configuration covering Sodium (General/Quality/Performance/Advanced),
 * Sodium Extra (Animations/Particles/Details/Render/Extra), and Iris external shader packs.
 */
public final class RustRenderConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    // ---- Core Engine / Sodium General & Advanced ----
    public boolean vulkanEnabled = true;
    public boolean greedyMeshing = true;
    public int sodiumTakeoverMode = 0;       // 0=Auto, 1=Force, 2=VanillaOnly
    public int presentMode = 0;              // 0=Auto, 1=FIFO, 2=MAILBOX, 3=IMMEDIATE
    public int fullscreenMode = 0;           // 0=Windowed/Off, 1=Fullscreen, 2=Borderless
    public int fullscreenResolutionIdx = -1;
    public int cpuRenderAheadLimit = 3;
    public boolean usePersistentMapping = true;
    public boolean glCompatInterception = true;

    // ---- Sodium Quality ----
    public boolean improvedTransparency = false;
    public int cloudDistance = 128;
    public int weatherQuality = 0;
    public int weatherRadius = 10;
    public boolean fancyLeaves = true;
    public boolean vignette = true;

    // ---- Sodium Performance ----
    public int chunkUpdateThreads = 0;
    public int chunkUpdateMode = 0;
    public boolean useBlockFaceCulling = true;
    public boolean useFogOcclusion = true;
    public boolean useEntityCulling = true;
    public boolean animateOnlyVisibleTextures = true;
    public boolean useNoErrorContext = true;
    public int reduceFpsWhen = 2;
    public int blockTransparencyLimits = 0;

    // ---- Sodium Extra: Animations ----
    public boolean animAll = true;
    public boolean animWater = true;
    public boolean animLava = true;
    public boolean animFire = true;
    public boolean animPortal = true;
    public boolean animBlock = true;

    // ---- Sodium Extra: Particles ----
    public boolean particleAll = true;
    public boolean particleRainSplash = true;
    public boolean particleExplosion = true;
    public boolean particleWater = true;
    public boolean particleSmoke = true;
    public boolean particlePotion = true;
    public boolean particlePortal = true;
    public boolean particleBlockBreak = true;
    public boolean particleDamage = true;
    public boolean particleFire = true;

    // ---- Sodium Extra: Details ----
    public boolean detailSky = true;
    public boolean detailStars = true;
    public boolean detailSunMoon = true;
    public boolean detailRainSnow = true;
    public boolean detailBiomeColors = true;
    public boolean detailSkyColors = true;
    public int cloudHeight = 192;

    // ---- Sodium Extra: Render ----
    public boolean renderFog = true;
    public int fogDistanceMultiplier = 100;
    public boolean renderUnderwaterFog = true;
    public boolean renderLavaFog = true;
    public boolean renderEntities = true;
    public boolean renderBlockEntities = true;
    public boolean renderItemFrames = true;
    public boolean renderArmorStands = true;
    public boolean renderPaintings = true;
    public boolean renderBeaconBeams = true;
    public boolean renderPistons = true;
    public boolean renderWorldBorder = true;

    // ---- Sodium Extra: Extra / HUD ----
    public boolean showHudOverlay = true;
    public boolean showCoords = false;
    public boolean showExtendedFps = true;
    public int overlayCorner = 0;
    public boolean hudTextBackground = false;
    public int idleFpsDelaySec = 60;
    public int unfocusedFpsLimit = 15;
    public boolean showToasts = true;

    // ---- Iris External Shader Pack Settings ----
    public boolean shadersEnabled = false;
    public String selectedShaderPack = "";
    public int colorSpace = 0;
    public int maxShadowDistance = 6;
    public int shadowResolution = 1024;
    public boolean shadowsEnabled = true;
    public boolean shaderEntityShadows = true;
    public boolean shaderBlockEntityShadows = true;
    public boolean shadowBackfaceCulling = true;
    public Map<String, String> shaderPackOptions = new LinkedHashMap<>();

    public RustRenderConfig copy() {
        RustRenderConfig c = new RustRenderConfig();
        c.vulkanEnabled = this.vulkanEnabled;
        c.greedyMeshing = this.greedyMeshing;
        c.sodiumTakeoverMode = this.sodiumTakeoverMode;
        c.presentMode = this.presentMode;
        c.fullscreenMode = this.fullscreenMode;
        c.fullscreenResolutionIdx = this.fullscreenResolutionIdx;
        c.cpuRenderAheadLimit = this.cpuRenderAheadLimit;
        c.usePersistentMapping = this.usePersistentMapping;
        c.glCompatInterception = this.glCompatInterception;

        c.improvedTransparency = this.improvedTransparency;
        c.cloudDistance = this.cloudDistance;
        c.weatherQuality = this.weatherQuality;
        c.weatherRadius = this.weatherRadius;
        c.fancyLeaves = this.fancyLeaves;
        c.vignette = this.vignette;

        c.chunkUpdateThreads = this.chunkUpdateThreads;
        c.chunkUpdateMode = this.chunkUpdateMode;
        c.useBlockFaceCulling = this.useBlockFaceCulling;
        c.useFogOcclusion = this.useFogOcclusion;
        c.useEntityCulling = this.useEntityCulling;
        c.animateOnlyVisibleTextures = this.animateOnlyVisibleTextures;
        c.useNoErrorContext = this.useNoErrorContext;
        c.reduceFpsWhen = this.reduceFpsWhen;
        c.blockTransparencyLimits = this.blockTransparencyLimits;

        c.animAll = this.animAll;
        c.animWater = this.animWater;
        c.animLava = this.animLava;
        c.animFire = this.animFire;
        c.animPortal = this.animPortal;
        c.animBlock = this.animBlock;

        c.particleAll = this.particleAll;
        c.particleRainSplash = this.particleRainSplash;
        c.particleExplosion = this.particleExplosion;
        c.particleWater = this.particleWater;
        c.particleSmoke = this.particleSmoke;
        c.particlePotion = this.particlePotion;
        c.particlePortal = this.particlePortal;
        c.particleBlockBreak = this.particleBlockBreak;
        c.particleDamage = this.particleDamage;
        c.particleFire = this.particleFire;

        c.detailSky = this.detailSky;
        c.detailStars = this.detailStars;
        c.detailSunMoon = this.detailSunMoon;
        c.detailRainSnow = this.detailRainSnow;
        c.detailBiomeColors = this.detailBiomeColors;
        c.detailSkyColors = this.detailSkyColors;
        c.cloudHeight = this.cloudHeight;

        c.renderFog = this.renderFog;
        c.fogDistanceMultiplier = this.fogDistanceMultiplier;
        c.renderUnderwaterFog = this.renderUnderwaterFog;
        c.renderLavaFog = this.renderLavaFog;
        c.renderEntities = this.renderEntities;
        c.renderBlockEntities = this.renderBlockEntities;
        c.renderItemFrames = this.renderItemFrames;
        c.renderArmorStands = this.renderArmorStands;
        c.renderPaintings = this.renderPaintings;
        c.renderBeaconBeams = this.renderBeaconBeams;
        c.renderPistons = this.renderPistons;
        c.renderWorldBorder = this.renderWorldBorder;

        c.showHudOverlay = this.showHudOverlay;
        c.showCoords = this.showCoords;
        c.showExtendedFps = this.showExtendedFps;
        c.overlayCorner = this.overlayCorner;
        c.hudTextBackground = this.hudTextBackground;
        c.idleFpsDelaySec = this.idleFpsDelaySec;
        c.unfocusedFpsLimit = this.unfocusedFpsLimit;
        c.showToasts = this.showToasts;

        c.shadersEnabled = this.shadersEnabled;
        c.selectedShaderPack = this.selectedShaderPack != null ? this.selectedShaderPack : "";
        c.colorSpace = this.colorSpace;
        c.maxShadowDistance = this.maxShadowDistance;
        c.shadowResolution = this.shadowResolution;
        c.shadowsEnabled = this.shadowsEnabled;
        c.shaderEntityShadows = this.shaderEntityShadows;
        c.shaderBlockEntityShadows = this.shaderBlockEntityShadows;
        c.shadowBackfaceCulling = this.shadowBackfaceCulling;
        c.shaderPackOptions = this.shaderPackOptions != null
                ? new LinkedHashMap<>(this.shaderPackOptions)
                : new LinkedHashMap<>();
        return c;
    }

    public boolean hasActiveExternalShaderPack() {
        return shadersEnabled && selectedShaderPack != null && !selectedShaderPack.isBlank();
    }

    public static String colorSpaceName(int id) {
        return switch (id) {
            case 1 -> "DCI_P3";
            case 2 -> "Display_P3";
            case 3 -> "REC2020";
            case 4 -> "Adobe_RGB";
            default -> "sRGB";
        };
    }

    public static RustRenderConfig load(Path configPath) {
        if (Files.exists(configPath)) {
            try {
                RustRenderConfig loaded = GSON.fromJson(Files.readString(configPath), RustRenderConfig.class);
                if (loaded != null) {
                    if (loaded.selectedShaderPack == null) loaded.selectedShaderPack = "";
                    if (loaded.shaderPackOptions == null) loaded.shaderPackOptions = new LinkedHashMap<>();
                    return loaded;
                }
            } catch (Exception e) {
                RustRenderMod.LOGGER.warn("[RustRender] Failed to parse {}, using defaults.", configPath, e);
            }
        }
        RustRenderConfig def = new RustRenderConfig();
        def.save(configPath);
        return def;
    }

    public void save(Path configPath) {
        try {
            Files.createDirectories(configPath.getParent());
            Files.writeString(configPath, GSON.toJson(this));
        } catch (IOException e) {
            RustRenderMod.LOGGER.warn("[RustRender] Failed to save config to {}", configPath, e);
        }
    }
}
