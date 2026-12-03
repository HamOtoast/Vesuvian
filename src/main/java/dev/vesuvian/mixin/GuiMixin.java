package dev.vesuvian.mixin;

import dev.vesuvian.hud.HudCache;
import net.minecraft.client.gui.Gui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Gui.class)
public class GuiMixin {
	@Inject(method = {"renderCameraOverlays", "renderCrosshair"}, at = @At("HEAD"), cancellable = true)
	private void vesuvian$skipDirect(CallbackInfo ci) {
		if (HudCache.skipDirect()) ci.cancel();
	}
}
