package dev.vesuvian.vk;

import dev.vesuvian.memory.StagingRing;
import dev.vesuvian.memory.TransferUploader;
import dev.vesuvian.memory.Vma;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.*;
import static org.lwjgl.vulkan.VK13.*;

public final class Gfx implements StagingRing.Timeline {
	public static final int FRAMES = 3;
	private static int queued() {
		return dev.vesuvian.config.VesuvianConfig.get().queuedFrames;
	}

	private static final class Frame {
		long pool, acquire, lastValue;
		final ArrayList<VkCommandBuffer> buffers = new ArrayList<>();
		int usedBuffers;
	}

	public final java.util.Set<AutoCloseable> live = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

	private record Deferred(long value, Runnable action) {
	}

	public final VkContext ctx;
	public final Vma vma;
	public final StagingRing staging;
	public final TransferUploader transfer;
	public final PipelineCacheFile pipelineCache;
	private final Swapchain swapchain;
	private final Presenter presenter;
	private final long window, timeline;
	private final Frame[] frames = new Frame[FRAMES];
	private final ArrayDeque<Deferred> deferred = new ArrayDeque<>();
	private int frameIndex;
	private long frameNumber;
	private VkCommandBuffer cmd;
	private long next = 1;
	private long transferSemaphore, transferValue;

