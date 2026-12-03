package dev.vesuvian.config;

import dev.vesuvian.Vesuvian;
import dev.vesuvian.VulkanBootstrap;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.server.level.ParticleStatus;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

import java.util.Locale;

import static org.lwjgl.vulkan.VK10.*;

public final class AutoTune {
	public record Hardware(String gpu, int vendor, boolean discrete, long vramMb, int cores, long heapMb, int refresh, int tier) {
	}

	private AutoTune() {
	}

	public static String status = "";

	public static Hardware detect() {
		String name = "unknown";
		int vendor = 0;
		boolean discrete = false;
		long vram = 0;
		if (VulkanBootstrap.active()) {
			var ctx = VulkanBootstrap.device().gfx.ctx;
			name = ctx.deviceName;
			vendor = ctx.vendorId;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
				vkGetPhysicalDeviceProperties(ctx.physical, props);
				discrete = props.deviceType() == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU;
				VkPhysicalDeviceMemoryProperties mem = VkPhysicalDeviceMemoryProperties.calloc(stack);
				vkGetPhysicalDeviceMemoryProperties(ctx.physical, mem);
				for (int i = 0; i < mem.memoryHeapCount(); i++) {
					if ((mem.memoryHeaps(i).flags() & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0) vram = Math.max(vram, mem.memoryHeaps(i).size() >> 20);
				}
			}
		}
		int cores = Runtime.getRuntime().availableProcessors();
		long heap = Runtime.getRuntime().maxMemory() >> 20;
		int refresh = 60;
		try {
			refresh = Math.max(30, Minecraft.getInstance().getWindow().getRefreshRate());
		} catch (RuntimeException ignored) {
		}
		String n = name.toLowerCase(Locale.ROOT);
		int tier;
		if (!discrete) tier = 0;
		else if (vram < 3500) tier = 1;
		else if (vram < 7500) tier = 2;
		else tier = 3;
		if (discrete && (n.matches(".*rtx ?(40|50)\\d\\d.*") || n.matches(".*rx ?(7[89]|9[0-9])\\d\\d.*") || n.contains("rtx 3080") || n.contains("rtx 3090"))) tier = 4;
		if (cores <= 4) tier = Math.min(tier, 1);
		else if (cores <= 6) tier = Math.min(tier, 3);
		return new Hardware(name, vendor, discrete, vram, cores, heap, refresh, tier);
	}

	public static String apply() {
		Hardware h = detect();
		Minecraft mc = Minecraft.getInstance();
		Options o = mc.options;
		VesuvianConfig c = VesuvianConfig.get();
		boolean shaders = c.shaderPack != null && !c.shaderPack.isEmpty();
		int t = h.tier();
		o.simulationDistance().set(Math.clamp(h.cores() <= 4 ? 5 : h.cores() <= 8 ? 8 : 10, 5, 32));
		o.entityDistanceScaling().set(t == 0 ? 0.75 : t >= 3 ? 1.25 : 1.0);
		o.cloudStatus().set(t == 0 ? CloudStatus.FAST : CloudStatus.FANCY);
		o.particles().set(t == 0 ? ParticleStatus.DECREASED : ParticleStatus.ALL);
		o.biomeBlendRadius().set(t == 0 ? 1 : t == 1 ? 2 : 3);
		o.mipmapLevels().set(4);
		o.enableVsync().set(false);
		o.framerateLimit().set(260);
		c.workerThreads = 0;
		c.queuedFrames = 2;
		c.presentThread = true;
		c.occlusionCulling = true;
		c.faceCulling = true;
		c.reuseWhenStill = true;
		c.skyAfterTerrain = true;
		c.animateOnlyVisible = true;
		c.gpuModels = true;
		c.entityOcclusion = true;
		c.limitDistantMobs = true;
		c.limitStart = h.cores() <= 4 ? 8 : 12;
		c.occlusionRefreshMs = h.cores() <= 4 ? 8 : 4;
		c.hudCacheMode = 1;
		c.autoTuned = true;
		c.save();
		o.save();
		mc.levelRenderer.allChanged();
		String s = String.format(Locale.ROOT, "%s (%s, %d MB VRAM), %d CPU threads, %d MB Java heap: tier %d, render distance kept at %d",
				h.gpu(), h.discrete() ? "dedicated" : "integrated", h.vramMb(), h.cores(), h.heapMb(), t, o.renderDistance().get());
		Vesuvian.LOG.info("Auto-optimise: {}", s);
		status = s;
		return s;
	}
}
