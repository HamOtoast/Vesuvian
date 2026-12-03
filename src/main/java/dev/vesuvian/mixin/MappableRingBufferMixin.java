package dev.vesuvian.mixin;

import net.minecraft.client.renderer.MappableRingBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

@Mixin(MappableRingBuffer.class)
public class MappableRingBufferMixin {
	@ModifyConstant(method = {"<init>", "rotate", "close"}, constant = @Constant(intValue = 3))
	private int vesuvian$buffers(int three) {
		return 6;
	}
}
