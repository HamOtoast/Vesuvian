package dev.vesuvian.terrain;

import dev.vesuvian.VulkanBootstrap;
import dev.vesuvian.config.VesuvianConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.texture.SpriteContents;

import java.util.List;

public final class SpriteAnimation {
	public interface Contents {
		boolean vesuvian$alwaysAnimate();

		long vesuvian$visibleAt();

		void vesuvian$setVisibleAt(long tick);
	}

	public interface State {
		void vesuvian$setContents(Contents contents);
	}

	private static long tick = 1;

	private SpriteAnimation() {
	}

	public static boolean active() {
		return VulkanBootstrap.active() && VesuvianConfig.get().animateOnlyVisible;
	}

	public static void beginTick() {
		if (!active()) return;
		tick++;
		List<SectionRenderDispatcher.RenderSection> visible = Minecraft.getInstance().levelRenderer.getVisibleSections();
		for (int i = 0; i < visible.size(); i++) {
			if (visible.get(i).getSectionMesh() instanceof GpuSectionMesh m && m.animated != null) {
				for (SpriteContents c : m.animated) ((Contents) c).vesuvian$setVisibleAt(tick);
			}
		}
	}

	public static boolean shouldAnimate(Contents c) {
		return c == null || c.vesuvian$alwaysAnimate() || c.vesuvian$visibleAt() == tick || tick % 10 == 0;
	}
}
