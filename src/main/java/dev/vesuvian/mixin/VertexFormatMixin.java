package dev.vesuvian.mixin;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.vesuvian.VulkanBootstrap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.ByteBuffer;
import java.util.function.Supplier;

@Mixin(VertexFormat.class)
public class VertexFormatMixin {
	@org.spongepowered.asm.mixin.injection.ModifyVariable(method = "uploadImmediateVertexBuffer", at = @At("HEAD"), argsOnly = true)
	private ByteBuffer vesuvian$repack(ByteBuffer data) {
		return VulkanBootstrap.active() ? dev.vesuvian.backend.VertexRepack.of((VertexFormat) (Object) this).apply(data) : data;
	}

	@Inject(method = "uploadToBuffer", at = @At("HEAD"), cancellable = true)
	private static void vesuvian$transient(GpuBuffer old, ByteBuffer data, int usage, Supplier<String> label, CallbackInfoReturnable<GpuBuffer> cir) {
		if (!VulkanBootstrap.active()) return;
		if (old != null) old.close();
		cir.setReturnValue(VulkanBootstrap.device().transientBuffer(usage, data));
	}
}
