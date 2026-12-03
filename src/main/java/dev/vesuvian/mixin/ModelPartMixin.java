package dev.vesuvian.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.vesuvian.entity.InstanceBatcher;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.SpriteCoordinateExpander;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Map;

@Mixin(ModelPart.class)
public class ModelPartMixin implements InstanceBatcher.Part {
	@Shadow
	@Final
	private List<ModelPart.Cube> cubes;
	@Shadow
	@Final
	private Map<String, ModelPart> children;
	@Unique
	private ModelPart.Cube[] vesuvian$cubeArray;
	@Unique
	private ModelPart[] vesuvian$childArray;

	@Inject(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V", at = @At("HEAD"), cancellable = true)
	private void vesuvian$gpu(PoseStack pose, VertexConsumer consumer, int light, int overlay, int color, CallbackInfo ci) {
		TextureAtlasSprite sprite = null;
		if (consumer instanceof SpriteCoordinateExpander e) {
			SpriteCoordinateExpanderAccessor a = (SpriteCoordinateExpanderAccessor) e;
			sprite = a.vesuvian$sprite();
			consumer = a.vesuvian$delegate();
		}
		if (!(consumer instanceof BufferBuilder)) return;
		InstanceBatcher.Batch batch = ((InstanceBatcher.Target) consumer).vesuvian$batch();
		if (batch == null) return;
		InstanceBatcher.addModel(batch, (ModelPart) (Object) this, pose.last(), sprite, light, overlay, color);
		ci.cancel();
	}

	@Override
	public ModelPart.Cube[] vesuvian$cubes() {
		if (vesuvian$cubeArray == null) vesuvian$cubeArray = cubes.toArray(new ModelPart.Cube[0]);
		return vesuvian$cubeArray;
	}

	@Override
	public ModelPart[] vesuvian$children() {
		if (vesuvian$childArray == null) vesuvian$childArray = children.values().toArray(new ModelPart[0]);
		return vesuvian$childArray;
	}
}
