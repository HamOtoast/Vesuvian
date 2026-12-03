package dev.vesuvian.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import dev.vesuvian.hud.HudCache;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.ToastManager;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.state.GuiRenderState;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public class GameRendererMixin {
	@Shadow
	@Final
	private GuiRenderState guiRenderState;
	@Unique
	private DeltaTracker vesuvian$delta;

	@Inject(method = "render", at = @At("HEAD"))
	private void vesuvian$begin(DeltaTracker delta, boolean renderLevel, CallbackInfo ci) {
		dev.vesuvian.vk.Prof.mark("frame setup");
		dev.vesuvian.config.Tuner.frame();
		dev.vesuvian.config.BenchRun.frame();
		if (dev.vesuvian.VulkanBootstrap.active()) dev.vesuvian.backend.PackRenderer.sync(dev.vesuvian.VulkanBootstrap.device());
		HudCache.beginFrame();
		vesuvian$delta = delta;
	}

	@WrapOperation(method = "renderLevel", at = @At(value = "INVOKE",
			target = "Lcom/mojang/blaze3d/systems/CommandEncoder;clearDepthTexture(Lcom/mojang/blaze3d/textures/GpuTexture;D)V"))
	private void vesuvian$handDepth(com.mojang.blaze3d.systems.CommandEncoder encoder, com.mojang.blaze3d.textures.GpuTexture texture, double depth, Operation<Void> original) {
		dev.vesuvian.vk.Prof.mark("hand");
		dev.vesuvian.backend.PackRenderer pr = dev.vesuvian.backend.PackRenderer.get();
		if (pr != null && pr.inLevel()) {
			pr.copyDepth2();
			pr.setPhase(dev.vesuvian.backend.PackRenderer.Phase.HAND);
			return;
		}
		original.call(encoder, texture, depth);
	}

	@Inject(method = "renderLevel", at = @At("TAIL"))
	private void vesuvian$endLevel(DeltaTracker delta, CallbackInfo ci) {
		dev.vesuvian.backend.PackRenderer pr = dev.vesuvian.backend.PackRenderer.get();
		if (pr != null) pr.endLevel();
		dev.vesuvian.vk.Prof.mark("gui & hud");
	}

	@WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lorg/joml/Matrix4f;mul(Lorg/joml/Matrix4fc;)Lorg/joml/Matrix4f;", ordinal = 0))
	private org.joml.Matrix4f vesuvian$pureProjection(org.joml.Matrix4f self, org.joml.Matrix4fc other, Operation<org.joml.Matrix4f> original) {
		dev.vesuvian.shaderpack.PackUniforms.PURE_PROJECTION.set(self);
		dev.vesuvian.shaderpack.PackUniforms.pureProjectionSet = true;
		return original.call(self, other);
	}

	@Unique
	private static void vesuvian$direct(Gui gui, GuiGraphics graphics, DeltaTracker delta) {
		GuiAccessor a = (GuiAccessor) gui;
		a.vesuvian$cameraOverlays(graphics, delta);
		a.vesuvian$crosshair(graphics, delta);
	}

	@WrapOperation(method = "render", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/gui/Gui;render(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V"))
	private void vesuvian$hud(Gui gui, GuiGraphics graphics, DeltaTracker delta, Operation<Void> original) {
		switch (HudCache.decide()) {
			case OFF -> original.call(gui, graphics, delta);
			case REUSE -> vesuvian$direct(gui, graphics, delta);
			case REDRAW -> {
				HudCache.setSkipDirect(true);
				try {
					original.call(gui, graphics, delta);
				} finally {
					HudCache.setSkipDirect(false);
				}
			}
		}
	}

	@WrapOperation(method = "render", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/gui/Gui;renderSavingIndicator(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V"))
	private void vesuvian$saving(Gui gui, GuiGraphics graphics, DeltaTracker delta, Operation<Void> original) {
		if (HudCache.mode() != HudCache.Mode.REUSE) original.call(gui, graphics, delta);
	}

	@WrapOperation(method = "render", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/gui/components/toasts/ToastManager;render(Lnet/minecraft/client/gui/GuiGraphics;)V"))
	private void vesuvian$toasts(ToastManager toasts, GuiGraphics graphics, Operation<Void> original) {
		if (HudCache.mode() != HudCache.Mode.REUSE) original.call(toasts, graphics);
	}

	@WrapOperation(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Gui;renderDebugOverlay(Lnet/minecraft/client/gui/GuiGraphics;)V"))
	private void vesuvian$debug(Gui gui, GuiGraphics graphics, Operation<Void> original) {
		if (HudCache.mode() != HudCache.Mode.REUSE) original.call(gui, graphics);
	}

	@WrapOperation(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Gui;renderDeferredSubtitles()V"))
	private void vesuvian$subtitles(Gui gui, Operation<Void> original) {
		if (HudCache.mode() != HudCache.Mode.REUSE) original.call(gui);
	}

	@WrapOperation(method = "render", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/gui/render/GuiRenderer;render(Lcom/mojang/blaze3d/buffers/GpuBufferSlice;)V"))
	private void vesuvian$draw(GuiRenderer renderer, GpuBufferSlice fog, Operation<Void> original) {
		HudCache.Mode mode = HudCache.mode();
		if (mode == HudCache.Mode.REDRAW) {
			HudCache.beginRedraw();
			try {
				original.call(renderer, fog);
			} finally {
				HudCache.endRedraw();
			}
			Minecraft mc = Minecraft.getInstance();
			vesuvian$direct(mc.gui, new GuiGraphics(mc, guiRenderState, 0, 0), vesuvian$delta);
		}
		original.call(renderer, fog);
		if (mode != HudCache.Mode.OFF) HudCache.composite();
	}
}
