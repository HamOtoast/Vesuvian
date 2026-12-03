package dev.vesuvian.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import dev.vesuvian.entity.InstanceBatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(BufferBuilder.class)
public class BufferBuilderMixin implements InstanceBatcher.Target {
	@Unique
	private InstanceBatcher.Batch vesuvian$batch;

	@Override
	public InstanceBatcher.Batch vesuvian$batch() {
		return vesuvian$batch;
	}

	@Override
	public void vesuvian$setBatch(InstanceBatcher.Batch batch) {
		vesuvian$batch = batch;
	}
}
