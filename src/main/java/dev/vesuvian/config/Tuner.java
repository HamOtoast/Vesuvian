package dev.vesuvian.config;

import dev.vesuvian.Vesuvian;
import dev.vesuvian.VulkanBootstrap;
import dev.vesuvian.backend.PackRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

public final class Tuner {
	private record Knob(String name, Predicate<VesuvianConfig> get, BiConsumer<VesuvianConfig, Boolean> set, boolean packOnly) {
	}

	private static final List<Knob> ALL = List.of(
			new Knob("Occlusion culling", c -> c.occlusionCulling, (c, v) -> c.occlusionCulling = v, false),
			new Knob("Face culling", c -> c.faceCulling, (c, v) -> c.faceCulling = v, false),
			new Knob("Sky after terrain", c -> c.skyAfterTerrain, (c, v) -> c.skyAfterTerrain = v, false),
			new Knob("Shader depth pass", c -> c.packDepthPrepass, (c, v) -> c.packDepthPrepass = v, true),
			new Knob("GPU models", c -> c.gpuModels, (c, v) -> c.gpuModels = v, false),
			new Knob("Hide behind terrain", c -> c.entityOcclusion, (c, v) -> c.entityOcclusion = v, false),
			new Knob("Shader mobs once", c -> c.packEntityReplay, (c, v) -> c.packEntityReplay = v, true));
	private static final int ROUNDS = 6;
	private static final long WINDOW = 300_000_000L, WARM = 60_000_000L;
	private static final float SWEEP = 60f, PITCH = 8f;

	private static boolean running;
	private static List<Knob> knobs;
	private static boolean[] original, tuned;
	private static int knob, round, side, frames;
	private static long last, sum, windowStart;
	private static final double[][] times = new double[ROUNDS][2];
	private static float yaw, pitch;
	private static boolean vsync;
	private static int limit;

	private Tuner() {
	}

	public static boolean running() {
		return running;
	}

	public static String start() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.level == null) return AutoTune.status = "Join a world first, then tune.";
		if (!VulkanBootstrap.active()) return AutoTune.status = "Tuning needs the Vulkan renderer.";
		if (BenchRun.running()) return AutoTune.status = "The benchmark is running.";
		boolean pack = PackRenderer.get() != null;
		knobs = new ArrayList<>();
		for (Knob k : ALL) if (pack || !k.packOnly()) knobs.add(k);
		VesuvianConfig c = VesuvianConfig.get();
		original = new boolean[knobs.size()];
		for (int i = 0; i < original.length; i++) original[i] = knobs.get(i).get().test(c);
		tuned = original.clone();
		yaw = mc.player.getYRot();
		pitch = mc.player.getXRot();
		Options o = mc.options;
		vsync = o.enableVsync().get();
		limit = o.framerateLimit().get();
		o.enableVsync().set(false);
		o.framerateLimit().set(260);
		knob = round = side = frames = 0;
		sum = 0;
		last = windowStart = System.nanoTime();
		running = true;
		mc.setScreen(null);
		configure();
		return AutoTune.status = "Tuning...";
	}

	public static void frame() {
		if (!running) return;
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.level == null || mc.screen != null) {
			finish(false, "Tuning stopped. Settings are unchanged.");
			return;
		}
		long now = System.nanoTime();
		if (now - windowStart > WARM) {
			sum += now - last;
			frames++;
		}
		last = now;
		if (now - windowStart >= WINDOW && frames > 0) {
			times[round][current()] = sum / (double) frames;
			sum = 0;
			frames = 0;
			windowStart = now;
			if (!advance()) return;
			configure();
		}
		float y = yaw + round * SWEEP + SWEEP * Math.min(1f, (now - windowStart) / (float) WINDOW);
		mc.player.setYRot(y);
		mc.player.yRotO = y;
		mc.player.setXRot(PITCH);
		mc.player.xRotO = PITCH;
	}

	private static int current() {
		return round % 2 == 0 ? side : 1 - side;
	}

	private static boolean advance() {
		if (++side < 2) return true;
		side = 0;
		if (++round < ROUNDS) return true;
		round = 0;
		if (knob < knobs.size()) {
			if (faster()) tuned[knob] = !tuned[knob];
			knob++;
			return true;
		}
		verify();
		return false;
	}

	private static boolean faster() {
		double[] ratio = new double[ROUNDS];
		int wins = 0;
		for (int r = 0; r < ROUNDS; r++) {
			ratio[r] = times[r][1] / times[r][0];
			if (ratio[r] < 1) wins++;
		}
		Arrays.sort(ratio);
		double median = (ratio[ROUNDS / 2 - 1] + ratio[ROUNDS / 2]) / 2;
		return median < 0.97 && wins >= ROUNDS - 1;
	}

	private static void configure() {
		VesuvianConfig c = VesuvianConfig.get();
		int s = current();
		if (knob < knobs.size()) {
			for (int i = 0; i < knobs.size(); i++) knobs.get(i).set().accept(c, tuned[i]);
			if (s == 1) knobs.get(knob).set().accept(c, !tuned[knob]);
			if (round == 0 && side == 0) progress((knob + 1) + "/" + (knobs.size() + 1) + ": " + knobs.get(knob).name());
		} else {
			boolean[] v = s == 0 ? original : tuned;
			for (int i = 0; i < knobs.size(); i++) knobs.get(i).set().accept(c, v[i]);
			if (round == 0 && side == 0) progress((knobs.size() + 1) + "/" + (knobs.size() + 1) + ": checking the result");
		}
	}

	private static void progress(String what) {
		Minecraft.getInstance().gui.setOverlayMessage(Component.literal("Tuning " + what + "  (Esc to stop)"), false);
	}

	private static void verify() {
		double before = 0, after = 0;
		for (double[] t : times) {
			before += t[0];
			after += t[1];
		}
		before /= ROUNDS;
		after /= ROUNDS;
		List<String> changed = new ArrayList<>();
		for (int i = 0; i < knobs.size(); i++) if (tuned[i] != original[i]) changed.add(knobs.get(i).name() + (tuned[i] ? " on" : " off"));
		String msg;
		if (changed.isEmpty()) {
			msg = String.format(Locale.ROOT, "Tuned: your settings are already the fastest here (%.0f FPS).", 1e9 / before);
			finish(false, msg);
		} else if (after < before * 0.99) {
			msg = String.format(Locale.ROOT, "Tuned: %.0f -> %.0f FPS. Changed: %s.", 1e9 / before, 1e9 / after, String.join(", ", changed));
			finish(true, msg);
		} else {
			msg = String.format(Locale.ROOT, "Tuned: no change was faster overall (%.0f FPS). Settings are unchanged.", 1e9 / before);
			finish(false, msg);
		}
	}

	private static void finish(boolean keep, String msg) {
		running = false;
		Minecraft mc = Minecraft.getInstance();
		VesuvianConfig c = VesuvianConfig.get();
		boolean[] v = keep ? tuned : original;
		for (int i = 0; i < knobs.size(); i++) knobs.get(i).set().accept(c, v[i]);
		c.save();
		mc.options.enableVsync().set(vsync);
		mc.options.framerateLimit().set(limit);
		mc.options.save();
		if (mc.player != null) {
			mc.player.setYRot(yaw);
			mc.player.yRotO = yaw;
			mc.player.setXRot(pitch);
			mc.player.xRotO = pitch;
			mc.gui.setOverlayMessage(Component.literal(msg), false);
			mc.gui.getChat().addMessage(Component.literal(msg));
		}
		AutoTune.status = msg;
		Vesuvian.LOG.info(msg);
	}
}
