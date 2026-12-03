package dev.vesuvian.config;

import dev.vesuvian.VulkanBootstrap;
import dev.vesuvian.entity.InstanceBatcher;
import dev.vesuvian.terrain.TerrainRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

public final class DebugOverlay {
	private static final long[] times = new long[180];
	private static int head;
	private static long last, fpsAt;
	private static int frames;
	private static net.minecraft.util.FormattedCharSequence fpsText = net.minecraft.util.FormattedCharSequence.EMPTY;
	private static long[] vram = {0, 0};
	private static long vramAt;

	public static void frame() {
		frames++;
	}

	private DebugOverlay() {
	}

	public static void render(GuiGraphics g) {
		long now = System.nanoTime();
		times[head] = last == 0 ? 0 : now - last;
		last = now;
		head = (head + 1) % times.length;
		if (now - fpsAt >= 250_000_000L) {
			fpsText = net.minecraft.network.chat.Component.literal(Math.round(frames * 1e9 / (now - fpsAt)) + " FPS").getVisualOrderText();
			fpsAt = now;
			frames = 0;
		}
		Minecraft client = Minecraft.getInstance();
		if (VesuvianConfig.get().showFps && !client.getDebugOverlay().showDebugScreen()) {
			int corner = VesuvianConfig.get().fpsCorner;
			int px = (corner & 1) == 0 ? 3 : g.guiWidth() - client.font.width(fpsText) - 3;
			g.drawString(client.font, fpsText, px, corner < 2 ? 3 : g.guiHeight() - 11, 0xFFFFFFFF);
		}
		if (!VesuvianConfig.get().debugOverlay || !VulkanBootstrap.active()) return;
		if (now - vramAt > 500_000_000L) {
			vramAt = now;
			vram = VulkanBootstrap.gfx().vma.deviceLocalUsage();
		}
		Minecraft mc = Minecraft.getInstance();
		TerrainRenderer t = VulkanBootstrap.terrain();
		long sum = 0, worst = 0;
		for (long v : times) {
			sum += v;
			worst = Math.max(worst, v);
		}
		String[] lines = {
				String.format("%d FPS, avg %.2f ms, worst %.2f ms", mc.getFps(), sum / 1e6 / times.length, worst / 1e6),
				t.stats(),
				String.format("culled %d, draws %d, instanced cubes %d", Math.max(0, t.tested - t.drawn), VulkanBootstrap.device().encoder.lastFrameDraws, InstanceBatcher.lastFrameCubes),
				String.format("VRAM %d / %d MB", vram[0] >> 20, vram[1] >> 20),
		};
		int y = g.guiHeight() / 2 - 40;
		for (String s : lines) {
			g.drawString(mc.font, s, 4, y, 0xFFFFFFFF);
			y += 10;
		}
		for (int i = 0; i < times.length; i++) {
			long v = times[(head + i) % times.length];
			int h = (int) Math.min(40, v / 1e6);
			g.fill(4 + i, y + 42 - h, 5 + i, y + 42, v < 8_400_000 ? 0xFF40C040 : v < 16_700_000 ? 0xFFC0C040 : 0xFFC04040);
		}
	}
}
