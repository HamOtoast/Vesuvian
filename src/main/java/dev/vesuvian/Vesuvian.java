package dev.vesuvian;

import dev.vesuvian.config.DebugOverlay;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Vesuvian implements ClientModInitializer {
	public static final Logger LOG = LoggerFactory.getLogger("Vesuvian");

	@Override
	public void onInitializeClient() {
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("vesuvian", "overlay"), (graphics, delta) -> DebugOverlay.render(graphics));
	}
}
