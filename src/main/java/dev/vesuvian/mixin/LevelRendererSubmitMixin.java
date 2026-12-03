package dev.vesuvian.mixin;

import dev.vesuvian.backend.PackRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public class LevelRendererSubmitMixin {
	@Inject(method = "submitEntities", at = @At("HEAD"), cancellable = true)
	private void vesuvian$skipSecondSubmit(CallbackInfo ci) {
		if (PackRenderer.replayingEntities()) ci.cancel();
	}

	@Inject(method = "submitBlockEntities", at = @At("HEAD"), cancellable = true)
	private void vesuvian$skipSecondBlockSubmit(CallbackInfo ci) {
		if (PackRenderer.replayingBlockEntities()) ci.cancel();
	}
}