	public Gfx(VkContext ctx, long window, Path cacheDir) {
		this.ctx = ctx;
		this.window = window;
		this.vma = new Vma(ctx);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var lp = stack.mallocLong(1);
			check(GLFWVulkan.glfwCreateWindowSurface(ctx.instance, window, null, lp), "glfwCreateWindowSurface");
			long surface = lp.get(0);
			var ok = stack.mallocInt(1);
			check(KHRSurface.vkGetPhysicalDeviceSurfaceSupportKHR(ctx.physical, ctx.graphicsFamily, surface, ok), "surface support");
			if (ok.get(0) == 0) throw new IllegalStateException("Graphics queue cannot present to the window");
			swapchain = new Swapchain(ctx, surface);
			boolean separate = ctx.presentQueue != ctx.graphicsQueue && dev.vesuvian.config.VesuvianConfig.get().presentThread;

			VkSemaphoreTypeCreateInfo t = VkSemaphoreTypeCreateInfo.calloc(stack).sType$Default().semaphoreType(VK_SEMAPHORE_TYPE_TIMELINE);
			check(vkCreateSemaphore(ctx.device, VkSemaphoreCreateInfo.calloc(stack).sType$Default().pNext(t.address()), null, lp), "timeline");
			timeline = lp.get(0);
			VkDebug.name(ctx.device, VK_OBJECT_TYPE_SEMAPHORE, timeline, "Graphics timeline");
			presenter = separate ? new Presenter(ctx, swapchain) : null;
			for (int i = 0; i < FRAMES; i++) {
				Frame f = frames[i] = new Frame();
				check(vkCreateCommandPool(ctx.device, VkCommandPoolCreateInfo.calloc(stack).sType$Default()
						.flags(VK_COMMAND_POOL_CREATE_TRANSIENT_BIT).queueFamilyIndex(ctx.graphicsFamily), null, lp), "vkCreateCommandPool");
				f.pool = lp.get(0);
				check(vkCreateSemaphore(ctx.device, VkSemaphoreCreateInfo.calloc(stack).sType$Default(), null, lp), "acquire semaphore");
				f.acquire = lp.get(0);
				VkDebug.name(ctx.device, VK_OBJECT_TYPE_SEMAPHORE, f.acquire, "Acquire " + i);
			}
		}
		pipelineCache = new PipelineCacheFile(ctx, cacheDir);
		staging = new StagingRing(vma, this, "Graphics staging ring", 128L << 20, VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT
				| VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);
		transfer = new TransferUploader(this, 64L << 20);
		Prof.init(this);
	}

	public VkCommandBuffer cmd() {
		if (cmd != null) return cmd;
		Frame f = frames[frameIndex];
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (f.usedBuffers == f.buffers.size()) {
				PointerBuffer pp = stack.mallocPointer(1);
				check(vkAllocateCommandBuffers(ctx.device, VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
						.commandPool(f.pool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1), pp), "vkAllocateCommandBuffers");
				f.buffers.add(new VkCommandBuffer(pp.get(0), ctx.device));
			}
			cmd = f.buffers.get(f.usedBuffers++);
			check(vkBeginCommandBuffer(cmd, VkCommandBufferBeginInfo.calloc(stack).sType$Default()
					.flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "vkBeginCommandBuffer");
		}
		return cmd;
	}

	public Runnable endRendering = () -> {
	};
	public int epoch;

	public VkCommandBuffer outside() {
		endRendering.run();
		return cmd();
	}

	public boolean recording() {
		return cmd != null;
	}

	public long frameNumber() {
		return frameNumber;
	}

	public int frameSlot() {
		return frameIndex;
	}

	@Override
	public long pending() {
		return next;
	}

	@Override
	public long completed() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var lp = stack.mallocLong(1);
			check(vkGetSemaphoreCounterValue(ctx.device, timeline, lp), "timeline value");
			return lp.get(0);
		}
	}

	@Override
	public void submitAndWait(long value) {
		if (value >= next) flush();
		wait(Math.min(value, next - 1), -1L);
	}

	public boolean wait(long value, long timeoutNanos) {
		if (value <= 0) return true;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int r = vkWaitSemaphores(ctx.device, VkSemaphoreWaitInfo.calloc(stack).sType$Default().semaphoreCount(1)
					.pSemaphores(stack.longs(timeline)).pValues(stack.longs(value)), timeoutNanos);
			if (r == VK_TIMEOUT) return false;
			check(r, "vkWaitSemaphores");
			return true;
		}
	}

	public void waitForTransfer(long semaphore, long value) {
		transferSemaphore = semaphore;
		transferValue = value;
	}

	public void defer(Runnable action) {
		deferred.add(new Deferred(next, action));
	}

	private void runDeferred() {
		long done = completed();
		while (!deferred.isEmpty() && deferred.peek().value <= done) deferred.poll().action.run();
	}

	public long flush() {
		endRendering.run();
		transfer.submitPending();
		cmd();
		return submit(0, 0);
	}

	private long submit(long acquireSemaphore, long renderDone) {
		check(vkEndCommandBuffer(cmd), "vkEndCommandBuffer");
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkSemaphoreSubmitInfo.Buffer waits = VkSemaphoreSubmitInfo.calloc(2, stack);
			int w = 0;
			if (acquireSemaphore != 0) waits.get(w++).sType$Default().semaphore(acquireSemaphore).stageMask(VK_PIPELINE_STAGE_2_BLIT_BIT);
			if (transferSemaphore != 0) waits.get(w++).sType$Default().semaphore(transferSemaphore).value(transferValue).stageMask(VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT);
			waits.limit(w);
			VkSemaphoreSubmitInfo.Buffer signals = VkSemaphoreSubmitInfo.calloc(renderDone != 0 ? 2 : 1, stack);
			signals.get(0).sType$Default().semaphore(timeline).value(next).stageMask(VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT);
			if (renderDone != 0) signals.get(1).sType$Default().semaphore(renderDone).stageMask(VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT);
			VkCommandBufferSubmitInfo.Buffer cb = VkCommandBufferSubmitInfo.calloc(1, stack);
			cb.get(0).sType$Default().commandBuffer(cmd);
			VkSubmitInfo2.Buffer s = VkSubmitInfo2.calloc(1, stack);
			s.get(0).sType$Default().pWaitSemaphoreInfos(waits).pSignalSemaphoreInfos(signals).pCommandBufferInfos(cb);
			check(vkQueueSubmit2(ctx.graphicsQueue, s, 0), "vkQueueSubmit2");
		}
		cmd = null;
		epoch++;
		transferSemaphore = 0;
		frames[frameIndex].lastValue = next;
		return next++;
	}

	public void endFrame(long source, int srcWidth, int srcHeight) {
		endRendering.run();
		transfer.submitPending();
		cmd();
		Prof.mark("present");
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var w = stack.mallocInt(1);
			var h = stack.mallocInt(1);
			GLFW.glfwGetFramebufferSize(window, w, h);
			boolean minimized = w.get(0) <= 0 || h.get(0) <= 0;
			if (presenter != null && !minimized) {
				if (presenter.stale()) swapchain.markDirty();
				if (presenter.running() && swapchain.needsRecreate(w.get(0), h.get(0))) presenter.quiesce();
			}
			boolean presented = source != 0 && swapchain.ensure(w.get(0), h.get(0), next, completed());
			var idx = stack.mallocInt(1);
			long acquireSemaphore = frames[frameIndex].acquire;
			if (presented && presenter != null) {
				if (!presenter.running()) presenter.start();
				Presenter.Acquired a = presenter.take();
				if (a == null) {
					swapchain.markDirty();
					presenter.quiesce();
					presented = false;
				} else {
					idx.put(0, a.index());
					acquireSemaphore = a.semaphore();
				}
			} else if (presented) {
				int r = vkAcquireNextImageKHR(ctx.device, swapchain.handle, -1L, acquireSemaphore, 0, idx);
				if (r == VK_ERROR_OUT_OF_DATE_KHR) {
					swapchain.markDirty();
					presented = false;
				} else if (r != VK_SUBOPTIMAL_KHR) {
					check(r, "vkAcquireNextImageKHR");
				}
			}
			if (presented) {
				int i = idx.get(0);
				long image = swapchain.images[i];
				imageBarrier(image, VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
						VK_PIPELINE_STAGE_2_BLIT_BIT, 0, VK_PIPELINE_STAGE_2_BLIT_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT);
				VkImageBlit.Buffer blit = VkImageBlit.calloc(1, stack);
				VkImageBlit b = blit.get(0);
				b.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
				b.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
				b.srcOffsets(0).set(0, srcHeight, 0);
				b.srcOffsets(1).set(srcWidth, 0, 1);
				b.dstOffsets(0).set(0, 0, 0);
				b.dstOffsets(1).set(swapchain.width, swapchain.height, 1);
				vkCmdBlitImage(cmd, source, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, blit, VK_FILTER_NEAREST);
				imageBarrier(image, VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
						VK_PIPELINE_STAGE_2_BLIT_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_2_NONE, 0);
				Prof.gpu("end");
				submit(acquireSemaphore, swapchain.renderDone[i]);
				if (presenter != null) {
					presenter.present(i);
				} else {
					int r = vkQueuePresentKHR(ctx.graphicsQueue, VkPresentInfoKHR.calloc(stack).sType$Default()
							.pWaitSemaphores(stack.longs(swapchain.renderDone[i])).swapchainCount(1)
							.pSwapchains(stack.longs(swapchain.handle)).pImageIndices(idx));
					if (r == VK_ERROR_OUT_OF_DATE_KHR || r == VK_SUBOPTIMAL_KHR) swapchain.markDirty();
					else check(r, "vkQueuePresentKHR");
				}
			} else {
				Prof.gpu("end");
				submit(0, 0);
			}
		}
		Prof.cpu("wait for gpu / vsync");
		staging.close(next - 1);
		frameNumber++;
		frameIndex = (frameIndex + 1) % FRAMES;
		Frame f = frames[frameIndex];
		wait(f.lastValue, -1L);
		wait(frames[(frameIndex - queued() + FRAMES) % FRAMES].lastValue, -1L);
		check(vkResetCommandPool(ctx.device, f.pool, 0), "vkResetCommandPool");
		f.usedBuffers = 0;
		runDeferred();
		Prof.collect(frameIndex);
		Prof.cpu("game tick, input, other");
	}

	public void setVsync(boolean on) {
		swapchain.setVsync(on);
	}

	public void imageBarrier(long image, int aspect, int from, int to, long srcStage, long srcAccess, long dstStage, long dstAccess) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageMemoryBarrier2.Buffer b = VkImageMemoryBarrier2.calloc(1, stack);
			b.get(0).sType$Default().image(image).oldLayout(from).newLayout(to)
					.srcStageMask(srcStage).srcAccessMask(srcAccess).dstStageMask(dstStage).dstAccessMask(dstAccess)
					.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
					.subresourceRange().aspectMask(aspect).levelCount(VK_REMAINING_MIP_LEVELS).layerCount(VK_REMAINING_ARRAY_LAYERS);
			vkCmdPipelineBarrier2(outside(), VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(b));
		}
	}

	public void memoryBarrier(long srcStage, long srcAccess, long dstStage, long dstAccess) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkMemoryBarrier2.Buffer b = VkMemoryBarrier2.calloc(1, stack);
			b.get(0).sType$Default().srcStageMask(srcStage).srcAccessMask(srcAccess).dstStageMask(dstStage).dstAccessMask(dstAccess);
			vkCmdPipelineBarrier2(outside(), VkDependencyInfo.calloc(stack).sType$Default().pMemoryBarriers(b));
		}
	}

	public void fullBarrier() {
		memoryBarrier(VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, VK_ACCESS_2_MEMORY_WRITE_BIT,
				VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, VK_ACCESS_2_MEMORY_READ_BIT | VK_ACCESS_2_MEMORY_WRITE_BIT);
	}

	public void closeLive() {
		for (AutoCloseable c : new ArrayList<>(live)) {
			try {
				c.close();
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		}
	}

	public void drain() {
		if (presenter != null) presenter.quiesce();
		flush();
		vkDeviceWaitIdle(ctx.device);
		while (!deferred.isEmpty()) deferred.poll().action.run();
	}

	public void destroy() {
		drain();
		transfer.destroy();
		staging.destroy();
		pipelineCache.destroy();
		swapchain.destroy();
		for (Frame f : frames) {
			vkDestroyCommandPool(ctx.device, f.pool, null);
			vkDestroySemaphore(ctx.device, f.acquire, null);
		}
		vkDestroySemaphore(ctx.device, timeline, null);
		vma.destroy();
	}
}
