package dev.vesuvian.mixin;

import dev.vesuvian.backend.PackRenderer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientLevel.class)
public class ClientLevelMixin {
	@Inject(method = "getShade", at = @At("HEAD"), cancellable = true)
	private void vesuvian$shade(Direction direction, boolean shade, CallbackInfoReturnable<Float> cir) {
		PackRenderer pr = PackRenderer.get();
		if (pr != null && !pr.oldLighting) cir.setReturnValue(1.0f);
	}
}
