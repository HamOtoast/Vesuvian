package dev.vesuvian;

import com.mojang.blaze3d.shaders.ShaderSource;
import dev.vesuvian.backend.VkGpuDevice;
import dev.vesuvian.terrain.TerrainRenderer;
import dev.vesuvian.vk.Gfx;
import dev.vesuvian.vk.VkContext;
import dev.vesuvian.vk.VkDebug;
import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;

public final class VulkanBootstrap {
	private static VkContext context;
	private static Gfx gfx;
	private static VkGpuDevice device;
	private static TerrainRenderer terrain;

	private VulkanBootstrap() {
	}

	public static long tryCreateWindow(int w, int h, CharSequence title, long monitor) {
		if (Boolean.getBoolean("vesuvian.disable") || !dev.vesuvian.config.VesuvianConfig.get().useVulkan) return 0;
		long window = 0;
		try {
			context = new VkContext();
			GLFW.glfwDefaultWindowHints();
			GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_NO_API);
			window = GLFW.glfwCreateWindow(w, h, title, monitor, 0);
			if (window == 0) throw new IllegalStateException("Could not create a Vulkan window");
			gfx = new Gfx(context, window, cacheDir());
			return window;
		} catch (Throwable t) {
			Vesuvian.LOG.error("Vulkan initialization failed; using vanilla OpenGL", t);
			gfx = null;
			if (context != null) context.destroy();
			context = null;
			if (window != 0) GLFW.glfwDestroyWindow(window);
			GLFW.glfwDefaultWindowHints();
			GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_OPENGL_API);
			GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_CREATION_API, GLFW.GLFW_NATIVE_CONTEXT_API);
			GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
			GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
			GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
			GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, 1);
			return 0;
		}
	}

	public static Path cacheDir() {
		return FabricLoader.getInstance().getGameDir().resolve("vesuvian-cache");
	}

	public static boolean active() {
		return gfx != null;
	}

	public static Gfx gfx() {
		return gfx;
	}

	public static VkGpuDevice device() {
		return device;
	}

	public static VkGpuDevice createDevice(ShaderSource shaders) {
		return device = new VkGpuDevice(gfx, cacheDir(), shaders);
	}

	public static TerrainRenderer terrain() {
		if (terrain == null) terrain = new TerrainRenderer(device);
		return terrain;
	}

	public static void shutdown() {
		if (gfx == null) return;
		Gfx g = gfx;
		gfx = null;
		g.drain();
		dev.vesuvian.backend.PackRenderer.disable();
		if (terrain != null) terrain.destroy();
		dev.vesuvian.entity.InstanceBatcher.destroy();
		if (device != null) device.close();
		g.closeLive();
		g.destroy();
		context.destroy();
		Vesuvian.LOG.info("Vulkan shut down, validation errors={} warnings={}", VkDebug.ERRORS.get(), VkDebug.WARNINGS.get());
	}
}
