package dev.vesuvian.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.vesuvian.entity.InstanceBatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(PoseStack.Pose.class)
public class PoseMixin implements InstanceBatcher.PoseTrust {
	@Shadow
	private boolean trustedNormals;

	@Override
	public boolean vesuvian$trustedNormals() {
		return trustedNormals;
	}
}
