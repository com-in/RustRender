package com.rustrender.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.rustrender.RustRenderMod;
import net.minecraft.block.enums.CameraSubmersionType;
import net.minecraft.client.render.BackgroundRenderer;
import net.minecraft.client.render.Camera;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BackgroundRenderer.class)
public abstract class BackgroundRendererMixin {
    @Shadow private static float red;
    @Shadow private static float green;
    @Shadow private static float blue;

    @Unique private static long rustrender$lastKey = Long.MIN_VALUE;
    @Unique private static float rustrender$lastRain = -1.0f;
    @Unique private static float rustrender$lastDarken = -1.0f;
    @Unique private static int rustrender$lastWorldHash = 0;

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private static void rustrender$cacheFogColor(
            Camera camera, float tickDelta, ClientWorld world, int viewDistance, float skyDarkness,
            CallbackInfo ci) {
        if (!RustRenderMod.isActive() || world == null || camera == null) return;
        if (camera.getSubmersionType() != CameraSubmersionType.NONE) {
            rustrender$lastKey = Long.MIN_VALUE;
            return;
        }
        Vec3d pos = camera.getPos();
        int cx = (int) Math.floor(pos.x * 2.0);
        int cy = (int) Math.floor(pos.y * 2.0);
        int cz = (int) Math.floor(pos.z * 2.0);
        int yawQ = (int) Math.floor(camera.getYaw() * 0.5f);
        long dayTick = world.getTimeOfDay() >> 1;
        float rain = world.getRainGradient(tickDelta);
        int worldHash = System.identityHashCode(world);

        long key = ((long) cx * 73856093L) ^ ((long) cy * 19349663L) ^ ((long) cz * 83492791L)
                ^ ((long) yawQ * 2654435761L) ^ (dayTick * 1000003L) ^ ((long) viewDistance * 31L);

        if (key == rustrender$lastKey
                && worldHash == rustrender$lastWorldHash
                && Math.abs(rain - rustrender$lastRain) < 0.002f
                && Math.abs(skyDarkness - rustrender$lastDarken) < 0.002f) {
            RenderSystem.clearColor(red, green, blue, 0.0F);
            ci.cancel();
            return;
        }
        rustrender$lastKey = key;
        rustrender$lastWorldHash = worldHash;
        rustrender$lastRain = rain;
        rustrender$lastDarken = skyDarkness;
    }
}
