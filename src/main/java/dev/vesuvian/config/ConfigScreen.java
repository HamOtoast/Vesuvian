package dev.vesuvian.config;

import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.IntStream;

public final class ConfigScreen extends Screen {
	public static final String[] PAGES = dev.vesuvian.Edition.DEBUG ? new String[]{"Video", "Terrain", "Entities", "Display", "Renderer", "Debug", "Presets"}
			: new String[]{"Video", "Terrain", "Entities", "Display", "Renderer", "Presets"};
	private static final int DEBUG_PAGE = 5;
	private static final int W = 180, H = 20, GAP = 4;
	private static int page;
	private final Screen parent;
	private int slot;

	public ConfigScreen(Screen parent) {
		super(Component.literal("Vesuvian settings"));
		this.parent = parent;
	}

	public void showPage(int p) {
		page = p;
		rebuildWidgets();
	}

	@Override
	protected void init() {
		slot = 0;
		int tab = Math.min(70, (width - 16) / PAGES.length - 4), x = (width - PAGES.length * (tab + 4)) / 2;
		for (int i = 0; i < PAGES.length; i++) {
			int p = i;
			Button b = Button.builder(Component.literal(PAGES[i]), w -> showPage(p)).bounds(x + i * (tab + 4), 24, tab, H).build();
			b.active = i != page;
			addRenderableWidget(b);
		}
		VesuvianConfig c = VesuvianConfig.get();
		Minecraft mc = Minecraft.getInstance();
		if (dev.vesuvian.Edition.DEBUG && page == DEBUG_PAGE) debugPage(c);
		else switch (page) {
			case 0 -> {
				vanilla(mc.options.renderDistance());
				vanilla(mc.options.simulationDistance());
				vanilla(mc.options.framerateLimit());
				vanilla(mc.options.enableVsync());
				vanilla(mc.options.fullscreen());
				vanilla(mc.options.inactivityFpsLimit());
				vanilla(mc.options.textureFiltering());
				vanilla(mc.options.mipmapLevels());
				vanilla(mc.options.cloudStatus());
				vanilla(mc.options.particles());
				vanilla(mc.options.entityDistanceScaling());
				vanilla(mc.options.entityShadows());
			}
			case 1 -> {
				toggle("Occlusion culling", c.occlusionCulling, v -> VesuvianConfig.get().occlusionCulling = v, "Skip terrain hidden behind other terrain. On is faster.");
				choice("Recheck occlusion", c.occlusionRefreshMs, List.of(0, 2, 4, 8, 16), v -> v == 0 ? "every frame" : v + " ms", v -> VesuvianConfig.get().occlusionRefreshMs = v,
						"While moving, hidden terrain is rechecked at most this often. Longer is faster, but terrain can appear that much late.");
				toggle("Face culling", c.faceCulling, v -> VesuvianConfig.get().faceCulling = v, "Skip whole groups of faces that point away from you.");
				toggle("Reuse while still", c.reuseWhenStill, v -> VesuvianConfig.get().reuseWhenStill = v, "Keep last frame's culling while nothing moves.");
				toggle("Sky after terrain", c.skyAfterTerrain, v -> VesuvianConfig.get().skyAfterTerrain = v, "Draw only the sky you can see.");
				toggle("Shader depth pass", c.packDepthPrepass, v -> VesuvianConfig.get().packDepthPrepass = v,
						"With a shader pack, find the visible surface first so the pack shades each pixel once. Same image, usually faster.");
				toggle("Animate visible only", c.animateOnlyVisible, v -> VesuvianConfig.get().animateOnlyVisible = v,
						"Block textures animate only where they're on screen (others at a tenth of the speed).");
			}
			case 2 -> {
				toggle("GPU models", c.gpuModels, v -> VesuvianConfig.get().gpuModels = v, "Pose mobs, chests and signs on the GPU. Turn off if models look wrong.");
				toggle("Hide behind terrain", c.entityOcclusion, v -> VesuvianConfig.get().entityOcclusion = v,
						"Skip mobs and chests hidden behind terrain. Players, named and glowing mobs are always kept.");
				toggle("Limit distant mobs", c.limitDistantMobs, v -> VesuvianConfig.get().limitDistantMobs = v,
						"Far mobs update 120, 60 or 30 times a second by distance. Off = every frame, like vanilla.");
				choice("Limit starts at", c.limitStart, List.of(4, 8, 12, 16, 24, 32, 48), v -> v + " blocks", v -> VesuvianConfig.get().limitStart = v,
						"Closer mobs always update every frame.");
				toggle("Shader mobs once", c.packEntityReplay, v -> VesuvianConfig.get().packEntityReplay = v,
						"With a shader pack, prepare mobs once and draw them for both shadows and the view. Same image, less CPU.");
				toggle("Skip empty glow", c.skipEmptyOutline, v -> VesuvianConfig.get().skipEmptyOutline = v, "Draw the glowing-outline overlay only when something glows.");
			}
			case 3 -> {
				toggle("FPS counter", c.showFps, v -> VesuvianConfig.get().showFps = v, "Small counter, much cheaper than F3.");
				choice("Counter corner", c.fpsCorner, List.of(0, 1, 2, 3), v -> new String[]{"top left", "top right", "bottom left", "bottom right"}[v],
						v -> VesuvianConfig.get().fpsCorner = v, "Where the FPS counter sits.");
				choice("HUD cache", c.hudCacheMode, List.of(0, 1, 2), v -> new String[]{"off", "with F3", "always"}[v], v -> VesuvianConfig.get().hudCacheMode = v,
						"Redraw the HUD at a fixed rate. Measured: helps with F3 open, not otherwise.");
				choice("HUD rate", c.hudRate, List.of(20, 30, 60, 120, 240), v -> v + " Hz", v -> VesuvianConfig.get().hudRate = v, "How often a cached HUD is redrawn.");
				toggle("Debug overlay", c.debugOverlay, v -> VesuvianConfig.get().debugOverlay = v, "Frame graph, culling, draws and VRAM.");
			}
			case 4 -> {
				toggle("Use Vulkan (restart)", c.useVulkan, v -> VesuvianConfig.get().useVulkan = v, "Off uses Minecraft's OpenGL renderer after a restart.");
				choice("Queued frames", c.queuedFrames, List.of(2, 3), String::valueOf, v -> VesuvianConfig.get().queuedFrames = v, "2 has steadier frame times and less input lag.");
				toggle("Present thread (restart)", c.presentThread, v -> VesuvianConfig.get().presentThread = v, "Show frames from a separate thread. Off if you get flicker or freezes.");
				choice("Mesh threads (restart)", c.workerThreads, IntStream.rangeClosed(0, Runtime.getRuntime().availableProcessors()).boxed().toList(),
						v -> v == 0 ? "auto" : v.toString(), v -> VesuvianConfig.get().workerThreads = v, "Threads that build chunks. More load faster but can hurt frame rate.");
			}
			default -> {
				place(Button.builder(Component.literal("Tune by measuring"), b -> Tuner.start()).bounds(0, 0, W, H).tooltip(Tooltip.create(Component.literal(
						"Times each speed setting on and off right where you are (20 to 30 seconds, your view turns slowly), keeps whatever is faster, then checks the total. Only settings that don't change the image. Esc stops."))).build());
				place(Button.builder(Component.literal("Auto-optimise"), b -> {
					AutoTune.apply();
					rebuildWidgets();
				}).bounds(0, 0, W, H).tooltip(Tooltip.create(Component.literal(
						"Checks your GPU and CPU and picks the fastest settings for them. Render distance is left as you set it."))).build());
				preset("Recommended", "All defaults.", p -> {
				});
				preset("Highest FPS", "Coarser updates for distant mobs and occlusion.", p -> {
					p.occlusionRefreshMs = 8;
					p.limitStart = 4;
				});
				preset("Closest to vanilla", "Everything updates every frame.", p -> {
					p.occlusionRefreshMs = 0;
					p.limitDistantMobs = false;
					p.animateOnlyVisible = false;
					p.hudCacheMode = 0;
				});
				preset("Troubleshooting", "Turns off every optional trick, to find which one causes a problem.", p -> {
					p.occlusionCulling = p.faceCulling = p.reuseWhenStill = p.skyAfterTerrain = p.animateOnlyVisible = p.packDepthPrepass = p.packEntityReplay = false;
					p.gpuModels = p.entityOcclusion = p.limitDistantMobs = p.skipEmptyOutline = p.presentThread = false;
					p.hudCacheMode = 0;
				});
			}
		}
		addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose()).bounds(width / 2 - 100, height - 26, 200, H).build());
	}

	private void debugPage(VesuvianConfig c) {
		button("Run benchmark", "Measures FPS for 30 seconds where you stand (still, turning slowly, turning fast), then saves the results and a full system report.", BenchRun::start);
		button("Write system report", "Saves a file with your OS, CPU, RAM, GPU, driver, Java, display, settings and mods.", () -> {
			java.nio.file.Path f = SystemReport.write("system report", null);
			SystemReport.announce("System report written.", f);
		});
		button("Open reports folder", "Opens the vesuvian-reports folder in your game directory.", () -> {
			try {
				java.nio.file.Files.createDirectories(SystemReport.dir());
			} catch (java.io.IOException ignored) {
			}
			net.minecraft.util.Util.getPlatform().openPath(SystemReport.dir());
		});
		button("Dump shader buffers", "With a shader pack running, saves every buffer of the next frame as images into the reports folder.", () -> {
			if (dev.vesuvian.backend.PackRenderer.get() == null) {
				AutoTune.status = "No shader pack is running.";
				return;
			}
			java.nio.file.Path d = SystemReport.dir().resolve("dump-" + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")));
			dev.vesuvian.backend.PackRenderer.requestDump(d);
			AutoTune.status = "Dumping the next frame to " + d.getFileName();
		});
		toggle("Profiler (restart)", c.profiler, v -> VesuvianConfig.get().profiler = v,
				"Times every part of each frame on the CPU and GPU, shown in benchmark results. Costs some FPS while on.");
		toggle("Debug overlay", c.debugOverlay, v -> VesuvianConfig.get().debugOverlay = v, "Frame graph, culling, draws and VRAM.");
	}

	private void button(String name, String help, Runnable action) {
		place(Button.builder(Component.literal(name), b -> {
			action.run();
			if (minecraft.screen == this) rebuildWidgets();
		}).bounds(0, 0, W, H).tooltip(Tooltip.create(Component.literal(help))).build());
	}

	private <T extends AbstractWidget> void place(T w) {
		int col = slot % 2, row = slot / 2;
		slot++;
		w.setX(width / 2 + (col == 0 ? -W - GAP / 2 : GAP / 2));
		w.setY(54 + row * (H + GAP));
		w.setWidth(W);
		addRenderableWidget(w);
	}

	private void vanilla(OptionInstance<?> option) {
		place(option.createButton(minecraft.options, 0, 0, W));
	}

	private void toggle(String name, boolean value, Consumer<Boolean> set, String help) {
		place(CycleButton.onOffBuilder(value).withTooltip(v -> Tooltip.create(Component.literal(help)))
				.create(0, 0, W, H, Component.literal(name), (b, v) -> set.accept(v)));
	}

	private void choice(String name, int value, List<Integer> values, Function<Integer, String> label, Consumer<Integer> set, String help) {
		List<Integer> all = values.contains(value) ? values : IntStream.concat(values.stream().mapToInt(i -> i), IntStream.of(value)).sorted().boxed().toList();
		place(CycleButton.<Integer>builder(v -> Component.literal(label.apply(v)), value).withValues(all).withTooltip(v -> Tooltip.create(Component.literal(help)))
				.create(0, 0, W, H, Component.literal(name), (b, v) -> set.accept(v)));
	}

	private void preset(String name, String help, Consumer<VesuvianConfig> apply) {
		place(Button.builder(Component.literal(name), b -> {
			VesuvianConfig.reset();
			apply.accept(VesuvianConfig.get());
			VesuvianConfig.get().save();
			rebuildWidgets();
		}).bounds(0, 0, W, H).tooltip(Tooltip.create(Component.literal(help))).build());
	}

	@Override
	public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
		super.render(g, mouseX, mouseY, delta);
		g.drawCenteredString(font, title, width / 2, 9, 0xFFFFFFFF);
		if ((page == PAGES.length - 1 || dev.vesuvian.Edition.DEBUG && page == DEBUG_PAGE) && !AutoTune.status.isEmpty()) g.drawCenteredString(font, Component.literal(AutoTune.status), width / 2, height - 44, 0xFFA0FFA0);
	}

	@Override
	public void onClose() {
		VesuvianConfig.get().save();
		minecraft.options.save();
		minecraft.setScreen(parent);
	}
}
