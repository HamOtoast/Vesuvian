package dev.vesuvian.mixin;

import dev.vesuvian.VulkanBootstrap;
import dev.vesuvian.config.ConfigScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(OptionsSubScreen.class)
public abstract class VideoSettingsScreenMixin extends Screen {
	protected VideoSettingsScreenMixin(Component title) {
		super(title);
	}

	@Inject(method = "init", at = @At("TAIL"))
	private void vesuvian$button(CallbackInfo ci) {
		if (!((Object) this instanceof VideoSettingsScreen) || !VulkanBootstrap.active()) return;
		addRenderableWidget(Button.builder(Component.literal("Vesuvian..."), b -> minecraft.setScreen(new ConfigScreen(this)))
				.bounds(width - 84, 6, 78, 20).build());
		addRenderableWidget(Button.builder(Component.literal("Shaders..."), b -> minecraft.setScreen(new dev.vesuvian.config.ShaderPackScreen(this)))
				.bounds(6, 6, 78, 20).build());
	}
}
