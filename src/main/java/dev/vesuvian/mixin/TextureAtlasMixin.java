package dev.vesuvian.mixin;

import dev.vesuvian.terrain.SpriteAnimation;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TextureAtlas.class)
public class TextureAtlasMixin {
	@Inject(method = "cycleAnimationFrames", at = @At("HEAD"))
	private void vesuvian$mark(CallbackInfo ci) {
		if (((TextureAtlas) (Object) this).location().equals(TextureAtlas.LOCATION_BLOCKS)) SpriteAnimation.beginTick();
	}
}
