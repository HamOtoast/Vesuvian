package dev.vesuvian.hud;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.vesuvian.VulkanBootstrap;
import dev.vesuvian.config.VesuvianConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

import java.util.OptionalInt;

public final class HudCache {
	public enum Mode {
		OFF,
		REDRAW,
		REUSE
	}

	private static final RenderPipeline COMPOSITE = RenderPipeline.builder()
			.withLocation(Identifier.fromNamespaceAndPath("vesuvian", "pipeline/hud_composite"))
			.withVertexShader("core/screenquad").withFragmentShader("core/blit_screen").withSampler("InSampler")
			.withBlend(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA).withDepthWrite(false).withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
			.withVertexFormat(DefaultVertexFormat.EMPTY, VertexFormat.Mode.TRIANGLES).build();

	private static Mode mode = Mode.OFF;
	private static TextureTarget target;
	private static long drawnAt;
	private static boolean redirect;
	private static boolean skipDirect;

	private HudCache() {
	}

	public static void beginFrame() {
		mode = Mode.OFF;
	}

	public static Mode decide() {
		Minecraft mc = Minecraft.getInstance();
		int setting = VesuvianConfig.get().hudCacheMode;
		if (!VulkanBootstrap.active() || setting == 0 || setting == 1 && !mc.getDebugOverlay().showDebugScreen() || mc.screen != null || mc.getOverlay() != null || mc.options.hideGui) {
			drawnAt = 0;
			return mode = Mode.OFF;
		}
		RenderTarget main = mc.getMainRenderTarget();
		if (target == null || target.width != main.width || target.height != main.height) {
			if (target == null) target = new TextureTarget("Vesuvian HUD", main.width, main.height, true);
			else target.resize(main.width, main.height);
			drawnAt = 0;
		}
		long now = System.nanoTime();
		if (drawnAt != 0 && now - drawnAt < 1_000_000_000L / VesuvianConfig.get().hudRate) return mode = Mode.REUSE;
		drawnAt = now;
		return mode = Mode.REDRAW;
	}

	public static Mode mode() {
		return mode;
	}

	public static void setSkipDirect(boolean skip) {
		skipDirect = skip;
	}

	public static boolean skipDirect() {
		return skipDirect;
	}

	public static void beginRedraw() {
		RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(target.getColorTexture(), 0, target.getDepthTexture(), 1.0);
		redirect = true;
	}

	public static void endRedraw() {
		redirect = false;
	}

	public static RenderTarget guiTarget(RenderTarget main) {
		return redirect ? target : main;
	}

	public static void composite() {
		RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
		try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "HUD composite", main.getColorTextureView(), OptionalInt.empty())) {
			pass.setPipeline(COMPOSITE);
			pass.bindTexture("InSampler", target.getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
			pass.draw(0, 3);
		}
	}
}
