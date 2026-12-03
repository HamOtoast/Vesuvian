package dev.vesuvian.mixin;

import dev.vesuvian.VulkanBootstrap;
import dev.vesuvian.config.VesuvianConfig;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityRenderDispatcher.class)
public class EntityRenderDispatcherMixin {
	@Inject(method = "shouldRender", at = @At("RETURN"), cancellable = true)
	private void vesuvian$occluded(Entity entity, Frustum frustum, double x, double y, double z, CallbackInfoReturnable<Boolean> cir) {
		if (!cir.getReturnValue() || !VulkanBootstrap.active() || !VesuvianConfig.get().entityOcclusion) return;
		if (VulkanBootstrap.terrain().readback.hidden(entity.getBoundingBox().inflate(0.5), new Vec3(x, y, z)) && vesuvian$cullable(entity)) cir.setReturnValue(false);
	}

	@Unique
	private static boolean vesuvian$cullable(Entity e) {
		if (e instanceof Player || e instanceof Guardian || e.isCurrentlyGlowing() || e.hasCustomName() || e.isPassenger() || e.isVehicle()) return false;
		if (e instanceof Mob m) return !m.isLeashed();
		return e instanceof LivingEntity || e instanceof ItemEntity || e instanceof ItemFrame || e instanceof Animal;
	}
}
