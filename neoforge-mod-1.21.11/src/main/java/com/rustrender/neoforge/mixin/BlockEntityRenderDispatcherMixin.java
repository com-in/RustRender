package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.VoxelOcclusionCuller;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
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
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
    @Shadow public abstract <E extends BlockEntity, S extends BlockEntityRenderState> BlockEntityRenderer<E, S> getRenderer(E blockEntity);

    @Inject(method = "tryExtractRenderState", at = @At("HEAD"), cancellable = true)
    private <E extends BlockEntity, S extends BlockEntityRenderState> void rustrender$cullOccludedBlockEntity(
            E blockEntity, float partialTick, ModelFeatureRenderer.CrumblingOverlay overlay,
            CallbackInfoReturnable<S> cir) {
        if (!RustRenderNeoForgeMod.isActive()) return;
        var cfg = RustRenderNeoForgeMod.config();
        if (!cfg.renderBlockEntities) { cir.setReturnValue(null); return; }
        if (!cfg.renderBeaconBeams && blockEntity instanceof BeaconBlockEntity) { cir.setReturnValue(null); return; }
        if (!cfg.renderPistons && blockEntity instanceof PistonMovingBlockEntity) { cir.setReturnValue(null); return; }
        if (!cfg.useEntityCulling) return;
        if (blockEntity instanceof BeaconBlockEntity || blockEntity instanceof StructureBlockEntity) return;

        BlockEntityRenderer<E, S> renderer = this.getRenderer(blockEntity);
        if (renderer == null || renderer.shouldRenderOffScreen()) return;

        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        Camera cam = mc.gameRenderer != null ? mc.gameRenderer.getMainCamera() : null;
        if (level == null || cam == null) return;

        BlockPos pos = blockEntity.getBlockPos();
        Vec3 camPos = cam.position();
        long key = pos.asLong() ^ 0x5A5A5A5A5A5A5A5AL;
        AABB box = new AABB(pos);
        if (!VoxelOcclusionCuller.isAabbVisible(level, key, camPos.x, camPos.y, camPos.z, box)) {
            cir.setReturnValue(null);
        }
    }
}
