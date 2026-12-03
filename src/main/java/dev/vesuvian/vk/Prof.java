package dev.vesuvian.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.vkResetQueryPool;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK13.vkCmdWriteTimestamp2;

public final class Prof {
	public static final boolean ON = Boolean.getBoolean("vesuvian.profile") || dev.vesuvian.Edition.DEBUG && dev.vesuvian.config.VesuvianConfig.get().profiler;
	private static final int MAX = 96;
	private static Gfx gfx;
	private static final Map<String, Integer> ids = new HashMap<>();
	private static final List<String> names = new ArrayList<>();
	private static double[] cpu = new double[64], gpu = new double[64];
	private static long frames;
	private static int cpuAt = -1;
	private static long cpuSince;
	private static final long[] pools = new long[Gfx.FRAMES];
	private static final int[][] slotIds = new int[Gfx.FRAMES][MAX];
	private static final int[] slotCount = new int[Gfx.FRAMES];

	private Prof() {
	}

	static void init(Gfx g) {
		if (!ON) return;
		gfx = g;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer lp = stack.mallocLong(1);
			for (int i = 0; i < pools.length; i++) {
				check(vkCreateQueryPool(g.ctx.device, VkQueryPoolCreateInfo.calloc(stack).sType$Default().queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(MAX), null, lp), "profiler pool");
				pools[i] = lp.get(0);
				vkResetQueryPool(g.ctx.device, pools[i], 0, MAX);
			}
		}
	}

	private static int id(String name) {
		Integer i = ids.get(name);
		if (i != null) return i;
		int n = names.size();
		ids.put(name, n);
		names.add(name);
		if (n >= cpu.length) {
			cpu = java.util.Arrays.copyOf(cpu, n * 2);
			gpu = java.util.Arrays.copyOf(gpu, n * 2);
		}
		return n;
	}

	public static void mark(String name) {
		if (!ON) return;
		cpu(name);
		gpu(name);
	}

	public static void cpu(String name) {
		if (!ON) return;
		long now = System.nanoTime();
		if (cpuAt >= 0) cpu[cpuAt] += now - cpuSince;
		cpuAt = id(name);
		cpuSince = now;
	}

	public static void gpu(String name) {
		if (!ON || gfx == null) return;
		int s = gfx.frameSlot();
		int n = slotCount[s];
		if (n >= MAX) return;
		gfx.endRendering.run();
		vkCmdWriteTimestamp2(gfx.cmd(), VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, pools[s], n);
		slotIds[s][n] = id(name);
		slotCount[s] = n + 1;
	}

	static void collect(int slot) {
		if (!ON || gfx == null) return;
		int n = slotCount[slot];
		if (n > 1) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				LongBuffer t = stack.mallocLong(n);
				if (vkGetQueryPoolResults(gfx.ctx.device, pools[slot], 0, n, t, 8, VK_QUERY_RESULT_64_BIT) == VK_SUCCESS) {
					double period = gfx.ctx.timestampPeriod;
					for (int i = 0; i < n - 1; i++) gpu[slotIds[slot][i]] += (t.get(i + 1) - t.get(i)) * period;
					frames++;
				}
			}
		}
		if (n > 0) vkResetQueryPool(gfx.ctx.device, pools[slot], 0, MAX);
		slotCount[slot] = 0;
	}

	public static void reset() {
		java.util.Arrays.fill(cpu, 0);
		java.util.Arrays.fill(gpu, 0);
		frames = 0;
	}

	public static String table() {
		if (!ON || frames == 0) return "";
		Integer[] order = new Integer[names.size()];
		for (int i = 0; i < order.length; i++) order[i] = i;
		java.util.Arrays.sort(order, (a, b) -> Double.compare(cpu[b] + gpu[b], cpu[a] + gpu[a]));
		StringBuilder sb = new StringBuilder();
		double ct = 0, gt = 0;
		for (Integer i : order) {
			double c = cpu[i] / frames / 1e6, g = gpu[i] / frames / 1e6;
			if (c < 0.0005 && g < 0.0005) continue;
			ct += c;
			gt += g;
			sb.append(String.format(Locale.ROOT, "    %-40s cpu %7.3f ms   gpu %7.3f ms%n", names.get(i), c, g));
		}
		sb.append(String.format(Locale.ROOT, "    %-40s cpu %7.3f ms   gpu %7.3f ms%n", "total", ct, gt));
		return sb.toString();
	}

	public static String report() {
		if (!ON || frames == 0) return "";
		Integer[] order = new Integer[names.size()];
		for (int i = 0; i < order.length; i++) order[i] = i;
		java.util.Arrays.sort(order, (a, b) -> Double.compare(cpu[b] + gpu[b], cpu[a] + gpu[a]));
		StringBuilder sb = new StringBuilder("[");
		double ct = 0, gt = 0;
		for (Integer i : order) {
			double c = cpu[i] / frames / 1e6, g = gpu[i] / frames / 1e6;
			if (c < 0.0005 && g < 0.0005) continue;
			ct += c;
			gt += g;
			if (sb.length() > 1) sb.append(',');
			sb.append(String.format(Locale.ROOT, "{\"part\":\"%s\",\"cpuMs\":%.4f,\"gpuMs\":%.4f}", names.get(i), c, g));
		}
		sb.append(']');
		return String.format(Locale.ROOT, "\"cpuTotalMs\":%.4f,\"gpuTotalMs\":%.4f,\"parts\":%s", ct, gt, sb);
	}
}
