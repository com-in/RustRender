package com.rustrender.neoforge.render;

/**
 * Shared render-thread flag indicating whether LevelRenderer is inside its 3D world
 * entity/block-entity pass (where depth testing is active and multi-texture batching is safe).
 */
public final class EntityBatchState {
    public static boolean inWorldEntityPass = false;

    private EntityBatchState() {}
}
