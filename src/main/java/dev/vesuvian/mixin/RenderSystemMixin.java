package dev.vesuvian.mixin;

import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.SamplerCache;
import dev.vesuvian.VulkanBootstrap;
import net.minecraft.client.renderer.DynamicUniforms;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RenderSystem.class)
public class RenderSystemMixin {
	@Shadow
	private static GpuDevice DEVICE;
	@Shadow
	private static String apiDescription;
	@Shadow
	private static DynamicUniforms dynamicUniforms;
	@Shadow
	@Final
	private static SamplerCache samplerCache;

	@Inject(method = "initRenderer", at = @At("HEAD"), cancellable = true)
	private static void vesuvian$init(long window, int verbosity, boolean sync, ShaderSource shaders, boolean labels, CallbackInfo ci) {
		if (!VulkanBootstrap.active()) return;
		DEVICE = VulkanBootstrap.createDevice(shaders);
		apiDescription = DEVICE.getImplementationInformation();
		dynamicUniforms = new DynamicUniforms();
		samplerCache.initialize();
		ci.cancel();
	}

	@Redirect(method = "flipFrame", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V", remap = false))
	private static void vesuvian$present(long window) {
		if (VulkanBootstrap.active()) VulkanBootstrap.device().encoder.swap();
		else GLFW.glfwSwapBuffers(window);
	}
}
