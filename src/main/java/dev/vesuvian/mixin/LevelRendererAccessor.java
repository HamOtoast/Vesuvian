package dev.vesuvian.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LevelRenderer.class)
public interface LevelRendererAccessor {
	@Accessor("levelRenderState")
	LevelRenderState vesuvian$state();

	@Accessor("submitNodeStorage")
	SubmitNodeStorage vesuvian$storage();

	@Accessor("featureRenderDispatcher")
	FeatureRenderDispatcher vesuvian$features();

	@Invoker("submitEntities")
	void vesuvian$submitEntities(PoseStack pose, LevelRenderState state, SubmitNodeCollector collector);

	@Invoker("submitBlockEntities")
	void vesuvian$submitBlockEntities(PoseStack pose, LevelRenderState state, SubmitNodeStorage storage);
}
