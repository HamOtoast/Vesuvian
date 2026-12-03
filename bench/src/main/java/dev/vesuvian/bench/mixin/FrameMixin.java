package dev.vesuvian.bench.mixin;

import dev.vesuvian.bench.Bench;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public class FrameMixin {
	@Unique
	private long bench$tickStart;

	@Inject(method = "runTick", at = @At("HEAD"))
	private void bench$frame(boolean render, CallbackInfo ci) {
		Bench.frame();
	}

	@Inject(method = "tick", at = @At("HEAD"))
	private void bench$tickBegin(CallbackInfo ci) {
		bench$tickStart = System.nanoTime();
	}

	@Inject(method = "tick", at = @At("RETURN"))
	private void bench$tickEnd(CallbackInfo ci) {
		Bench.tickNanos += System.nanoTime() - bench$tickStart;
	}
}
