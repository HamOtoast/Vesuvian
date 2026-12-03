package dev.vesuvian.mixin;

import dev.vesuvian.VulkanBootstrap;
import dev.vesuvian.config.VesuvianConfig;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.level.block.entity.BedBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockEntityRenderDispatcher.class)
public class BlockEntityRenderDispatcherMixin {
	@Shadow
	private Vec3 cameraPos;

	@Inject(method = "tryExtractRenderState", at = @At("HEAD"), cancellable = true)
	private void vesuvian$occluded(BlockEntity be, float partial, ModelFeatureRenderer.CrumblingOverlay crumbling, CallbackInfoReturnable<BlockEntityRenderState> cir) {
		if (!VulkanBootstrap.active() || !VesuvianConfig.get().entityOcclusion) return;
		if (!(be instanceof ChestBlockEntity || be instanceof EnderChestBlockEntity || be instanceof SignBlockEntity
				|| be instanceof ShulkerBoxBlockEntity || be instanceof BedBlockEntity)) return;
		if (VulkanBootstrap.terrain().readback.hidden(new AABB(be.getBlockPos()).inflate(1.0), cameraPos)) cir.setReturnValue(null);
	}
}
