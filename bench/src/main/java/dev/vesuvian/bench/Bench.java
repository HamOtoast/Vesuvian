package dev.vesuvian.bench;

import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class Bench implements ClientModInitializer {
	private static final Logger LOG = LoggerFactory.getLogger("Bench");
	private static final String RENDERER = System.getProperty("bench.renderer", "unknown");
	private static final String MODE = System.getProperty("bench.mode", "perf");
	private static final Path OUT = Path.of(System.getProperty("bench.out", "bench-results"));
	private static final String WORLD = "benchworld";
	private static final long SEED = 8675309L;
	private static final double X0 = 0.5, Z0 = 0.5, FLY_Y = 120, SPEED = 24;
	private static final double ARENA_X = -400.5, ARENA_Y = 201, ARENA_Z = 0.5;

	private interface Step {
		boolean run();
	}

	private static final List<Step> steps = new ArrayList<>();
	private static int at;
	private static boolean started;
	private static long stepStart;
	private static boolean stepBegan;
	private static final long[] samples = new long[2_000_000];
	public static long tickNanos;
	private static final long[] ticks = new long[2_000_000];
	private static final int[] gcs = new int[2_000_000];
	private static long lastGc;

	private static final List<java.lang.management.GarbageCollectorMXBean> GC = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans();

	private static long gcMillis() {
		long t = 0;
		for (int i = 0; i < GC.size(); i++) t += GC.get(i).getCollectionTime();
		return t;
	}

	private static void explain(String name) {
		int n = sampleCount;
		Integer[] order = new Integer[n];
		for (int i = 0; i < n; i++) order[i] = i;
		Arrays.sort(order, (a, b) -> Long.compare(samples[b], samples[a]));
		int worst = Math.max(1, n / 100), withTick = 0, afterTick = 0, withGc = 0, other = 0;
		double tickMs = 0, otherMs = 0;
		for (int k = 0; k < worst; k++) {
			int i = order[k];
			if (gcs[i] > 0) withGc++;
			else if (ticks[i] > 0) {
				withTick++;
				tickMs += ticks[i] / 1e6;
			} else if (i > 0 && ticks[i - 1] > 0 || i > 1 && ticks[i - 2] > 0) afterTick++;
			else {
				other++;
				otherMs += samples[i] / 1e6;
			}
		}
		double tf = 0, tt = 0, nf = 0;
		int tc = 0, nc = 0;
		for (int i = 0; i < n; i++) {
			if (ticks[i] > 0) {
				tf += samples[i] / 1e6;
				tt += ticks[i] / 1e6;
				tc++;
			} else {
				nf += samples[i] / 1e6;
				nc++;
			}
		}
		LOG.info("[bench] WHY {} {}: slowest {} = gc {}, tick {} (tick {} ms), within 2 after tick {}, other {} (avg {} ms) | tick frames {} avg {} ms (tick part {} ms), others avg {} ms",
				RENDERER, name, worst, withGc, withTick, f(tickMs / Math.max(1, withTick)), afterTick, other, f(otherMs / Math.max(1, other)),
				tc, f(tf / Math.max(1, tc)), f(tt / Math.max(1, tc)), f(nf / Math.max(1, nc)));
	}

	private static String f(double d) {
		return String.format(Locale.ROOT, "%.3f", d);
	}

	private static int sampleCount;
	private static long lastFrame;
	private static boolean recording;
	private static double camX, camY, camZ;
	private static float yaw, pitch;
	private static boolean pin;

	@Override
	public void onInitializeClient() {
	}

	private static Minecraft mc() {
		return Minecraft.getInstance();
	}

	private static boolean busy;

	public static void frame() {
		if (busy) return;
		busy = true;
		try {
			frame0();
		} finally {
			busy = false;
		}
	}

	private static void frame0() {
		long now = System.nanoTime();
		if (recording && lastFrame != 0 && sampleCount < samples.length) {
			long gc = gcMillis();
			ticks[sampleCount] = tickNanos;
			gcs[sampleCount] = (int) (gc - lastGc);
			lastGc = gc;
			samples[sampleCount++] = now - lastFrame;
		}
		tickNanos = 0;
		lastFrame = now;
		Minecraft mc = mc();
		if (!started) {
			if (mc.screen instanceof net.minecraft.client.gui.screens.AccessibilityOnboardingScreen && mc.getOverlay() == null) {
				mc.options.onboardAccessibility = false;
				mc.setScreen(new TitleScreen());
			}
			if (mc.screen instanceof TitleScreen && mc.getOverlay() == null) {
				started = true;
				begin();
			}
			return;
		}
		if (mc.player != null && mc.level != null) {
			mc.player.getAbilities().flying = true;
			if (pin) place();
		}
		if (at < steps.size()) {
			if (!stepBegan) {
				stepBegan = true;
				stepStart = now;
			}
			try {
				if (steps.get(at).run()) {
					at++;
					stepBegan = false;
				}
			} catch (Throwable t) {
				LOG.error("[bench] step {} failed", at, t);
				Runtime.getRuntime().halt(3);
			}
		}
	}

	private static double elapsed() {
		return (System.nanoTime() - stepStart) / 1e9;
	}

	private static void place() {
		LocalPlayer p = mc().player;
		p.setPos(camX, camY, camZ);
		p.xo = p.xOld = camX;
		p.yo = p.yOld = camY;
		p.zo = p.zOld = camZ;
		p.setYRot(yaw);
		p.setXRot(pitch);
		p.yRotO = yaw;
		p.xRotO = pitch;
		p.yHeadRot = p.yHeadRotO = yaw;
		p.setDeltaMovement(0, 0, 0);
	}

	private static void camera(double x, double y, double z, float yw, float pt) {
		camX = x;
		camY = y;
		camZ = z;
		yaw = yw;
		pitch = pt;
		pin = true;
	}

	private static void command(String c) {
		MinecraftServer s = mc().getSingleplayerServer();
		s.execute(() -> s.getCommands().performPrefixedCommand(s.createCommandSourceStack().withSuppressedOutput(), c));
	}

	private static void begin() {
		Minecraft mc = mc();
		mc.options.framerateLimit().set(260);
		mc.options.enableVsync().set(false);
		mc.options.pauseOnLostFocus = false;
		mc.options.simulationDistance().set(5);
		mc.options.renderDistance().set(Integer.getInteger("bench.start", MODE.equals("prep") ? 32 : 12));
		mc.options.bobView().set(false);
		mc.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED);
		mc.options.textureFiltering().set(net.minecraft.client.TextureFilteringMethod.NONE);
		mc.getTutorial().setStep(net.minecraft.client.tutorial.TutorialSteps.NONE);
		steps.add(() -> {
			open();
			return true;
		});
		steps.add(() -> mc.player != null && mc.level != null && mc.screen == null || elapsed() > 120);
		steps.add(Bench::setupWorld);
		pause(3);
		switch (MODE) {
			case "prep" -> prep();
			case "shots" -> shots();
			case "smoke" -> smoke();
			case "static" -> {
				go(X0, FLY_Y, Z0, -90, 20);
				settle(240);
				look("static rd12", 20, 0);
			}
			case "config" -> configTest();
			case "pack" -> packScene();
			case "tune" -> tune();
			case "report" -> report();
			case "flight" -> {
				go(X0, FLY_Y, Z0, -90, 20);
				settle(240);
				steps.add(() -> {
					command("kill @e[type=!player]");
					return true;
				});
				pause(2);
				fly("fly straight rd12", 25);
			}
			case "hud" -> {
				go(X0, FLY_Y, Z0, -90, 20);
				settle(240);
				steps.add(() -> {
					command("kill @e[type=!player]");
					return true;
				});
				pause(1);
				look("spectator hud", 9, 0);
				steps.add(() -> {
					command("gamemode survival @a");
					command("effect give @a minecraft:resistance 600 255 true");
					for (String i : new String[]{"diamond_sword", "magma_block 5", "cooked_beef 9", "oak_planks 64", "torch 32", "bow", "shield", "clock"}) command("give @a minecraft:" + i);
					return true;
				});
				pause(2);
				look("survival hud", 9, 0);
				steps.add(() -> {
					mc().debugEntries.setOverlayVisible(true);
					return true;
				});
				pause(1);
				look("survival f3", 9, 0);
				steps.add(() -> {
					mc().debugEntries.setOverlayVisible(false);
					return true;
				});
			}
			case "entities" -> {
				settle(60);
				arena();
				look("entities static", 25, 0);
			}
			case "quick" -> {
				go(X0, FLY_Y, Z0, -90, 20);
				settle(240);
				steps.add(() -> {
					command("kill @e[type=!player]");
					return true;
				});
				pause(2);
				look("static rd12", 12, 0);
				look("rotate rd12", 12, 30);
				fly("fly straight rd12", 25);
				arena();
				look("entities static", 12, 0);
			}
			default -> perf();
		}
		steps.add(() -> {
			LOG.info("[bench] done");
			mc.stop();
			return true;
		});
	}

	private static void open() {
		Minecraft mc = mc();
		if (mc.getLevelSource().levelExists(WORLD)) {
			mc.createWorldOpenFlows().openWorld(WORLD, () -> LOG.error("[bench] could not open world"));
		} else {
			LevelSettings ls = new LevelSettings(WORLD, GameType.CREATIVE, false, Difficulty.NORMAL, true,
					new GameRules(WorldDataConfiguration.DEFAULT.enabledFeatures()), WorldDataConfiguration.DEFAULT);
			mc.createWorldOpenFlows().createFreshLevel(WORLD, ls, new WorldOptions(SEED, true, false), WorldPresets::createNormalWorldDimensions, mc.screen);
		}
	}

	private static boolean setupWorld() {
		for (String r : new String[]{"advance_time false", "advance_weather false", "spawn_mobs false", "random_tick_speed 0", "spawn_wandering_traders false",
				"spawn_patrols false", "spawn_phantoms false", "fire_spread_radius_around_player 0"}) command("gamerule " + r);
		command("time set 6000");
		command("weather clear");
		command("kill @e[type=!player]");
		command("gamemode spectator @a");
		camera(X0, FLY_Y, Z0, -90, 20);
		return true;
	}

	private static void pause(double seconds) {
		steps.add(() -> elapsed() > seconds);
	}

	private static void log(String s) {
		steps.add(() -> {
			LOG.info("[bench] {}", s);
			return true;
		});
	}

	private static void go(double x, double y, double z, float yw, float pt) {
		steps.add(() -> {
			command(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f", x, y, z));
			camera(x, y, z, yw, pt);
			return true;
		});
	}

	private static void settle(double maxSeconds) {
		long[] quiet = {0};
		int[] chunks = {-1};
		steps.add(() -> {
			int c = mc().level.getChunkSource().getLoadedChunksCount();
			int side = 2 * mc().options.renderDistance().get() + 1;
			boolean idle = mc().levelRenderer.hasRenderedAllSections() && c == chunks[0] && c >= side * side * 3 / 4;
			chunks[0] = c;
			long now = System.nanoTime();
			if (!idle || quiet[0] == 0) quiet[0] = now;
			boolean done = elapsed() > 4 && now - quiet[0] > 3_000_000_000L;
			if (!done && elapsed() > maxSeconds) LOG.warn("[bench] NOT SETTLED: {} chunks", c);
			if (done) LOG.info("[bench] settled with {} chunks after {} s", c, (int) elapsed());
			return done || elapsed() > maxSeconds;
		});
	}

	private static void prep() {
		for (double d = 0; d <= 1200; d += 300) {
			go(X0 + d, FLY_Y, Z0, -90, 20);
			settle(300);
		}
		go(ARENA_X, ARENA_Y + 20, ARENA_Z, -90, 20);
		settle(200);
	}

	private static void smoke() {
		settle(60);
		shot("smoke_start");
		arena();
		steps.add(() -> {
			command("gamemode creative @a");
			command("give @a minecraft:diamond_sword");
			command("give @a minecraft:magma_block 5");
			return true;
		});
		pause(2);
		shot("smoke_arena");
		steps.add(() -> {
			command("gamemode spectator @a");
			return true;
		});
		go(X0, FLY_Y, Z0, -90, 20);
		pause(2);
		steps.add(() -> {
			camera(X0 + elapsed() * SPEED, FLY_Y, Z0, -90, 20);
			return elapsed() > 10;
		});
		shot("smoke_fly");
	}

	private static void configTest() {
		settle(60);
		arena();
		try {
			Class<?> screen = Class.forName("dev.vesuvian.config.ConfigScreen"), config = Class.forName("dev.vesuvian.config.VesuvianConfig");
			String[] pages = (String[]) screen.getField("PAGES").get(null);
			for (int i = 0; i < pages.length; i++) {
				int p = i;
				steps.add(() -> {
					try {
						Object s = screen.getConstructor(net.minecraft.client.gui.screens.Screen.class).newInstance((Object) null);
						mc().setScreen((net.minecraft.client.gui.screens.Screen) s);
						screen.getMethod("showPage", int.class).invoke(s, p);
					} catch (ReflectiveOperationException e) {
						throw new RuntimeException(e);
					}
					return true;
				});
				pause(0.6);
				shot("config_" + pages[i]);
			}
			steps.add(() -> {
				mc().setScreen(null);
				return true;
			});
			for (java.lang.reflect.Field f : config.getFields()) {
				if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
				Object[] values = f.getType() == boolean.class ? new Object[]{false, true} : switch (f.getName()) {
					case "queuedFrames" -> new Object[]{3, 2};
					case "fpsCorner" -> new Object[]{1, 2, 3, 0};
					case "hudCacheMode" -> new Object[]{2, 0, 1};
					case "occlusionRefreshMs" -> new Object[]{0, 16, 4};
					case "limitStart" -> new Object[]{4, 48, 12};
					case "hudRate" -> new Object[]{20, 240, 60};
					default -> new Object[0];
				};
				Object original = f.get(config.getMethod("get").invoke(null));
				for (Object v : values) {
					steps.add(() -> {
						try {
							f.set(config.getMethod("get").invoke(null), v);
							LOG.info("[bench] set {} = {}", f.getName(), v);
						} catch (ReflectiveOperationException e) {
							throw new RuntimeException(e);
						}
						return true;
					});
					steps.add(() -> {
						camera(camX, camY, camZ, -90 + (float) Math.sin(elapsed() * 6) * 30, pitch);
						return elapsed() > 0.7;
					});
				}
				steps.add(() -> {
					try {
						f.set(config.getMethod("get").invoke(null), original);
					} catch (ReflectiveOperationException e) {
						throw new RuntimeException(e);
					}
					return true;
				});
			}
			pause(1);
			shot("config_after");
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private static void packScene() {
		packSetup();
		go(X0, FLY_Y, Z0, -90, 20);
		settle(240);
		packRest();
	}

	private static void packSetup() {
		steps.add(() -> {
			String pack = System.getProperty("bench.pack", "");
			if (RENDERER.equals("vesuvian") && !pack.isEmpty()) {
				try {
					Class<?> config = Class.forName("dev.vesuvian.config.VesuvianConfig");
					Object c = config.getMethod("get").invoke(null);
					config.getField("shaderPack").set(c, pack);
					for (String kv : System.getProperty("bench.config", "").split(",")) {
						if (!kv.contains("=")) continue;
						String[] p = kv.split("=", 2);
						java.lang.reflect.Field f = config.getField(p[0]);
						f.set(c, f.getType() == boolean.class ? (Object) Boolean.parseBoolean(p[1]) : f.getType() == int.class ? (Object) Integer.parseInt(p[1]) : p[1]);
					}
				} catch (ReflectiveOperationException e) {
					throw new RuntimeException(e);
				}
			}
			command("gamerule advance_time false");
			command("time set " + Integer.getInteger("bench.time", 6000));
			return true;
		});
	}

	private static void packRest() {
		steps.add(() -> {
			command("kill @e[type=!player]");
			return true;
		});
		pause(Integer.getInteger("bench.packWait", 20));
		shot("pack_view");
		go(X0 + 40, FLY_Y - 25, Z0 + 10, -60, 35);
		pause(4);
		shot("pack_down");
		go(X0, FLY_Y, Z0, -90, 20);
		pause(3);
		look("pack static", 10, 0);
		look("pack rotate", 10, 30);
		arena();
		pause(2);
		shot("pack_arena");
		look("pack entities", 8, 0);
	}

	private static Object tuner(String method) {
		try {
			return Class.forName("dev.vesuvian.config.Tuner").getMethod(method).invoke(null);
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private static String tuneStatus() {
		try {
			return (String) Class.forName("dev.vesuvian.config.AutoTune").getField("status").get(null);
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private static Object call(String cls, String method) {
		try {
			return Class.forName("dev.vesuvian.config." + cls).getMethod(method).invoke(null);
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private static void report() {
		packSetup();
		go(X0, FLY_Y, Z0, -90, 20);
		settle(240);
		pause(3);
		steps.add(() -> {
			LOG.info("[bench] benchrun start: {}", call("BenchRun", "start"));
			return true;
		});
		pause(1);
		steps.add(() -> !(Boolean) call("BenchRun", "running") || elapsed() > 120);
		steps.add(() -> {
			LOG.info("[bench] benchrun result: {}", tuneStatus());
			try {
				Object f = Class.forName("dev.vesuvian.config.SystemReport").getMethod("write", String.class, String.class).invoke(null, "system report", null);
				LOG.info("[bench] report file: {}", f);
			} catch (ReflectiveOperationException e) {
				throw new RuntimeException(e);
			}
			return true;
		});
		pause(1);
	}

	private static void tune() {
		packSetup();
		go(X0, FLY_Y, Z0, -90, 20);
		settle(240);
		pause(Integer.getInteger("bench.packWait", 10));
		arena();
		pause(2);
		steps.add(() -> {
			LOG.info("[bench] tune start: {}", tuner("start"));
			return true;
		});
		pause(3);
		steps.add(() -> {
			mc().pauseGame(false);
			return true;
		});
		pause(1);
		steps.add(() -> {
			LOG.info("[bench] tune after esc: running={} status={}", tuner("running"), tuneStatus());
			mc().setScreen(null);
			return true;
		});
		pause(2);
		steps.add(() -> {
			LOG.info("[bench] tune start: {}", tuner("start"));
			return true;
		});
		steps.add(() -> !(Boolean) tuner("running") || elapsed() > 240);
		steps.add(() -> {
			LOG.info("[bench] tune result: {}", tuneStatus());
			return true;
		});
		pause(2);
		shot("tuned_arena");
		look("tuned entities", 8, 0);
	}

	private static void distance(int rd) {
		steps.add(() -> {
			mc().options.renderDistance().set(rd);
			return true;
		});
		pause(1);
	}

	private static void perf() {
		for (String s : System.getProperty("bench.distances", "12,32").split(",")) {
			int rd = Integer.parseInt(s.trim());
			distance(rd);
			go(X0, FLY_Y, Z0, -90, 20);
			settle(240);
			steps.add(() -> {
				mc().levelRenderer.allChanged();
				return true;
			});
			pause(0.25);
			double[] lastBusy = {0};
			steps.add(() -> {
				if (!mc().levelRenderer.hasRenderedAllSections()) lastBusy[0] = elapsed();
				if (elapsed() - lastBusy[0] < 1 && elapsed() < 120) return false;
				write("remesh rd" + rd, String.format(Locale.ROOT, "\"seconds\":%.3f", lastBusy[0] + 0.25));
				return true;
			});
			pause(3);
			look("static rd" + rd, 12, 0);
			look("rotate rd" + rd, 12, 30);
			fly("fly straight rd" + rd, 40);
			go(X0, FLY_Y, Z0, -90, 20);
			settle(240);
			steps.add(() -> {
				record(true);
				return true;
			});
			steps.add(() -> {
				double a = elapsed() * 25 / 160;
				camera(X0 + 160 - Math.cos(a) * 160, FLY_Y, Z0 - Math.sin(a) * 160, (float) (180 + Math.toDegrees(a)), 20);
				return elapsed() > 40.2;
			});
			steps.add(() -> {
				finish("fly around rd" + rd);
				return true;
			});
		}
		distance(12);
		arena();
		look("entities static", 15, 0);
		look("entities rotate", 12, 30);
		look("entities static again", 15, 0);
	}

	private static void record(boolean on) {
		sampleCount = 0;
		lastFrame = 0;
		recording = on;
		prof("reset");
	}

	private static String prof(String method) {
		try {
			Object r = Class.forName("dev.vesuvian.vk.Prof").getMethod(method).invoke(null);
			return r instanceof String str ? str : "";
		} catch (ReflectiveOperationException | LinkageError e) {
			return "";
		}
	}

	private static void look(String name, double seconds, double degreesPerSecond) {
		pause(2);
		float[] y = {0};
		steps.add(() -> {
			y[0] = yaw;
			record(true);
			return true;
		});
		steps.add(() -> {
			camera(camX, camY, camZ, (float) (y[0] + elapsed() * degreesPerSecond), pitch);
			return elapsed() > seconds;
		});
		steps.add(() -> {
			finish(name);
			camera(camX, camY, camZ, y[0], pitch);
			return true;
		});
	}

	private static void fly(String name, double seconds) {
		steps.add(() -> {
			record(true);
			return true;
		});
		steps.add(() -> {
			camera(X0 + elapsed() * SPEED, FLY_Y, Z0, -90, 20);
			return elapsed() > seconds;
		});
		steps.add(() -> {
			finish(name);
			return true;
		});
	}

	private static void finish(String name) {
		recording = false;
		explain(name);
		long[] s = Arrays.copyOf(samples, sampleCount);
		Arrays.sort(s);
		double total = 0;
		for (long v : s) total += v;
		int n = Math.max(1, s.length / 100);
		double slow = 0;
		for (int i = s.length - n; i < s.length; i++) slow += s[i];
		write(name, String.format(Locale.ROOT, "\"frames\":%d,\"avgFps\":%.1f,\"low1Fps\":%.1f,\"avgMs\":%.3f,\"p50Ms\":%.3f,\"p99Ms\":%.3f,\"maxMs\":%.2f,\"entities\":%d,\"chunks\":%d",
				s.length, s.length / (total / 1e9), n / (slow / 1e9), total / 1e6 / s.length, s[s.length / 2] / 1e6, s[(int) (s.length * 0.99)] / 1e6,
				s[s.length - 1] / 1e6, mc().level.getEntityCount(), mc().level.getChunkSource().getLoadedChunksCount()));
		String p = prof("report");
		if (!p.isEmpty()) write(name + " profile", p);
	}

	private static void write(String name, String body) {
		String line = "{\"renderer\":\"" + RENDERER + "\",\"scene\":\"" + name + "\"," + body + "}";
		LOG.info("[bench] {}", line);
		try {
			Files.createDirectories(OUT);
			Files.writeString(OUT.resolve("results.jsonl"), line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			throw new RuntimeException(e);
		}
	}

	private static void arena() {
		go(ARENA_X, ARENA_Y + 6, ARENA_Z, -90, 22);
		pause(4);
		steps.add(() -> {
			command("kill @e[type=!player]");
			command("fill -400 199 -32 -340 199 32 minecraft:smooth_stone");
			command("fill -399 200 -31 -385 200 -17 minecraft:chest");
			String[] mobs = {"zombie", "skeleton", "cow", "sheep", "pig", "villager", "creeper", "chicken", "iron_golem", "spider"};
			int i = 0;
			for (int z = -24; z < 25; z += 2) {
				for (int x = -382; x < -342; x += 2) {
					String m = mobs[i % mobs.length];
					String gear = i % 10 < 2 ? ",equipment:{head:{id:\"minecraft:diamond_helmet\"},chest:{id:\"minecraft:diamond_chestplate\",components:{\"minecraft:enchantment_glint_override\":true}}}" : "";
					command(String.format(Locale.ROOT, "summon minecraft:%s %d.5 200 %d.5 {NoAI:1b,Silent:1b,Invulnerable:1b,PersistenceRequired:1b,Rotation:[%df,0f]%s}", m, x, z, (i * 37) % 360, gear));
					i++;
				}
			}
			return true;
		});
		pause(6);
	}

	private static void shot(String name) {
		boolean[] done = {false};
		boolean[] asked = {false};
		steps.add(() -> {
			if (!asked[0]) {
				asked[0] = true;
				if (System.getProperty("bench.dump", "").contains(name)) {
					try {
						Class.forName("dev.vesuvian.backend.PackRenderer").getMethod("requestDump", Path.class).invoke(null, OUT.resolve("shots").resolve(RENDERER + "-dump-" + name));
					} catch (ReflectiveOperationException | LinkageError e) {
						LOG.warn("[bench] dump unavailable", e);
					}
				}
				Screenshot.takeScreenshot(mc().getMainRenderTarget(), image -> {
					try (image) {
						Path dir = OUT.resolve("shots").resolve(RENDERER);
						Files.createDirectories(dir);
						image.writeToFile(dir.resolve(name + ".png"));
						LOG.info("[bench] shot {}", name);
					} catch (IOException e) {
						LOG.error("[bench] shot failed", e);
					}
					done[0] = true;
				});
			}
			return done[0] || elapsed() > 10;
		});
	}

	private static void shots() {
		steps.add(() -> {
			mc().gui.getChat().clearMessages(true);
			mc().options.hideGui = true;
			mc().options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
			return true;
		});
		Object[][] spots = {
				{"spawn", 0.5, 120.0, 0.5, -90f, 20f}, {"down", 0.5, 120.0, 0.5, 0f, 60f}, {"far_east", 600.5, 110.0, 0.5, -90f, 12f},
				{"west", 300.5, 100.0, 0.5, 90f, 25f}, {"low", 150.5, 80.0, 0.5, -45f, 10f}, {"under", 0.5, 20.0, 0.5, -90f, 0f},
				{"sky", 0.5, 120.0, 0.5, -90f, -50f}, {"far", 1000.5, 130.0, 0.5, 180f, 25f},
		};
		for (Object[] s : spots) {
			go((double) s[1], (double) s[2], (double) s[3], (float) s[4], (float) s[5]);
			settle(60);
			pause(1);
			shot((String) s[0]);
		}
		arena();
		steps.add(() -> {
			command("tick freeze");
			return true;
		});
		pause(2);
		shot("arena");
		steps.add(() -> {
			command("time set 18000");
			command("setblock -380 200 0 minecraft:torch");
			return true;
		});
		pause(3);
		shot("arena_night");
		steps.add(() -> {
			command("tick unfreeze");
			command("time set 6000");
			return true;
		});
		pause(1);
	}
}
