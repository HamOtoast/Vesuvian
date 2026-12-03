package dev.vesuvian.config;

import dev.vesuvian.vk.Prof;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

public final class BenchRun {
	private record Phase(String name, double seconds, float degreesPerSecond, boolean recorded) {
	}

	private static final Phase[] PHASES = {
			new Phase("Warm-up", 3, 0, false),
			new Phase("Standing still", 10, 0, true),
			new Phase("Turning slowly", 12, 30, true),
			new Phase("Turning fast", 6, 120, true)};

	private static boolean running;
	private static int phase, count;
	private static long phaseStart, last, runStart;
	private static final long[] frames = new long[400_000];
	private static float yaw, pitch, lookPitch;
	private static boolean vsync;
	private static int limit;
	private static final StringBuilder results = new StringBuilder();
	private static double headline, headlineLow;

	private BenchRun() {
	}

	public static boolean running() {
		return running;
	}

	public static String start() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.level == null) return AutoTune.status = "Join a world first, then run the benchmark.";
		if (Tuner.running()) return AutoTune.status = "Tuning is running.";
		yaw = mc.player.getYRot();
		pitch = mc.player.getXRot();
		lookPitch = Math.clamp(pitch, -30f, 30f);
		vsync = mc.options.enableVsync().get();
		limit = mc.options.framerateLimit().get();
		mc.options.enableVsync().set(false);
		mc.options.framerateLimit().set(260);
		results.setLength(0);
		results.append(String.format(Locale.ROOT, "  Run with VSync off and no FPS cap (restored afterwards). View turns from yaw %.0f, pitch %.0f.%n", yaw, lookPitch));
		headline = headlineLow = 0;
		phase = 0;
		count = 0;
		running = true;
		mc.setScreen(null);
		last = phaseStart = runStart = System.nanoTime();
		progress();
		return AutoTune.status = "Benchmark running...";
	}

	public static void frame() {
		if (!running) return;
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.level == null || mc.screen != null) {
			restore();
			SystemReport.announce("Benchmark stopped.", null);
			AutoTune.status = "Benchmark stopped.";
			return;
		}
		long now = System.nanoTime();
		Phase p = PHASES[phase];
		if (p.recorded() && count < frames.length) frames[count++] = now - last;
		last = now;
		double t = (now - phaseStart) / 1e9;
		if (t >= p.seconds()) {
			if (p.recorded()) summarize(p, t);
			if (++phase == PHASES.length) {
				finish();
				return;
			}
			phaseStart = now;
			count = 0;
			Prof.reset();
			progress();
			t = 0;
		}
		float y = yaw + (float) (PHASES[phase].degreesPerSecond() * t);
		mc.player.setYRot(y);
		mc.player.yRotO = y;
		mc.player.setXRot(lookPitch);
		mc.player.xRotO = lookPitch;
	}

	private static void progress() {
		Minecraft.getInstance().gui.setOverlayMessage(Component.literal("Benchmark " + phase + "/" + (PHASES.length - 1) + ": " + PHASES[phase].name() + "  (Esc to stop)"), false);
	}

	private static void summarize(Phase p, double seconds) {
		long[] f = Arrays.copyOf(frames, count);
		Arrays.sort(f);
		int n = f.length;
		if (n == 0) return;
		double avgFps = n / seconds;
		double low1 = 1e9 / mean(f, n - Math.max(1, n / 100), n), low01 = 1e9 / mean(f, n - Math.max(1, n / 1000), n);
		int stutters = 0;
		for (long v : f) if (v > 50_000_000L) stutters++;
		if (p.name().equals("Standing still") || headline == 0) {
			headline = avgFps;
			headlineLow = low1;
		}
		results.append(String.format(Locale.ROOT, "%n  %s (%.1f s, %d frames)%n", p.name(), seconds, n));
		results.append(String.format(Locale.ROOT, "    Average           %8.1f FPS%n", avgFps));
		results.append(String.format(Locale.ROOT, "    1%% low            %8.1f FPS%n", low1));
		results.append(String.format(Locale.ROOT, "    0.1%% low          %8.1f FPS%n", low01));
		results.append(String.format(Locale.ROOT, "    Median frame      %8.2f ms%n", f[n / 2] / 1e6));
		results.append(String.format(Locale.ROOT, "    99th pct frame    %8.2f ms%n", f[Math.min(n - 1, n * 99 / 100)] / 1e6));
		results.append(String.format(Locale.ROOT, "    Slowest frame     %8.2f ms%n", f[n - 1] / 1e6));
		results.append(String.format(Locale.ROOT, "    Frames over 50 ms %8d%n", stutters));
		String table = Prof.table();
		if (!table.isEmpty()) results.append("    Time per frame by part:\n").append(table);
		else results.append("    (Turn on the Profiler in the Debug page and restart for a per-part breakdown.)\n");
	}

	private static double mean(long[] f, int from, int to) {
		double s = 0;
		for (int i = from; i < to; i++) s += f[i];
		return s / Math.max(1, to - from);
	}

	private static void finish() {
		restore();
		String msg = String.format(Locale.ROOT, "Benchmark: %.0f FPS standing still (1%% low %.0f).", headline, headlineLow);
		Path file = SystemReport.write("benchmark", results.toString());
		SystemReport.announce(msg, file);
	}

	private static void restore() {
		running = false;
		Minecraft mc = Minecraft.getInstance();
		mc.options.enableVsync().set(vsync);
		mc.options.framerateLimit().set(limit);
		if (mc.player != null) {
			mc.player.setYRot(yaw);
			mc.player.yRotO = yaw;
			mc.player.setXRot(pitch);
			mc.player.xRotO = pitch;
		}
	}
}
