package dev.vesuvian.memory;

import dev.vesuvian.vk.Gfx;
import dev.vesuvian.vk.VkContext;
import dev.vesuvian.vk.VkDebug;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.*;
import static org.lwjgl.vulkan.VK13.*;

public final class TransferUploader implements StagingRing.Timeline {
	private static final int SLOTS = 4;
	private final Gfx gfx;
	private final VkContext ctx;
	private final long timeline;
	private final long[] pools = new long[SLOTS];
	private final VkCommandBuffer[] cmds = new VkCommandBuffer[SLOTS];
	private final long[] slotValue = new long[SLOTS];
	private final StagingRing ring;
	private int slot;
	private long next = 1;
	private boolean recording;
	private long ranges;
	private int rangeCount, rangeCapacity = 256;

	public TransferUploader(Gfx gfx, long ringBytes) {
		this.gfx = gfx;
		this.ctx = gfx.ctx;
		this.ranges = MemoryUtil.nmemAllocChecked(rangeCapacity * 24L);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var lp = stack.mallocLong(1);
			VkSemaphoreTypeCreateInfo t = VkSemaphoreTypeCreateInfo.calloc(stack).sType$Default().semaphoreType(VK_SEMAPHORE_TYPE_TIMELINE);
			check(vkCreateSemaphore(ctx.device, VkSemaphoreCreateInfo.calloc(stack).sType$Default().pNext(t.address()), null, lp), "transfer timeline");
			timeline = lp.get(0);
			VkDebug.name(ctx.device, VK_OBJECT_TYPE_SEMAPHORE, timeline, "Transfer timeline");
			PointerBuffer pp = stack.mallocPointer(1);
			for (int i = 0; i < SLOTS; i++) {
				check(vkCreateCommandPool(ctx.device, VkCommandPoolCreateInfo.calloc(stack).sType$Default()
						.flags(VK_COMMAND_POOL_CREATE_TRANSIENT_BIT).queueFamilyIndex(ctx.transferFamily), null, lp), "transfer pool");
				pools[i] = lp.get(0);
				check(vkAllocateCommandBuffers(ctx.device, VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
						.commandPool(pools[i]).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1), pp), "transfer cmd");
				cmds[i] = new VkCommandBuffer(pp.get(0), ctx.device);
			}
		}
		ring = new StagingRing(gfx.vma, this, "Transfer staging ring", ringBytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
	}

	public void upload(long src, long size, long dstBuffer, long dstOffset) {
		long done = 0, chunk = ring.maxAllocation();
		while (done < size) {
			long n = Math.min(chunk, size - done);
			long so = ring.allocate(n, 16);
			MemoryUtil.memCopy(src + done, ring.pointer(so), n);
			begin();
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkBufferCopy.Buffer c = VkBufferCopy.malloc(1, stack);
				c.get(0).set(so, dstOffset + done, n);
				vkCmdCopyBuffer(cmds[slot], ring.handle(), dstBuffer, c);
			}
			addRange(dstBuffer, dstOffset + done, n);
			done += n;
		}
	}

	private void addRange(long buffer, long offset, long size) {
		if (rangeCount == rangeCapacity) {
			rangeCapacity *= 2;
			ranges = MemoryUtil.nmemReallocChecked(ranges, rangeCapacity * 24L);
		}
		long p = ranges + rangeCount++ * 24L;
		MemoryUtil.memPutLong(p, buffer);
		MemoryUtil.memPutLong(p + 8, offset);
		MemoryUtil.memPutLong(p + 16, size);
	}

	private void begin() {
		if (recording) return;
		slot = (int) (next % SLOTS);
		waitValue(slotValue[slot]);
		check(vkResetCommandPool(ctx.device, pools[slot], 0), "reset transfer pool");
		try (MemoryStack stack = MemoryStack.stackPush()) {
			check(vkBeginCommandBuffer(cmds[slot], VkCommandBufferBeginInfo.calloc(stack).sType$Default()
					.flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "begin transfer");
		}
		recording = true;
	}

	public void submitPending() {
		if (!recording) return;
		boolean transferOwnership = ctx.transferFamily != ctx.graphicsFamily;
		int srcFamily = transferOwnership ? ctx.transferFamily : VK_QUEUE_FAMILY_IGNORED;
		int dstFamily = transferOwnership ? ctx.graphicsFamily : VK_QUEUE_FAMILY_IGNORED;
		VkBufferMemoryBarrier2.Buffer b = VkBufferMemoryBarrier2.calloc(rangeCount);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			for (int i = 0; i < rangeCount; i++) {
				long p = ranges + i * 24L;
				b.get(i).sType$Default().buffer(MemoryUtil.memGetLong(p)).offset(MemoryUtil.memGetLong(p + 8)).size(MemoryUtil.memGetLong(p + 16))
						.srcQueueFamilyIndex(srcFamily).dstQueueFamilyIndex(dstFamily)
						.srcStageMask(VK_PIPELINE_STAGE_2_COPY_BIT).srcAccessMask(VK_ACCESS_2_TRANSFER_WRITE_BIT);
			}
			VkDependencyInfo dep = VkDependencyInfo.calloc(stack).sType$Default().pBufferMemoryBarriers(b);
			if (transferOwnership) vkCmdPipelineBarrier2(cmds[slot], dep);
			check(vkEndCommandBuffer(cmds[slot]), "end transfer");

			VkSemaphoreSubmitInfo.Buffer sig = VkSemaphoreSubmitInfo.calloc(1, stack);
			sig.get(0).sType$Default().semaphore(timeline).value(next).stageMask(VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT);
			VkCommandBufferSubmitInfo.Buffer cb = VkCommandBufferSubmitInfo.calloc(1, stack);
			cb.get(0).sType$Default().commandBuffer(cmds[slot]);
			VkSubmitInfo2.Buffer s = VkSubmitInfo2.calloc(1, stack);
			s.get(0).sType$Default().pCommandBufferInfos(cb).pSignalSemaphoreInfos(sig);
			check(vkQueueSubmit2(ctx.transferQueue, s, 0), "transfer submit");
			slotValue[slot] = next;
			ring.close(next);
			gfx.waitForTransfer(timeline, next);
			next++;
			recording = false;

			for (int i = 0; i < rangeCount; i++) {
				b.get(i).srcStageMask(VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT).srcAccessMask(0)
						.dstStageMask(VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT).dstAccessMask(VK_ACCESS_2_MEMORY_READ_BIT);
			}
			vkCmdPipelineBarrier2(gfx.outside(), dep);
		} finally {
			b.free();
		}
		rangeCount = 0;
	}

	@Override
	public long pending() {
		return next;
	}

	@Override
	public long completed() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var lp = stack.mallocLong(1);
			check(vkGetSemaphoreCounterValue(ctx.device, timeline, lp), "transfer value");
			return lp.get(0);
		}
	}

	@Override
	public void submitAndWait(long value) {
		if (value >= next) submitPending();
		waitValue(Math.min(value, next - 1));
	}

	private void waitValue(long value) {
		if (value <= 0) return;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			check(vkWaitSemaphores(ctx.device, VkSemaphoreWaitInfo.calloc(stack).sType$Default().semaphoreCount(1)
					.pSemaphores(stack.longs(timeline)).pValues(stack.longs(value)), -1L), "transfer wait");
		}
	}

	public void destroy() {
		ring.destroy();
		for (long p : pools) vkDestroyCommandPool(ctx.device, p, null);
		vkDestroySemaphore(ctx.device, timeline, null);
		MemoryUtil.nmemFree(ranges);
	}
}
