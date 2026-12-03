package dev.vesuvian.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderPass;
import dev.vesuvian.VulkanBootstrap;
import dev.vesuvian.config.VesuvianConfig;
import dev.vesuvian.entity.EntityCache;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import dev.vesuvian.terrain.SectionChanges;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.EnumMap;
import java.util.List;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
	@Shadow
	@Final
	private ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections;
	@Shadow
	private SectionRenderDispatcher sectionRenderDispatcher;
	@Unique
	private final ObjectArrayList<SectionRenderDispatcher.RenderSection> vesuvian$withBlockEntities = new ObjectArrayList<>();
	@Unique
	private long vesuvian$compileSeen = -1, vesuvian$blockEntitySeen = -1;
	@Unique
	private int vesuvian$compileSize, vesuvian$blockEntitySize, vesuvian$idleFrames, vesuvian$stillFrames;
	@Unique
	private BlockPos vesuvian$lastSortPos = BlockPos.ZERO;
	@Unique
	private EnumMap<ChunkSectionLayer, List<RenderPass.Draw<GpuBufferSlice[]>>> vesuvian$none;

	@Shadow
	protected abstract void scheduleTranslucentSectionResort(Vec3 camera);

	@Shadow
	@Final
	private LevelRenderState levelRenderState;
	@Unique
	private boolean vesuvian$glowing;

	@Inject(method = "doEntityOutline", at = @At("HEAD"), cancellable = true)
	private void vesuvian$outline(CallbackInfo ci) {
		if (VulkanBootstrap.active() && !vesuvian$glowing && VesuvianConfig.get().skipEmptyOutline) ci.cancel();
	}

	@Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/state/LevelRenderState;reset()V"))
	private void vesuvian$rememberGlow(CallbackInfo ci) {
		vesuvian$glowing = levelRenderState.haveGlowingEntities;
	}

	@WrapOperation(method = "extractVisibleEntities", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/LevelRenderer;extractEntity(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;"))
	private EntityRenderState vesuvian$reuseState(LevelRenderer self, Entity entity, float partial, Operation<EntityRenderState> original, @Local(argsOnly = true) Camera camera) {
		double d = entity.distanceToSqr(camera.position());
		EntityRenderState state = EntityCache.reuse(entity, d);
		if (state != null) return state;
		state = original.call(self, entity, partial);
		EntityCache.store(entity, state, d);
		return state;
	}

	@ModifyArg(method = "addSkyPass", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/framegraph/FramePass;executes(Ljava/lang/Runnable;)V"))
	private Runnable vesuvian$sky(Runnable original) {
		Runnable draw = vesuvian$timed("sky", original);
		if (dev.vesuvian.backend.PackRenderer.on()) return vesuvian$phase(draw, dev.vesuvian.backend.PackRenderer.Phase.SKY);
		return VulkanBootstrap.active() && VesuvianConfig.get().skyAfterTerrain ? () -> VulkanBootstrap.terrain().deferSky(draw) : draw;
	}

	@Unique
	private static Runnable vesuvian$phase(Runnable draw, dev.vesuvian.backend.PackRenderer.Phase phase) {
		return () -> {
			dev.vesuvian.backend.PackRenderer pr = dev.vesuvian.backend.PackRenderer.get();
			if (pr != null && phase == dev.vesuvian.backend.PackRenderer.Phase.WEATHER) pr.runDeferred();
			if (pr != null) pr.setPhase(phase);
			if (pr != null && phase == dev.vesuvian.backend.PackRenderer.Phase.SKY) pr.drawHorizon();
			draw.run();
		};
	}

	@ModifyArg(method = "addParticlesPass", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/framegraph/FramePass;executes(Ljava/lang/Runnable;)V"))
	private Runnable vesuvian$particles(Runnable draw) {
		draw = vesuvian$timed("particles", draw);
		return dev.vesuvian.backend.PackRenderer.on() ? vesuvian$phase(draw, dev.vesuvian.backend.PackRenderer.Phase.PARTICLES) : draw;
	}

	@ModifyArg(method = "addCloudsPass", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/framegraph/FramePass;executes(Ljava/lang/Runnable;)V"))
	private Runnable vesuvian$clouds(Runnable draw) {
		draw = vesuvian$timed("clouds", draw);
		return dev.vesuvian.backend.PackRenderer.on() ? vesuvian$phase(draw, dev.vesuvian.backend.PackRenderer.Phase.CLOUDS) : draw;
	}

	@ModifyArg(method = "addWeatherPass", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/framegraph/FramePass;executes(Ljava/lang/Runnable;)V"))
	private Runnable vesuvian$weather(Runnable draw) {
		Runnable timed = vesuvian$timed("weather", draw);
		return dev.vesuvian.backend.PackRenderer.on() ? vesuvian$phase(timed, dev.vesuvian.backend.PackRenderer.Phase.WEATHER) : timed;
	}

	@ModifyArg(method = "addLateDebugPass", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/framegraph/FramePass;executes(Ljava/lang/Runnable;)V"))
	private Runnable vesuvian$lateDebug(Runnable draw) {
		draw = vesuvian$timed("outlines & debug", draw);
		return dev.vesuvian.backend.PackRenderer.on() ? vesuvian$phase(draw, dev.vesuvian.backend.PackRenderer.Phase.DEBUG) : draw;
	}

	@ModifyArg(method = "addMainPass", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/framegraph/FramePass;executes(Ljava/lang/Runnable;)V"))
	private Runnable vesuvian$main(Runnable draw) {
		return vesuvian$timed("main pass setup", draw);
	}

	@Unique
	private static Runnable vesuvian$timed(String name, Runnable draw) {
		if (!dev.vesuvian.vk.Prof.ON) return draw;
		return () -> {
			dev.vesuvian.vk.Prof.mark(name);
			draw.run();
		};
	}

	@Inject(method = "extractVisibleEntities", at = @At("HEAD"))
	private void vesuvian$profEntities(CallbackInfo ci) {
		dev.vesuvian.vk.Prof.cpu("entity extract");
	}

	@Inject(method = "extractVisibleBlockEntities", at = @At("HEAD"))
	private void vesuvian$profBlockEntities(CallbackInfo ci) {
		dev.vesuvian.vk.Prof.cpu("block entity extract");
	}

	@Inject(method = "renderLevel", at = @At("HEAD"))
	private void vesuvian$matrices(GraphicsResourceAllocator allocator, DeltaTracker delta, boolean outline, Camera camera, Matrix4f modelView, Matrix4f projection,
			Matrix4f cullProjection, GpuBufferSlice fog, Vector4f fogColor, boolean sky, CallbackInfo ci) {
		dev.vesuvian.vk.Prof.mark("culling & section graph");
		if (VulkanBootstrap.active()) VulkanBootstrap.terrain().setMatrices(modelView, projection, camera.position());
		dev.vesuvian.backend.PackRenderer pr = dev.vesuvian.backend.PackRenderer.get();
		if (pr != null) pr.beginLevel(camera, modelView, projection, fogColor, fog, delta.getGameTimeDeltaPartialTick(false));
	}

	@Inject(method = "prepareChunkRenders", at = @At("HEAD"), cancellable = true)
	private void vesuvian$prepare(Matrix4fc modelView, double x, double y, double z, CallbackInfoReturnable<ChunkSectionsToRender> cir) {
		if (!VulkanBootstrap.active()) return;
		dev.vesuvian.vk.Prof.mark("terrain gpu cull & uploads");
		VulkanBootstrap.terrain().beginFrame(modelView);
		if (vesuvian$none == null) {
			vesuvian$none = new EnumMap<>(ChunkSectionLayer.class);
			for (ChunkSectionLayer l : ChunkSectionLayer.values()) vesuvian$none.put(l, List.of());
		}
		cir.setReturnValue(new ChunkSectionsToRender(
				Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView(), vesuvian$none, 0, new GpuBufferSlice[0]));
	}

	@Inject(method = "applyFrustum", at = @At("TAIL"))
	private void vesuvian$visibleChanged(Frustum frustum, CallbackInfo ci) {
		SectionChanges.visible++;
	}

	@Inject(method = "compileSections", at = @At("HEAD"), cancellable = true)
	private void vesuvian$compile(Camera camera, CallbackInfo ci) {
		if (!VulkanBootstrap.active()) return;
		dev.vesuvian.vk.Prof.cpu("chunk build scheduling");
		long seen = SectionChanges.visible + SectionChanges.dirty;
		if (seen == vesuvian$compileSeen && visibleSections.size() == vesuvian$compileSize && ++vesuvian$idleFrames < 16) {
			sectionRenderDispatcher.uploadAllPendingUploads();
			scheduleTranslucentSectionResort(camera.position());
			ci.cancel();
			return;
		}
		vesuvian$idleFrames = 0;
		vesuvian$compileSeen = seen;
		vesuvian$compileSize = visibleSections.size();
	}

	@Inject(method = "scheduleTranslucentSectionResort", at = @At("HEAD"), cancellable = true)
	private void vesuvian$resort(Vec3 camera, CallbackInfo ci) {
		if (!VulkanBootstrap.active()) return;
		BlockPos pos = BlockPos.containing(camera);
		vesuvian$stillFrames = pos.equals(vesuvian$lastSortPos) ? vesuvian$stillFrames + 1 : 0;
		vesuvian$lastSortPos = pos;
		ci.cancel();
		vesuvian$refreshLists(visibleSections);
		int n = vesuvian$translucent.size();
		if (n == 0 || vesuvian$stillFrames > 40) return;
		TranslucencyPointOfView pov = new TranslucencyPointOfView();
		boolean moved = vesuvian$stillFrames == 0;
		for (SectionRenderDispatcher.RenderSection s : nearbyVisibleSections) scheduleResort(s, pov, camera, moved, true);
		for (int k = Math.max(n / 8, 15); k > 0; k--) scheduleResort(vesuvian$translucent.get(vesuvian$next++ % n), pov, camera, moved, false);
		vesuvian$next %= n;
	}

	@Shadow
	@Final
	private ObjectArrayList<SectionRenderDispatcher.RenderSection> nearbyVisibleSections;
	@Unique
	private final ObjectArrayList<SectionRenderDispatcher.RenderSection> vesuvian$translucent = new ObjectArrayList<>();
	@Unique
	private int vesuvian$next;

	@Shadow
	protected abstract void scheduleResort(SectionRenderDispatcher.RenderSection section, TranslucencyPointOfView pov, Vec3 camera, boolean moved, boolean nearby);

	@Unique
	private void vesuvian$refreshLists(ObjectArrayList<SectionRenderDispatcher.RenderSection> list) {
		long seen = SectionChanges.visible + SectionChanges.meshes;
		if (seen == vesuvian$blockEntitySeen && list.size() == vesuvian$blockEntitySize) return;
		vesuvian$blockEntitySeen = seen;
		vesuvian$blockEntitySize = list.size();
		vesuvian$withBlockEntities.clear();
		vesuvian$translucent.clear();
		for (int i = 0; i < list.size(); i++) {
			SectionRenderDispatcher.RenderSection s = list.get(i);
			SectionMesh mesh = s.getSectionMesh();
			if (!mesh.getRenderableBlockEntities().isEmpty()) vesuvian$withBlockEntities.add(s);
			if (mesh.hasTranslucentGeometry()) vesuvian$translucent.add(s);
		}
	}

	@Redirect(method = "extractVisibleBlockEntities", at = @At(value = "INVOKE",
			target = "Lit/unimi/dsi/fastutil/objects/ObjectArrayList;iterator()Lit/unimi/dsi/fastutil/objects/ObjectListIterator;", remap = false))
	private ObjectListIterator<SectionRenderDispatcher.RenderSection> vesuvian$blockEntities(ObjectArrayList<SectionRenderDispatcher.RenderSection> list) {
		if (!VulkanBootstrap.active()) return list.iterator();
		vesuvian$refreshLists(list);
		return vesuvian$withBlockEntities.iterator();
	}
}
