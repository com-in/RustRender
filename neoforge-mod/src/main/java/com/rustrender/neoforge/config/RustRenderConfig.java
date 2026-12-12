package com.rustrender.neoforge.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class RustRenderConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public boolean vulkanEnabled = true;
    public boolean greedyMeshing = true;
    public boolean showHudOverlay = true;
    public int sodiumTakeoverMode = 0;
    public int presentMode = 0;

    public int shaderPreset = 0;
    public boolean shadersEnabled = false;
    public boolean shadowsEnabled = true;
    public int shadowResolution = 1024;
    public float shadowStrength = 0.72f;
    public float shadowDistance = 96.0f;
    public float waterWaveAmp = 1.0f;
    public float foliageWaveAmp = 1.0f;
    public float exposure = 1.08f;
    public float saturation = 1.12f;
    public boolean acesTonemap = true;

    public RustRenderConfig copy() {
        RustRenderConfig c = new RustRenderConfig();
        c.vulkanEnabled = this.vulkanEnabled;
        c.greedyMeshing = this.greedyMeshing;
        c.showHudOverlay = this.showHudOverlay;
        c.sodiumTakeoverMode = this.sodiumTakeoverMode;
        c.presentMode = this.presentMode;
        c.shaderPreset = this.shaderPreset;
        c.shadersEnabled = this.shadersEnabled;
        c.shadowsEnabled = this.shadowsEnabled;
        c.shadowResolution = this.shadowResolution;
        c.shadowStrength = this.shadowStrength;
        c.shadowDistance = this.shadowDistance;
        c.waterWaveAmp = this.waterWaveAmp;
        c.foliageWaveAmp = this.foliageWaveAmp;
        c.exposure = this.exposure;
        c.saturation = this.saturation;
        c.acesTonemap = this.acesTonemap;
        return c;
    }

    public void applyShaderPreset(int preset) {
        this.shaderPreset = Math.max(0, Math.min(4, preset));
        switch (this.shaderPreset) {
            case 0 -> { this.shadersEnabled = false; this.shadowsEnabled = false; }
            case 1 -> {
                this.shadersEnabled = true; this.shadowsEnabled = true;
                this.shadowResolution = 512; this.shadowStrength = 0.65f; this.shadowDistance = 64.0f;
                this.waterWaveAmp = 0.8f; this.foliageWaveAmp = 0.7f; this.exposure = 1.08f; this.saturation = 1.10f; this.acesTonemap = true;
            }
            case 2 -> {
                this.shadersEnabled = true; this.shadowsEnabled = true;
                this.shadowResolution = 1024; this.shadowStrength = 0.72f; this.shadowDistance = 88.0f;
                this.waterWaveAmp = 1.0f; this.foliageWaveAmp = 1.0f; this.exposure = 1.08f; this.saturation = 1.12f; this.acesTonemap = true;
            }
            case 3 -> {
                this.shadersEnabled = true; this.shadowsEnabled = true;
                this.shadowResolution = 2048; this.shadowStrength = 0.76f; this.shadowDistance = 112.0f;
                this.waterWaveAmp = 1.1f; this.foliageWaveAmp = 1.0f; this.exposure = 1.10f; this.saturation = 1.14f; this.acesTonemap = true;
            }
            default -> {
                this.shadersEnabled = true; this.shadowsEnabled = true;
                this.shadowResolution = 4096; this.shadowStrength = 0.80f; this.shadowDistance = 144.0f;
                this.waterWaveAmp = 1.2f; this.foliageWaveAmp = 1.1f; this.exposure = 1.10f; this.saturation = 1.16f; this.acesTonemap = true;
            }
        }
    }

    public static RustRenderConfig load(Path configPath) {
        if (Files.exists(configPath)) {
            try {
                RustRenderConfig loaded = GSON.fromJson(Files.readString(configPath), RustRenderConfig.class);
                if (loaded != null) return loaded;
            } catch (Exception e) {
                RustRenderNeoForgeMod.LOGGER.warn("[RustRender] Failed to parse {}, using defaults.", configPath, e);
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
            RustRenderNeoForgeMod.LOGGER.warn("[RustRender] Failed to save config to {}", configPath, e);
        }
    }
}
