package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.shaders.Uniform;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Value-diffing cache for OpenGL Uniform uploads: skips markDirty() and glUniform* JNI calls
 * whenever the new value is bit-identical to what is already stored in this GL program object.
 */
@Mixin(Uniform.class)
public abstract class UniformMixin {
    @Shadow @Final private FloatBuffer floatValues;
    @Shadow @Final private IntBuffer intValues;

    @Unique private boolean rustrender$uploadedOnce = false;

    @Inject(method = "upload", at = @At("TAIL"))
    private void rustrender$onUploaded(CallbackInfo ci) {
        rustrender$uploadedOnce = true;
    }

    @Inject(method = "set(F)V", at = @At("HEAD"), cancellable = true)
    private void rustrender$diff1f(float v0, CallbackInfo ci) {
        if (rustrender$uploadedOnce && RustRenderNeoForgeMod.isActive()
                && Float.floatToRawIntBits(this.floatValues.get(0)) == Float.floatToRawIntBits(v0)) {
            ci.cancel();
        }
    }

    @Inject(method = "set(FF)V", at = @At("HEAD"), cancellable = true)
    private void rustrender$diff2f(float v0, float v1, CallbackInfo ci) {
        if (rustrender$uploadedOnce && RustRenderNeoForgeMod.isActive()
                && Float.floatToRawIntBits(this.floatValues.get(0)) == Float.floatToRawIntBits(v0)
                && Float.floatToRawIntBits(this.floatValues.get(1)) == Float.floatToRawIntBits(v1)) {
            ci.cancel();
        }
    }

    @Inject(method = "set(FFF)V", at = @At("HEAD"), cancellable = true)
    private void rustrender$diff3f(float v0, float v1, float v2, CallbackInfo ci) {
        if (rustrender$uploadedOnce && RustRenderNeoForgeMod.isActive()
                && Float.floatToRawIntBits(this.floatValues.get(0)) == Float.floatToRawIntBits(v0)
                && Float.floatToRawIntBits(this.floatValues.get(1)) == Float.floatToRawIntBits(v1)
                && Float.floatToRawIntBits(this.floatValues.get(2)) == Float.floatToRawIntBits(v2)) {
            ci.cancel();
        }
    }

    @Inject(method = "set(FFFF)V", at = @At("HEAD"), cancellable = true)
    private void rustrender$diff4f(float v0, float v1, float v2, float v3, CallbackInfo ci) {
        if (rustrender$uploadedOnce && RustRenderNeoForgeMod.isActive()
                && Float.floatToRawIntBits(this.floatValues.get(0)) == Float.floatToRawIntBits(v0)
                && Float.floatToRawIntBits(this.floatValues.get(1)) == Float.floatToRawIntBits(v1)
                && Float.floatToRawIntBits(this.floatValues.get(2)) == Float.floatToRawIntBits(v2)
                && Float.floatToRawIntBits(this.floatValues.get(3)) == Float.floatToRawIntBits(v3)) {
            ci.cancel();
        }
    }

    @Inject(method = "set([F)V", at = @At("HEAD"), cancellable = true)
    private void rustrender$diffArrF(float[] values, CallbackInfo ci) {
        if (!rustrender$uploadedOnce || !RustRenderNeoForgeMod.isActive()) return;
        FloatBuffer fb = this.floatValues;
        for (int i = 0, n = values.length; i < n; i++) {
            if (Float.floatToRawIntBits(fb.get(i)) != Float.floatToRawIntBits(values[i])) {
                return;
            }
        }
        ci.cancel();
    }

    @Inject(method = "set(I)V", at = @At("HEAD"), cancellable = true)
    private void rustrender$diff1i(int v0, CallbackInfo ci) {
        if (rustrender$uploadedOnce && RustRenderNeoForgeMod.isActive()
                && this.intValues.get(0) == v0) {
            ci.cancel();
        }
    }

    @Inject(method = "set(Lorg/joml/Vector3f;)V", at = @At("HEAD"), cancellable = true)
    private void rustrender$diffVec3(Vector3f v, CallbackInfo ci) {
        if (rustrender$uploadedOnce && RustRenderNeoForgeMod.isActive()
                && Float.floatToRawIntBits(this.floatValues.get(0)) == Float.floatToRawIntBits(v.x)
                && Float.floatToRawIntBits(this.floatValues.get(1)) == Float.floatToRawIntBits(v.y)
                && Float.floatToRawIntBits(this.floatValues.get(2)) == Float.floatToRawIntBits(v.z)) {
            ci.cancel();
        }
    }

    @Inject(method = "set(Lorg/joml/Vector4f;)V", at = @At("HEAD"), cancellable = true)
    private void rustrender$diffVec4(Vector4f v, CallbackInfo ci) {
        if (rustrender$uploadedOnce && RustRenderNeoForgeMod.isActive()
                && Float.floatToRawIntBits(this.floatValues.get(0)) == Float.floatToRawIntBits(v.x)
                && Float.floatToRawIntBits(this.floatValues.get(1)) == Float.floatToRawIntBits(v.y)
                && Float.floatToRawIntBits(this.floatValues.get(2)) == Float.floatToRawIntBits(v.z)
                && Float.floatToRawIntBits(this.floatValues.get(3)) == Float.floatToRawIntBits(v.w)) {
            ci.cancel();
        }
    }

    @Inject(method = "set(Lorg/joml/Matrix4f;)V", at = @At("HEAD"), cancellable = true)
    private void rustrender$diffMat4(Matrix4f m, CallbackInfo ci) {
        if (!rustrender$uploadedOnce || !RustRenderNeoForgeMod.isActive()) return;
        FloatBuffer fb = this.floatValues;
        if (Float.floatToRawIntBits(fb.get(0)) == Float.floatToRawIntBits(m.m00())
                && Float.floatToRawIntBits(fb.get(1)) == Float.floatToRawIntBits(m.m01())
                && Float.floatToRawIntBits(fb.get(2)) == Float.floatToRawIntBits(m.m02())
                && Float.floatToRawIntBits(fb.get(3)) == Float.floatToRawIntBits(m.m03())
                && Float.floatToRawIntBits(fb.get(4)) == Float.floatToRawIntBits(m.m10())
                && Float.floatToRawIntBits(fb.get(5)) == Float.floatToRawIntBits(m.m11())
                && Float.floatToRawIntBits(fb.get(6)) == Float.floatToRawIntBits(m.m12())
                && Float.floatToRawIntBits(fb.get(7)) == Float.floatToRawIntBits(m.m13())
                && Float.floatToRawIntBits(fb.get(8)) == Float.floatToRawIntBits(m.m20())
                && Float.floatToRawIntBits(fb.get(9)) == Float.floatToRawIntBits(m.m21())
                && Float.floatToRawIntBits(fb.get(10)) == Float.floatToRawIntBits(m.m22())
                && Float.floatToRawIntBits(fb.get(11)) == Float.floatToRawIntBits(m.m23())
                && Float.floatToRawIntBits(fb.get(12)) == Float.floatToRawIntBits(m.m30())
                && Float.floatToRawIntBits(fb.get(13)) == Float.floatToRawIntBits(m.m31())
                && Float.floatToRawIntBits(fb.get(14)) == Float.floatToRawIntBits(m.m32())
                && Float.floatToRawIntBits(fb.get(15)) == Float.floatToRawIntBits(m.m33())) {
            ci.cancel();
        }
    }
}
