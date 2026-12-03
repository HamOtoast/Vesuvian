package dev.vesuvian.bench.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
public class FocusMixin {
	@Inject(method = "grabMouse", at = @At("HEAD"), cancellable = true)
	private void bench$noGrab(CallbackInfo ci) {
		ci.cancel();
	}
}
