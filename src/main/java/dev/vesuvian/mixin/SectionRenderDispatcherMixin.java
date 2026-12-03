package dev.vesuvian.mixin;

import dev.vesuvian.VulkanBootstrap;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionRenderDispatcher.class)
public class SectionRenderDispatcherMixin {
	@Inject(method = "uploadAllPendingUploads", at = @At("HEAD"))
	private void vesuvian$drain(CallbackInfo ci) {
		if (VulkanBootstrap.active()) VulkanBootstrap.terrain().drain();
	}

	@Inject(method = "setCameraPosition", at = @At("HEAD"))
	private void vesuvian$camera(Vec3 pos, CallbackInfo ci) {
		if (VulkanBootstrap.active()) VulkanBootstrap.terrain().setCamera(pos);
	}

	@Inject(method = "isQueueEmpty", at = @At("HEAD"), cancellable = true)
	private void vesuvian$empty(CallbackInfoReturnable<Boolean> cir) {
		if (VulkanBootstrap.active()) cir.setReturnValue(VulkanBootstrap.terrain().workers.outstanding() == 0);
	}

	@Inject(method = "getStats", at = @At("HEAD"), cancellable = true)
	private void vesuvian$stats(CallbackInfoReturnable<String> cir) {
		if (VulkanBootstrap.active()) cir.setReturnValue(VulkanBootstrap.terrain().stats());
	}
}
