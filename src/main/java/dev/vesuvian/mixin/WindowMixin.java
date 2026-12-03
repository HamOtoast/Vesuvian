package dev.vesuvian.mixin;

import com.mojang.blaze3d.platform.Window;
import dev.vesuvian.VulkanBootstrap;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Window.class)
public class WindowMixin {
	@Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J", remap = false))
	private long vesuvian$createWindow(int w, int h, CharSequence title, long monitor, long share) {
		long window = VulkanBootstrap.tryCreateWindow(w, h, title, monitor);
		return window != 0 ? window : GLFW.glfwCreateWindow(w, h, title, monitor, share);
	}

	@Redirect(method = "updateVsync", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapInterval(I)V", remap = false))
	private void vesuvian$vsync(int interval) {
		if (VulkanBootstrap.active()) VulkanBootstrap.gfx().setVsync(interval != 0);
		else GLFW.glfwSwapInterval(interval);
	}

	@Inject(method = "close", at = @At("HEAD"))
	private void vesuvian$close(CallbackInfo ci) {
		VulkanBootstrap.shutdown();
	}
}
