package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.RustRenderBackend;
import com.rustrender.neoforge.render.VoxelOcclusionCuller;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.StructureBlockEntity;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mod-safe two-stage block-entity occlusion culling:
 * - Respects `shouldRenderOffScreen()` and NeoForge's `getRenderBoundingBox()` so multiblock
 *   and oversized mod BlockEntities (Create Water Wheels, Windmills, Belts, Mechanical Arms,
 *   AE2 Spatial Pylons, Farmer's Delight cookware) NEVER get falsely culled!
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
    @Shadow public Camera camera;

    @Shadow public abstract <E extends BlockEntity> BlockEntityRenderer<E> getRenderer(E blockEntity);

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private <E extends BlockEntity> void rustrender$cullOccludedBlockEntity(
            E blockEntity, float partialTick, PoseStack poseStack, MultiBufferSource bufferSource, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive() || this.camera == null) return;
        var cfg = RustRenderNeoForgeMod.config();
        if (!cfg.renderBlockEntities) { ci.cancel(); return; }
        if (!cfg.renderBeaconBeams && blockEntity instanceof BeaconBlockEntity) { ci.cancel(); return; }
        if (!cfg.renderPistons && blockEntity instanceof PistonMovingBlockEntity) { ci.cancel(); return; }
        if (!cfg.useEntityCulling) return;
        if (blockEntity instanceof BeaconBlockEntity || blockEntity instanceof StructureBlockEntity) return;

        BlockEntityRenderer<E> renderer = this.getRenderer(blockEntity);
        if (renderer == null || renderer.shouldRenderOffScreen(blockEntity)) {
            return;
        }

        AABB renderBox = renderer.getRenderBoundingBox(blockEntity);
        if (renderBox.isInfinite()
                || renderBox.getXsize() > 2.2
                || renderBox.getYsize() > 2.2
                || renderBox.getZsize() > 2.2) {
            return; // Never cull multiblock / oversized modded BlockEntities (Create, AE2, etc.)
        }

        BlockPos pos = blockEntity.getBlockPos();
        Vec3 cam = this.camera.getPosition();
        double dx = (pos.getX() + 0.5) - cam.x;
        double dy = (pos.getY() + 0.5) - cam.y;
        double dz = (pos.getZ() + 0.5) - cam.z;
        if (dx * dx + dy * dy + dz * dz <= 36.0) {
            return;
        }

        if (!RustRenderBackend.getInstance().terrainMdi().isSectionVisibleForEntities(
                pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4)) {
            ci.cancel();
            return;
        }

        ClientLevel level = Minecraft.getInstance().level;
        if (level != null) {
            long key = pos.asLong() ^ 0x5A5A5A5A5A5A5A5AL;
            if (!VoxelOcclusionCuller.isAabbVisible(level, key, cam.x, cam.y, cam.z, renderBox)) {
                ci.cancel();
            }
        }
    }
}
