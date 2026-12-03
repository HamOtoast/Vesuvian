package dev.vesuvian.mixin;

import dev.vesuvian.entity.EntityCache;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

import java.util.ArrayList;

@Mixin(EntityRenderState.class)
public class EntityRenderStateMixin implements EntityCache.Poses {
	@Unique
	private ArrayList<EntityCache.Pose> vesuvian$poses;

	@Override
	public ArrayList<EntityCache.Pose> vesuvian$poses() {
		return vesuvian$poses;
	}

	@Override
	public void vesuvian$setPoses(ArrayList<EntityCache.Pose> poses) {
		vesuvian$poses = poses;
	}
}
