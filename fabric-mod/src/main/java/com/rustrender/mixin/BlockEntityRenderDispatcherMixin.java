package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderBackend;
import com.rustrender.render.VoxelOcclusionCuller;
import net.minecraft.block.entity.BeaconBlockEntity;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.PistonBlockEntity;
import net.minecraft.block.entity.StructureBlockBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher;
import net.minecraft.client.render.block.entity.BlockEntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
    @Shadow public Camera camera;

    @Shadow public abstract <E extends BlockEntity> BlockEntityRenderer<E> get(E blockEntity);

    @Inject(method = "render(Lnet/minecraft/block/entity/BlockEntity;FLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;)V", at = @At("HEAD"), cancellable = true)
    private <E extends BlockEntity> void rustrender$cullOccludedBlockEntity(
            E blockEntity, float tickDelta, MatrixStack matrices, VertexConsumerProvider vertexConsumers, CallbackInfo ci) {
        if (!RustRenderMod.isActive() || this.camera == null) return;
        var cfg = RustRenderMod.config();
        if (!cfg.renderBlockEntities) { ci.cancel(); return; }
        if (!cfg.renderBeaconBeams && blockEntity instanceof BeaconBlockEntity) { ci.cancel(); return; }
        if (!cfg.renderPistons && blockEntity instanceof PistonBlockEntity) { ci.cancel(); return; }
        if (!cfg.useEntityCulling) return;
        if (blockEntity instanceof BeaconBlockEntity || blockEntity instanceof StructureBlockBlockEntity) return;

        BlockEntityRenderer<E> renderer = this.get(blockEntity);
        if (renderer == null || renderer.rendersOutsideBoundingBox(blockEntity)) {
            return;
        }

        BlockPos pos = blockEntity.getPos();
        Vec3d cam = this.camera.getPos();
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

        ClientWorld world = MinecraftClient.getInstance().world;
        if (world != null) {
            long key = pos.asLong() ^ 0x5A5A5A5A5A5A5A5AL;
            if (!VoxelOcclusionCuller.isBoxVisible(
                    world, key, cam.x, cam.y, cam.z,
                    pos.getX(), pos.getY(), pos.getZ(),
                    pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0)) {
                ci.cancel();
            }
        }
    }
}
