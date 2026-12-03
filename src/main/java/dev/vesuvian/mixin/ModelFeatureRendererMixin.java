package dev.vesuvian.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.vesuvian.entity.EntityCache;
import dev.vesuvian.entity.InstanceBatcher;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ModelFeatureRenderer.class)
public class ModelFeatureRendererMixin {
	@Unique
	private EntityCache.Pose vesuvian$pose;

	@WrapOperation(method = "renderModel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/model/Model;setupAnim(Ljava/lang/Object;)V"))
	private void vesuvian$anim(Model<?> model, Object state, Operation<Void> original, @Local(argsOnly = true) SubmitNodeStorage.ModelSubmit<?> submit) {
		vesuvian$pose = submit.outlineColor() == 0 && submit.crumblingOverlay() == null ? EntityCache.pose(state, model) : null;
		if (!EntityCache.recorded(vesuvian$pose)) original.call(model, state);
	}

	@WrapOperation(method = "renderModel", at = @At(value = "INVOKE", ordinal = 0,
			target = "Lnet/minecraft/client/model/Model;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"))
	private void vesuvian$draw(Model<?> model, PoseStack pose, VertexConsumer consumer, int light, int overlay, int color, Operation<Void> original,
			@Local(argsOnly = true) SubmitNodeStorage.ModelSubmit<?> submit) {
		EntityCache.Pose cached = vesuvian$pose;
		vesuvian$pose = null;
		if (EntityCache.recorded(cached)) {
			if (InstanceBatcher.addCached(consumer, cached, pose.last(), light, overlay, color)) return;
			vesuvian$setup(model, submit.state());
			original.call(model, pose, consumer, light, overlay, color);
			return;
		}
		InstanceBatcher.record(cached);
		try {
			original.call(model, pose, consumer, light, overlay, color);
		} finally {
			InstanceBatcher.record(null);
		}
	}

	@Unique
	@SuppressWarnings("unchecked")
	private static <S> void vesuvian$setup(Model<?> model, S state) {
		((Model<S>) model).setupAnim(state);
	}
}
