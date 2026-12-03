package dev.vesuvian.config;

import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.vesuvian.Edition;
import dev.vesuvian.Vesuvian;
import dev.vesuvian.VulkanBootstrap;
import dev.vesuvian.backend.PackRenderer;
import dev.vesuvian.vk.VkContext;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceDriverProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceProperties2;

public final class SystemReport {
	private static String cpuName;

	private SystemReport() {
	}

	public static Path dir() {
		return FabricLoader.getInstance().getGameDir().resolve("vesuvian-reports");
	}

	public static Path write(String title, String extra) {
		String text = build(title, extra);
		try {
			Files.createDirectories(dir());
			Path file = dir().resolve(title.toLowerCase(Locale.ROOT).replace(' ', '-') + "-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")) + ".txt");
			Files.writeString(file, text, StandardCharsets.UTF_8);
			Vesuvian.LOG.info("Wrote {}", file.getFileName());
			return file;
		} catch (Exception e) {
			Vesuvian.LOG.warn("Could not write report", e);
			return null;
		}
	}

	public static void announce(String msg, Path file) {
		Minecraft mc = Minecraft.getInstance();
		AutoTune.status = file == null ? msg + " (could not save the file)" : msg + " Saved " + file.getFileName();
		if (mc.player == null) return;
		Component line = Component.literal(msg + " ");
		if (file != null) line = line.copy().append(Component.literal("[open " + file.getFileName() + "]")
				.withStyle(Style.EMPTY.withColor(ChatFormatting.AQUA).withUnderlined(true).withClickEvent(new ClickEvent.OpenFile(file))));
		mc.gui.getChat().addMessage(line);
	}

	public static String build(String title, String extra) {
		StringBuilder sb = new StringBuilder();
		Minecraft mc = Minecraft.getInstance();
		line(sb, "Vesuvian " + title);
		kv(sb, "Created", LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
		kv(sb, "Vesuvian", version("vesuvian") + (Edition.DEBUG ? " (debug edition)" : ""));
		kv(sb, "Minecraft", version("minecraft"));
		kv(sb, "Fabric Loader", version("fabricloader"));
		if (extra != null && !extra.isEmpty()) {
			section(sb, "Results");
			sb.append(extra);
		}

		section(sb, "System");
		kv(sb, "OS", System.getProperty("os.name") + " " + System.getProperty("os.version") + " (" + System.getProperty("os.arch") + ")");
		kv(sb, "CPU", cpu());
		kv(sb, "CPU threads", String.valueOf(Runtime.getRuntime().availableProcessors()));
		if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
			kv(sb, "RAM", mb(os.getTotalMemorySize()) + " total, " + mb(os.getFreeMemorySize()) + " free");
			kv(sb, "CPU load", String.format(Locale.ROOT, "%.0f%% system, %.0f%% Minecraft", Math.max(0, os.getCpuLoad()) * 100, Math.max(0, os.getProcessCpuLoad()) * 100));
		}
		Runtime rt = Runtime.getRuntime();
		kv(sb, "Java", System.getProperty("java.version") + " " + System.getProperty("java.vendor") + " (" + System.getProperty("java.vm.name") + ")");
		kv(sb, "Java heap", mb(rt.totalMemory() - rt.freeMemory()) + " used of " + mb(rt.maxMemory()));
		List<String> args = new ArrayList<>();
		for (String a : ManagementFactory.getRuntimeMXBean().getInputArguments()) if (a.startsWith("-X") && !a.contains(":\\") && !a.contains("/")) args.add(a);
		kv(sb, "JVM flags", args.isEmpty() ? "(none)" : String.join(" ", args));

		section(sb, "Graphics");
		kv(sb, "Renderer", VulkanBootstrap.active() ? "Vulkan (Vesuvian)" : "OpenGL (vanilla)" + (VesuvianConfig.get().useVulkan ? ", Vulkan failed to start - see latest.log" : ", Vulkan turned off"));
		try {
			var d = RenderSystem.getDevice();
			kv(sb, "Device", d.getRenderer());
			kv(sb, "Vendor", d.getVendor());
			kv(sb, "API", d.getVersion());
		} catch (RuntimeException ignored) {
		}
		if (VulkanBootstrap.active()) vulkan(sb, VulkanBootstrap.device().gfx.ctx);

		section(sb, "Display");
		Window w = mc.getWindow();
		kv(sb, "Window", w.getScreenWidth() + "x" + w.getScreenHeight() + ", framebuffer " + w.getWidth() + "x" + w.getHeight() + (w.isFullscreen() ? ", fullscreen" : ", windowed"));
		try {
			kv(sb, "Refresh rate", w.getRefreshRate() + " Hz");
		} catch (RuntimeException ignored) {
		}
		kv(sb, "GUI scale", String.valueOf(w.getGuiScale()));

		section(sb, "Game settings");
		Options o = mc.options;
		kv(sb, "Render distance", o.renderDistance().get() + " chunks");
		kv(sb, "Simulation distance", o.simulationDistance().get() + " chunks");
		kv(sb, "Max framerate", o.framerateLimit().get() >= 260 ? "unlimited" : String.valueOf(o.framerateLimit().get()));
		kv(sb, "VSync", String.valueOf(o.enableVsync().get()));
		kv(sb, "Mipmaps", String.valueOf(o.mipmapLevels().get()));
		kv(sb, "Texture filtering", String.valueOf(o.textureFiltering().get()));
		kv(sb, "Clouds", String.valueOf(o.cloudStatus().get()));
		kv(sb, "Particles", String.valueOf(o.particles().get()));
		kv(sb, "Entity distance", String.valueOf(o.entityDistanceScaling().get()));
		kv(sb, "Entity shadows", String.valueOf(o.entityShadows().get()));
		kv(sb, "Biome blend", String.valueOf(o.biomeBlendRadius().get()));
		kv(sb, "Resource packs", o.resourcePacks.isEmpty() ? "(none)" : String.join(", ", o.resourcePacks));
		String pack = VesuvianConfig.get().shaderPack;
		kv(sb, "Shader pack", pack == null || pack.isEmpty() ? "(none)" : pack + (PackRenderer.get() != null ? " (running)" : " (not running)"));
		if (mc.level != null) {
			kv(sb, "In world", mc.hasSingleplayerServer() ? "singleplayer" : "multiplayer");
			kv(sb, "Entities loaded", String.valueOf(mc.level.getEntityCount()));
			kv(sb, "Chunks loaded", String.valueOf(mc.level.getChunkSource().getLoadedChunksCount()));
		}

		section(sb, "Vesuvian settings");
		VesuvianConfig c = VesuvianConfig.get();
		VesuvianConfig defaults = new VesuvianConfig();
		for (Field f : VesuvianConfig.class.getFields()) {
			if (Modifier.isStatic(f.getModifiers())) continue;
			try {
				Object v = f.get(c), def = f.get(defaults);
				kv(sb, f.getName(), shown(v) + (String.valueOf(v).equals(String.valueOf(def)) ? "" : "   (changed, default " + shown(def) + ")"));
			} catch (IllegalAccessException ignored) {
			}
		}

		section(sb, "Mods");
		List<String> mods = new ArrayList<>();
		for (ModContainer m : FabricLoader.getInstance().getAllMods()) {
			if (m.getContainingMod().isPresent()) continue;
			String id = m.getMetadata().getId();
			if (id.equals("java")) continue;
			mods.add(id + " " + m.getMetadata().getVersion().getFriendlyString());
		}
		mods.sort(String::compareTo);
		for (String m : mods) sb.append("  ").append(m).append('\n');
		return sb.toString();
	}

	private static void vulkan(StringBuilder sb, VkContext ctx) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPhysicalDeviceDriverProperties driver = VkPhysicalDeviceDriverProperties.calloc(stack).sType$Default();
			VkPhysicalDeviceProperties2 p2 = VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(driver.address());
			vkGetPhysicalDeviceProperties2(ctx.physical, p2);
			VkPhysicalDeviceProperties p = p2.properties();
			kv(sb, "Device type", type(p.deviceType()));
			kv(sb, "Vendor ID", String.format(Locale.ROOT, "0x%04X, device ID 0x%04X", p.vendorID(), p.deviceID()));
			kv(sb, "Driver", driver.driverNameString() + " " + driver.driverInfoString());
			kv(sb, "Driver version", driverVersion(p.vendorID(), p.driverVersion()));
			kv(sb, "Vulkan API", VK_VERSION_MAJOR(p.apiVersion()) + "." + VK_VERSION_MINOR(p.apiVersion()) + "." + VK_VERSION_PATCH(p.apiVersion()));
			VkPhysicalDeviceMemoryProperties mem = VkPhysicalDeviceMemoryProperties.calloc(stack);
			vkGetPhysicalDeviceMemoryProperties(ctx.physical, mem);
			List<String> heaps = new ArrayList<>();
			for (int i = 0; i < mem.memoryHeapCount(); i++)
				heaps.add(mb(mem.memoryHeaps(i).size()) + ((mem.memoryHeaps(i).flags() & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0 ? " on GPU" : " shared"));
			kv(sb, "Memory heaps", String.join(", ", heaps));
			kv(sb, "Features", "mesh shaders " + ctx.meshShaders + ", memory budget " + ctx.memoryBudget + ", push descriptors " + ctx.pushDescriptors
					+ ", anisotropy " + ctx.anisotropy + " (max " + ctx.maxAnisotropy + "), logic op " + ctx.logicOp);
			kv(sb, "Limits", "max texture " + ctx.maxTextureSize + ", uniform alignment " + ctx.uniformAlignment + ", timestamp period " + ctx.timestampPeriod + " ns");
			kv(sb, "Validation", String.valueOf(ctx.validationActive));
			IntBuffer n = stack.mallocInt(1);
			vkEnumeratePhysicalDevices(ctx.instance, n, null);
			PointerBuffer all = stack.mallocPointer(n.get(0));
			vkEnumeratePhysicalDevices(ctx.instance, n, all);
			List<String> gpus = new ArrayList<>();
			for (int i = 0; i < n.get(0); i++) {
				VkPhysicalDeviceProperties q = VkPhysicalDeviceProperties.calloc(stack);
				vkGetPhysicalDeviceProperties(new VkPhysicalDevice(all.get(i), ctx.instance), q);
				gpus.add(q.deviceNameString() + " (" + type(q.deviceType()) + ", Vulkan " + VK_VERSION_MAJOR(q.apiVersion()) + "." + VK_VERSION_MINOR(q.apiVersion()) + ")"
						+ (all.get(i) == ctx.physical.address() ? " <- used" : ""));
			}
			kv(sb, "All GPUs", String.join("; ", gpus));
		} catch (RuntimeException e) {
			kv(sb, "Vulkan details", "unavailable: " + e);
		}
	}

	private static String type(int t) {
		return switch (t) {
			case VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU -> "dedicated";
			case VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU -> "integrated";
			case VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU -> "virtual";
			case VK_PHYSICAL_DEVICE_TYPE_CPU -> "software";
			default -> "other";
		};
	}

	private static String driverVersion(int vendor, int v) {
		if (vendor == 0x10DE) return ((v >>> 22) & 0x3FF) + "." + ((v >>> 14) & 0xFF) + "." + ((v >>> 6) & 0xFF) + "." + (v & 0x3F);
		if (vendor == 0x8086 && System.getProperty("os.name", "").startsWith("Windows")) return (v >>> 14) + "." + (v & 0x3FFF);
		return VK_VERSION_MAJOR(v) + "." + VK_VERSION_MINOR(v) + "." + VK_VERSION_PATCH(v);
	}

	private static String cpu() {
		if (cpuName != null) return cpuName;
		String name = null;
		String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		try {
			if (os.contains("win")) {
				String out = run("reg", "query", "HKLM\\HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0", "/v", "ProcessorNameString");
				int i = out.indexOf("REG_SZ");
				if (i >= 0) name = out.substring(i + 6).trim();
			} else if (os.contains("mac")) {
				name = run("sysctl", "-n", "machdep.cpu.brand_string").trim();
			} else {
				for (String l : Files.readAllLines(Path.of("/proc/cpuinfo"))) {
					if (l.startsWith("model name")) {
						name = l.substring(l.indexOf(':') + 1).trim();
						break;
					}
				}
			}
		} catch (Exception ignored) {
		}
		if (name == null || name.isEmpty()) name = System.getenv().getOrDefault("PROCESSOR_IDENTIFIER", "unknown");
		return cpuName = name;
	}

	private static String run(String... cmd) throws Exception {
		Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
		StringBuilder out = new StringBuilder();
		try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
			for (String l; (l = r.readLine()) != null; ) out.append(l).append('\n');
		}
		p.waitFor(3, TimeUnit.SECONDS);
		return out.toString();
	}

	private static String version(String id) {
		return FabricLoader.getInstance().getModContainer(id).map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("?");
	}

	private static String shown(Object v) {
		return v == null || String.valueOf(v).isEmpty() ? "(none)" : String.valueOf(v);
	}

	private static String mb(long bytes) {
		return (bytes >> 20) + " MB";
	}

	private static void line(StringBuilder sb, String s) {
		sb.append(s).append('\n').append("=".repeat(s.length())).append('\n');
	}

	private static void section(StringBuilder sb, String s) {
		sb.append('\n').append(s).append('\n').append("-".repeat(s.length())).append('\n');
	}

	private static void kv(StringBuilder sb, String k, String v) {
		sb.append(String.format(Locale.ROOT, "  %-22s %s%n", k, v));
	}
}
