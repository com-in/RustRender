package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderBackend;
import com.rustrender.render.VoxelOcclusionCuller;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Frustum;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.boss.WitherEntity;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.decoration.ItemFrameEntity;
import net.minecraft.entity.decoration.painting.PaintingEntity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private <E extends Entity> void rustrender$cullOccludedEntity(
            E entity, Frustum frustum, double camX, double camY, double camZ,
            CallbackInfoReturnable<Boolean> cir) {
        if (!RustRenderMod.isActive()) return;
        var cfg = RustRenderMod.config();
        if (!cfg.renderEntities && !(entity instanceof PlayerEntity)) { cir.setReturnValue(false); return; }
        if (!cfg.renderItemFrames && entity instanceof ItemFrameEntity) { cir.setReturnValue(false); return; }
        if (!cfg.renderArmorStands && entity instanceof ArmorStandEntity) { cir.setReturnValue(false); return; }
        if (!cfg.renderPaintings && entity instanceof PaintingEntity) { cir.setReturnValue(false); return; }
        if (!cfg.useEntityCulling) return;
        if (entity instanceof PlayerEntity || entity instanceof EnderDragonEntity || entity instanceof WitherEntity) return;
        if (entity.isGlowing() || entity.ignoreCameraFrustum) return;

        var bb = entity.getBoundingBox();
        if (bb.getLengthX() > 3.5 || bb.getLengthY() > 3.5 || bb.getLengthZ() > 3.5) {
            return;
        }

        double dx = entity.getX() - camX;
        double dy = entity.getY() - camY;
        double dz = entity.getZ() - camZ;
        if (dx * dx + dy * dy + dz * dz <= 36.0) {
            return;
        }

        int sx = ((int) Math.floor(entity.getX())) >> 4;
        int syFeet = ((int) Math.floor(entity.getY())) >> 4;
        int syHead = ((int) Math.floor(entity.getY() + entity.getHeight())) >> 4;
        int sz = ((int) Math.floor(entity.getZ())) >> 4;
        var mdi = RustRenderBackend.getInstance().terrainMdi();
        if (!mdi.isSectionVisibleForEntities(sx, syFeet, sz)
                && (syHead == syFeet || !mdi.isSectionVisibleForEntities(sx, syHead, sz))) {
            cir.setReturnValue(false);
            return;
        }

        ClientWorld world = MinecraftClient.getInstance().world;
        if (world != null) {
            long key = ((long) entity.getId() & 0xFFFFFFFFL) | 0x100000000L;
            if (!VoxelOcclusionCuller.isBoxVisible(world, key, camX, camY, camZ, entity.getBoundingBox())) {
                cir.setReturnValue(false);
            }
        }
    }
}
