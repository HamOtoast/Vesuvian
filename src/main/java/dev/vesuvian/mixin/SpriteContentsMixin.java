package dev.vesuvian.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import dev.vesuvian.terrain.SpriteAnimation;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SpriteContents.class)
public class SpriteContentsMixin implements SpriteAnimation.Contents {
	@Unique
	private long vesuvian$visibleAt;
	@Unique
	private boolean vesuvian$known, vesuvian$always;

	@Inject(method = "createAnimationState", at = @At("RETURN"))
	private void vesuvian$link(GpuBufferSlice ubo, int size, CallbackInfoReturnable<SpriteContents.AnimationState> cir) {
		if (cir.getReturnValue() != null) ((SpriteAnimation.State) cir.getReturnValue()).vesuvian$setContents(this);
	}

	@Override
	public boolean vesuvian$alwaysAnimate() {
		if (!vesuvian$known) {
			vesuvian$known = true;
			String n = ((SpriteContents) (Object) this).name().getPath();
			vesuvian$always = !n.startsWith("block/") || n.contains("water") || n.contains("lava") || n.contains("fire") || n.contains("portal");
		}
		return vesuvian$always;
	}

	@Override
	public long vesuvian$visibleAt() {
		return vesuvian$visibleAt;
	}

	@Override
	public void vesuvian$setVisibleAt(long tick) {
		vesuvian$visibleAt = tick;
	}
}
