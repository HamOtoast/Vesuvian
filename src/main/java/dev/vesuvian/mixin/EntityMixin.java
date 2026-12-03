package dev.vesuvian.mixin;

import dev.vesuvian.entity.EntityCache;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(Entity.class)
public class EntityMixin implements EntityCache.Holder {
	@Unique
	private EntityRenderState vesuvian$state;
	@Unique
	private long vesuvian$stateTime;

	@Override
	public EntityRenderState vesuvian$state() {
		return vesuvian$state;
	}

	@Override
	public long vesuvian$stateTime() {
		return vesuvian$stateTime;
	}

	@Override
	public void vesuvian$setState(EntityRenderState state, long time) {
		vesuvian$state = state;
		vesuvian$stateTime = time;
	}
}
