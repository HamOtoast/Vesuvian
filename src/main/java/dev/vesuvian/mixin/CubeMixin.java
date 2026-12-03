package dev.vesuvian.mixin;

import dev.vesuvian.entity.InstanceBatcher;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(ModelPart.Cube.class)
public class CubeMixin implements InstanceBatcher.CubeId {
	@Unique
	private int vesuvian$id;

	@Override
	public int vesuvian$id() {
		return vesuvian$id;
	}

	@Override
	public void vesuvian$setId(int id) {
		vesuvian$id = id;
	}
}
