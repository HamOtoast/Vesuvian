package dev.vesuvian.config;

import dev.vesuvian.backend.PackRenderer;
import dev.vesuvian.shaderpack.PackOptions;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

public final class ShaderPackScreen extends Screen {
	private static final int ROWS = 8;
	private final Screen parent;
	private final List<String> packs = new ArrayList<>();
	private int page;

	public ShaderPackScreen(Screen parent) {
		super(Component.literal("Shader packs"));
		this.parent = parent;
	}

	public static Path folder() {
		return FabricLoader.getInstance().getGameDir().resolve("shaderpacks");
	}

	@Override
	protected void init() {
		packs.clear();
		try {
			Files.createDirectories(folder());
			try (Stream<Path> s = Files.list(folder())) {
				s.filter(p -> p.toString().toLowerCase().endsWith(".zip") || Files.isDirectory(p.resolve("shaders")))
						.map(p -> p.getFileName().toString()).sorted(String.CASE_INSENSITIVE_ORDER).forEach(packs::add);
			}
		} catch (IOException ignored) {
		}
		String current = VesuvianConfig.get().shaderPack;
		int pages = Math.max(1, (packs.size() + ROWS) / ROWS);
		page = Math.clamp(page, 0, pages - 1);
		int y = 36;
		List<String> rows = new ArrayList<>();
		rows.add("");
		rows.addAll(packs);
		for (int i = page * ROWS; i < Math.min(rows.size(), (page + 1) * ROWS); i++) {
			String name = rows.get(i);
			boolean on = name.equals(current);
			String label = (on ? "> " : "") + (name.isEmpty() ? "None (Vesuvian's own renderer)" : name.replaceAll("(?i)\\.zip$", ""));
			Button b = Button.builder(Component.literal(label), w -> select(name)).bounds(width / 2 - 150, y, 300, 20).build();
			addRenderableWidget(b);
			y += 24;
		}
		int by = height - 52;
		addRenderableWidget(Button.builder(Component.literal("<"), b -> {
			page--;
			rebuildWidgets();
		}).bounds(width / 2 - 154, by, 20, 20).build()).active = page > 0;
		addRenderableWidget(Button.builder(Component.literal(">"), b -> {
			page++;
			rebuildWidgets();
		}).bounds(width / 2 + 134, by, 20, 20).build()).active = page < pages - 1;
		Button options = Button.builder(Component.literal("Pack settings..."), b -> minecraft.setScreen(new PackSettingsScreen(this))).bounds(width / 2 - 130, by, 128, 20).build();
		options.active = PackRenderer.get() != null && !current.isEmpty();
		addRenderableWidget(options);
		addRenderableWidget(Button.builder(Component.literal("Open folder"), b -> Util.getPlatform().openPath(folder())).bounds(width / 2 + 2, by, 128, 20).build());
		addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose()).bounds(width / 2 - 100, height - 26, 200, 20).build());
	}

	private void select(String name) {
		VesuvianConfig.get().shaderPack = name;
		VesuvianConfig.get().save();
		rebuildWidgets();
	}

	@Override
	public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
		super.render(g, mouseX, mouseY, delta);
		g.drawCenteredString(font, title, width / 2, 12, 0xFFFFFFFF);
		PackRenderer pr = PackRenderer.get();
		if (pr != null && pr.error != null) g.drawCenteredString(font, Component.literal("Some programs failed: " + pr.error), width / 2, height - 66, 0xFFFF6060);
	}

	@Override
	public void onClose() {
		minecraft.setScreen(parent);
	}

	public static final class PackSettingsScreen extends Screen {
		private static final int ROWS = 10;
		private final Screen parent;
		private final Map<String, String> settings = new LinkedHashMap<>();
		private int page;
		private boolean dirty;

		PackSettingsScreen(Screen parent) {
			super(Component.literal("Pack settings"));
			this.parent = parent;
			PackRenderer pr = PackRenderer.get();
			if (pr != null) settings.putAll(PackRenderer.settings(folder().resolve(VesuvianConfig.get().shaderPack + ".txt")));
		}

		private List<PackOptions.Option> options() {
			PackRenderer pr = PackRenderer.get();
			return pr == null ? List.of() : new ArrayList<>(pr.pack.options.options.values());
		}

		@Override
		protected void init() {
			List<PackOptions.Option> all = options();
			int pages = Math.max(1, (all.size() + ROWS * 2 - 1) / (ROWS * 2));
			page = Math.clamp(page, 0, pages - 1);
			for (int i = 0; i < ROWS * 2; i++) {
				int k = page * ROWS * 2 + i;
				if (k >= all.size()) break;
				PackOptions.Option o = all.get(k);
				int x = i < ROWS ? width / 2 - 204 : width / 2 + 4, y = 30 + (i % ROWS) * 22;
				addRenderableWidget(Button.builder(Component.literal(label(o)), b -> {
					String v = settings.getOrDefault(o.name, o.value);
					int idx = o.values.indexOf(v);
					String next = o.values.get((idx + 1) % o.values.size());
					if (next.equals(o.defaultValue)) settings.remove(o.name);
					else settings.put(o.name, next);
					dirty = true;
					b.setMessage(Component.literal(label(o)));
				}).bounds(x, y, 200, 20).build());
			}
			int by = height - 52;
			addRenderableWidget(Button.builder(Component.literal("<"), b -> {
				page--;
				rebuildWidgets();
			}).bounds(width / 2 - 154, by, 20, 20).build()).active = page > 0;
			addRenderableWidget(Button.builder(Component.literal("Page " + (page + 1) + " / " + pages), b -> {
			}).bounds(width / 2 - 60, by, 120, 20).build()).active = false;
			addRenderableWidget(Button.builder(Component.literal(">"), b -> {
				page++;
				rebuildWidgets();
			}).bounds(width / 2 + 134, by, 20, 20).build()).active = page < pages - 1;
			addRenderableWidget(Button.builder(Component.literal("Reset all"), b -> {
				settings.clear();
				dirty = true;
				rebuildWidgets();
			}).bounds(width / 2 - 204, height - 26, 100, 20).build());
			addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose()).bounds(width / 2 - 100, height - 26, 200, 20).build());
		}

		private String label(PackOptions.Option o) {
			String v = settings.getOrDefault(o.name, o.value.equals(o.defaultValue) ? o.defaultValue : o.value);
			String shown = v.equals("true") ? "ON" : v.equals("false") ? "OFF" : v;
			String n = o.name.replace('_', ' ');
			if (n.length() > 22) n = n.substring(0, 21) + ".";
			return n + ": " + shown;
		}

		@Override
		public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
			super.render(g, mouseX, mouseY, delta);
			g.drawCenteredString(font, title, width / 2, 12, 0xFFFFFFFF);
		}

		@Override
		public void onClose() {
			if (dirty) {
				String pack = VesuvianConfig.get().shaderPack;
				StringBuilder b = new StringBuilder();
				for (Map.Entry<String, String> e : settings.entrySet()) b.append(e.getKey()).append('=').append(e.getValue()).append('\n');
				try {
					Files.writeString(folder().resolve(pack + ".txt"), b.toString());
				} catch (IOException ignored) {
				}
				PackRenderer.reload();
			}
			minecraft.setScreen(parent);
		}
	}
}
