package dev.vesuvian.mixin;

import dev.vesuvian.terrain.SpriteAnimation;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SpriteContents.AnimationState.class)
public class AnimationStateMixin implements SpriteAnimation.State {
	@Shadow
	private boolean isDirty;
	@Unique
	private SpriteAnimation.Contents vesuvian$contents;
	@Unique
	private boolean vesuvian$skip, vesuvian$missed;

	@Inject(method = "tick", at = @At("RETURN"))
	private void vesuvian$decide(CallbackInfo ci) {
		vesuvian$skip = SpriteAnimation.active() && !SpriteAnimation.shouldAnimate(vesuvian$contents);
		if (vesuvian$skip) {
			vesuvian$missed |= isDirty;
		} else if (vesuvian$missed) {
			vesuvian$missed = false;
			isDirty = true;
		}
	}

	@Inject(method = "needsToDraw", at = @At("HEAD"), cancellable = true)
	private void vesuvian$visible(CallbackInfoReturnable<Boolean> cir) {
		if (vesuvian$skip) cir.setReturnValue(false);
	}

	@Override
	public void vesuvian$setContents(SpriteAnimation.Contents contents) {
		vesuvian$contents = contents;
	}
}
