package dev.vesuvian.mixin;

import dev.vesuvian.VulkanBootstrap;
import dev.vesuvian.terrain.RenderSectionExt;
import dev.vesuvian.terrain.SectionChanges;
import dev.vesuvian.terrain.mesh.MeshWorkers;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionRenderDispatcher.RenderSection.class)
public abstract class RenderSectionMixin implements RenderSectionExt {
	@Shadow
	private long uploadedTime;
	@Shadow
	private long fadeDuration;
	@Shadow
	volatile long sectionNode;
	@Unique
	private MeshWorkers.Task vesuvian$build, vesuvian$sort;

	@Shadow
	abstract void setSectionMesh(SectionMesh mesh);

	@Shadow
	protected abstract void cancelTasks();

	@Shadow
	public abstract void setDirty(boolean fromPlayer);

	@Inject(method = "rebuildSectionAsync", at = @At("HEAD"), cancellable = true)
	private void vesuvian$async(RenderRegionCache cache, CallbackInfo ci) {
		if (!VulkanBootstrap.active()) return;
		vesuvian$start(cache, false);
		ci.cancel();
	}

	@Inject(method = "compileSync", at = @At("HEAD"), cancellable = true)
	private void vesuvian$sync(RenderRegionCache cache, CallbackInfo ci) {
		if (!VulkanBootstrap.active()) return;
		vesuvian$start(cache, true);
		ci.cancel();
	}

	@Unique
	private void vesuvian$start(RenderRegionCache cache, boolean now) {
		cancelTasks();
		VulkanBootstrap.terrain().rebuild((SectionRenderDispatcher.RenderSection) (Object) this,
				cache.createRegion(Minecraft.getInstance().level, sectionNode), now);
	}

	@Inject(method = "resortTransparency", at = @At("HEAD"), cancellable = true)
	private void vesuvian$resort(SectionRenderDispatcher dispatcher, CallbackInfo ci) {
		if (!VulkanBootstrap.active()) return;
		VulkanBootstrap.terrain().resort((SectionRenderDispatcher.RenderSection) (Object) this);
		ci.cancel();
	}

	@Inject(method = "transparencyResortingScheduled", at = @At("HEAD"), cancellable = true)
	private void vesuvian$scheduled(CallbackInfoReturnable<Boolean> cir) {
		if (VulkanBootstrap.active()) cir.setReturnValue(vesuvian$sort != null);
	}

	@Inject(method = "cancelTasks", at = @At("HEAD"))
	private void vesuvian$cancel(CallbackInfo ci) {
		if (vesuvian$build != null) {
			vesuvian$build.cancelled = true;
			vesuvian$build = null;
			setDirty(false);
		}
		if (vesuvian$sort != null) {
			vesuvian$sort.cancelled = true;
			vesuvian$sort = null;
		}
	}

	@Inject(method = "setDirty", at = @At("HEAD"))
	private void vesuvian$dirty(boolean fromPlayer, CallbackInfo ci) {
		SectionChanges.dirty++;
	}

	@Inject(method = "reset", at = @At("HEAD"))
	private void vesuvian$reset(CallbackInfo ci) {
		SectionChanges.dirty++;
		SectionChanges.meshes++;
	}

	@Override
	public MeshWorkers.Task vesuvian$build() {
		return vesuvian$build;
	}

	@Override
	public void vesuvian$setBuild(MeshWorkers.Task task) {
		vesuvian$build = task;
	}

	@Override
	public MeshWorkers.Task vesuvian$sort() {
		return vesuvian$sort;
	}

	@Override
	public void vesuvian$setSort(MeshWorkers.Task task) {
		vesuvian$sort = task;
	}

	@Override
	public void vesuvian$install(SectionMesh mesh) {
		setSectionMesh(mesh);
	}

	@Override
	public long vesuvian$uploadedTime() {
		return uploadedTime;
	}

	@Override
	public void vesuvian$setUploadedTime(long ms) {
		uploadedTime = ms;
	}

	@Override
	public long vesuvian$fadeDuration() {
		return fadeDuration;
	}
}
