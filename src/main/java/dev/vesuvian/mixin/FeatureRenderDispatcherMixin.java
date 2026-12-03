package dev.vesuvian.mixin;

import dev.vesuvian.backend.PackRenderer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FeatureRenderDispatcher.class)
public class FeatureRenderDispatcherMixin {
	@Inject(method = "renderAllFeatures", at = @At("HEAD"), cancellable = true)
	private void vesuvian$replay(CallbackInfo ci) {
		if (!PackRenderer.replayingEntities()) return;
		boolean all = PackRenderer.replayingBlockEntities();
		PackRenderer.replayEntities();
		if (all) ci.cancel();
	}
}
