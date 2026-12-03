package dev.vesuvian.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPresentInfoKHR;

import java.util.concurrent.ArrayBlockingQueue;

import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

final class Presenter {
	record Acquired(int index, long semaphore) {
	}

	private record Job(int index, boolean stop) {
	}

	private final VkContext ctx;
	private final Swapchain swapchain;
	private final ArrayBlockingQueue<Acquired> acquired = new ArrayBlockingQueue<>(16);
	private final ArrayBlockingQueue<Job> jobs = new ArrayBlockingQueue<>(16);
	private Thread thread;
	private volatile boolean stale;
	private volatile RuntimeException failure;

	Presenter(VkContext ctx, Swapchain swapchain) {
		this.ctx = ctx;
		this.swapchain = swapchain;
	}

	boolean running() {
		return thread != null;
	}

	boolean stale() {
		return stale;
	}

	void start() {
		stale = false;
		acquired.clear();
		jobs.clear();
		thread = new Thread(this::run, "Vesuvian present");
		thread.setDaemon(true);
		thread.start();
	}

	Acquired take() {
		try {
			Acquired a = acquired.take();
			if (failure != null) throw failure;
			return a.index < 0 ? null : a;
		} catch (InterruptedException e) {
			throw new IllegalStateException(e);
		}
	}

	void present(int index) {
		jobs.add(new Job(index, false));
	}

	void quiesce() {
		if (thread == null) return;
		jobs.add(new Job(0, true));
		try {
			thread.join();
		} catch (InterruptedException e) {
			throw new IllegalStateException(e);
		}
		thread = null;
	}

	private void run() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var idx = stack.mallocInt(1);
			var wait = stack.mallocLong(1);
			VkPresentInfoKHR info = VkPresentInfoKHR.calloc(stack).sType$Default().swapchainCount(1)
					.pWaitSemaphores(wait).pSwapchains(stack.longs(swapchain.handle)).pImageIndices(idx);
			int next = 0;
			boolean acquiring = true;
			int ahead = 0;
			while (true) {
				while (acquiring && ahead < swapchain.ahead) {
					long semaphore = swapchain.acquire[next];
					next = (next + 1) % swapchain.acquire.length;
					int r = vkAcquireNextImageKHR(ctx.device, swapchain.handle, -1L, semaphore, 0, idx);
					if (r == VK_SUCCESS || r == VK_SUBOPTIMAL_KHR) {
						if (r == VK_SUBOPTIMAL_KHR) stale = true;
						acquired.put(new Acquired(idx.get(0), semaphore));
						ahead++;
					} else {
						stale = true;
						acquiring = false;
						if (r != VK_ERROR_OUT_OF_DATE_KHR) failure = new VkCheck.VulkanException("vkAcquireNextImageKHR failed: " + r, r);
						acquired.put(new Acquired(-1, 0));
					}
				}
				Job job = jobs.take();
				if (job.stop) return;
				ahead--;
				idx.put(0, job.index);
				wait.put(0, swapchain.renderDone[job.index]);
				int r = vkQueuePresentKHR(ctx.presentQueue, info);
				if (r == VK_ERROR_OUT_OF_DATE_KHR || r == VK_SUBOPTIMAL_KHR) stale = true;
				else if (r != VK_SUCCESS) {
					stale = true;
					acquiring = false;
					failure = new VkCheck.VulkanException("vkQueuePresentKHR failed: " + r, r);
					acquired.put(new Acquired(-1, 0));
				}
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
