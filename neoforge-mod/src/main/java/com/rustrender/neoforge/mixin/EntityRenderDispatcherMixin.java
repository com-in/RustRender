package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.RustRenderBackend;
import com.rustrender.neoforge.render.VoxelOcclusionCuller;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.decoration.Painting;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Two-stage entity occlusion culling:
 * 1. O(1) section-level cave occlusion check via TerrainMdiRenderer's visible-section hash set.
 * 2. 50 Hz cached 3D Amanatides-Woo voxel DDA occlusion check (9 padded AABB rays) so entities
 *    hidden behind solid terrain hills/walls/mineshafts are skipped with zero visual pop-in.
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private <E extends Entity> void rustrender$cullOccludedEntity(
            E entity, Frustum frustum, double camX, double camY, double camZ,
            CallbackInfoReturnable<Boolean> cir) {
        if (!RustRenderNeoForgeMod.isActive()) return;
        var cfg = RustRenderNeoForgeMod.config();
        if (!cfg.renderEntities && !(entity instanceof Player)) {
            cir.setReturnValue(false);
            return;
        }
        if (!cfg.renderItemFrames && entity instanceof ItemFrame) { cir.setReturnValue(false); return; }
        if (!cfg.renderArmorStands && entity instanceof ArmorStand) { cir.setReturnValue(false); return; }
        if (!cfg.renderPaintings && entity instanceof Painting) { cir.setReturnValue(false); return; }
        if (!cfg.useEntityCulling) return;

        if (entity instanceof Player || entity instanceof EnderDragon || entity instanceof WitherBoss) return;
        if (entity.isCurrentlyGlowing() || entity.noCulling) return;

        var bb = entity.getBoundingBox();
        if (bb.getXsize() > 3.5 || bb.getYsize() > 3.5 || bb.getZsize() > 3.5) {
            return; // Never cull oversized modded entities (e.g. Create Contraptions / Trains / Elevators)
        }

        double dx = entity.getX() - camX;
        double dy = entity.getY() - camY;
        double dz = entity.getZ() - camZ;
        if (dx * dx + dy * dy + dz * dz <= 36.0) {
            return; // Always render very close entities (<= 6 blocks)
        }

        int sx = ((int) Math.floor(entity.getX())) >> 4;
        int syFeet = ((int) Math.floor(entity.getY())) >> 4;
        int syHead = ((int) Math.floor(entity.getY() + entity.getBbHeight())) >> 4;
        int sz = ((int) Math.floor(entity.getZ())) >> 4;
        var mdi = RustRenderBackend.getInstance().terrainMdi();
        if (!mdi.isSectionVisibleForEntities(sx, syFeet, sz)
                && (syHead == syFeet || !mdi.isSectionVisibleForEntities(sx, syHead, sz))) {
            cir.setReturnValue(false);
            return;
        }

        ClientLevel level = Minecraft.getInstance().level;
        if (level != null) {
            long key = ((long) entity.getId() & 0xFFFFFFFFL) | 0x100000000L;
            if (!VoxelOcclusionCuller.isAabbVisible(level, key, camX, camY, camZ, entity.getBoundingBox())) {
                cir.setReturnValue(false);
            }
        }
    }
}
