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
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.StructureBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Two-stage block-entity occlusion culling:
 * 1. O(1) section visibility hash check.
 * 2. 50 Hz cached 3D voxel DDA raycast culling underground chests/spawners/signs behind solid walls.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
    @Shadow public Camera camera;

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private <E extends BlockEntity> void rustrender$cullOccludedBlockEntity(
            E blockEntity, float partialTick, PoseStack poseStack, MultiBufferSource bufferSource, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive() || this.camera == null) return;
        if (blockEntity instanceof BeaconBlockEntity || blockEntity instanceof StructureBlockEntity) return;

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
            if (!VoxelOcclusionCuller.isBoxVisible(
                    level, key, cam.x, cam.y, cam.z,
                    pos.getX(), pos.getY(), pos.getZ(),
                    pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0)) {
                ci.cancel();
            }
        }
    }
}
