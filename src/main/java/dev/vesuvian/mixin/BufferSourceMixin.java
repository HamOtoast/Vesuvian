package dev.vesuvian.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.vesuvian.VulkanBootstrap;
import dev.vesuvian.entity.InstanceBatcher;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MultiBufferSource.BufferSource.class)
public class BufferSourceMixin {
	@Inject(method = "getBuffer", at = @At("RETURN"))
	private void vesuvian$enable(RenderType type, CallbackInfoReturnable<VertexConsumer> cir) {
		if (VulkanBootstrap.active() && cir.getReturnValue() instanceof InstanceBatcher.Target t && t.vesuvian$batch() == null
				&& InstanceBatcher.eligible(type)) t.vesuvian$setBatch(InstanceBatcher.acquire(type.sortOnUpload()));
	}

	@WrapOperation(method = "endBatch(Lnet/minecraft/client/renderer/rendertype/RenderType;Lcom/mojang/blaze3d/vertex/BufferBuilder;)V",
			at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/MeshData;sortQuads(Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;Lcom/mojang/blaze3d/vertex/VertexSorting;)Lcom/mojang/blaze3d/vertex/MeshData$SortState;"))
	private MeshData.SortState vesuvian$sort(MeshData mesh, ByteBufferBuilder buffer, VertexSorting sorting, Operation<MeshData.SortState> original, RenderType type, BufferBuilder builder) {
		if (VulkanBootstrap.active() && (type.pipeline() == RenderPipelines.ENTITY_SHADOW || InstanceBatcher.drawCount() > 0)) return null;
		return original.call(mesh, buffer, sorting);
	}

	@Inject(method = "endBatch(Lnet/minecraft/client/renderer/rendertype/RenderType;Lcom/mojang/blaze3d/vertex/BufferBuilder;)V", at = @At("HEAD"))
	private void vesuvian$begin(RenderType type, BufferBuilder builder, CallbackInfo ci) {
		InstanceBatcher.beginDraw(builder);
	}

	@Inject(method = "endBatch(Lnet/minecraft/client/renderer/rendertype/RenderType;Lcom/mojang/blaze3d/vertex/BufferBuilder;)V", at = @At("RETURN"))
	private void vesuvian$end(RenderType type, BufferBuilder builder, CallbackInfo ci) {
		InstanceBatcher.endDraw();
	}
}
