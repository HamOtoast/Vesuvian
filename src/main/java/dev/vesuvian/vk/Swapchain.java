package dev.vesuvian.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.util.ArrayDeque;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK10.*;

public final class Swapchain {
	private record Retired(long swapchain, long[] semaphores, long[] acquire, long frame) {
	}

	private final VkContext ctx;
	private final long surface;
	private final ArrayDeque<Retired> retired = new ArrayDeque<>();
	public long handle;
	public int format, width, height;
	public int ahead = 1;
	public long[] images = new long[0];
	public long[] renderDone = new long[0];
	public long[] acquire = new long[0];
	private boolean vsync = true;
	private boolean dirty = true;

	public Swapchain(VkContext ctx, long surface) {
		this.ctx = ctx;
		this.surface = surface;
	}

	public void setVsync(boolean on) {
		if (vsync != on) {
			vsync = on;
			dirty = true;
		}
	}

	public void markDirty() {
		dirty = true;
	}

	public boolean needsRecreate(int fbWidth, int fbHeight) {
		return dirty || handle == 0 || fbWidth != width || fbHeight != height;
	}

	public boolean ensure(int fbWidth, int fbHeight, long currentFrame, long completedFrame) {
		while (!retired.isEmpty() && retired.peek().frame + 4 <= completedFrame) free(retired.poll());
		if (fbWidth <= 0 || fbHeight <= 0) return false;
		if (!dirty && handle != 0 && fbWidth == width && fbHeight == height) return true;
		return create(fbWidth, fbHeight, currentFrame);
	}

	private boolean create(int w, int h, long frame) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkSurfaceCapabilitiesKHR caps = VkSurfaceCapabilitiesKHR.malloc(stack);
			check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(ctx.physical, surface, caps), "surface capabilities");
			int cw = caps.currentExtent().width(), ch = caps.currentExtent().height();
			if (cw == -1) {
				cw = Math.clamp(w, caps.minImageExtent().width(), caps.maxImageExtent().width());
				ch = Math.clamp(h, caps.minImageExtent().height(), caps.maxImageExtent().height());
			}
			if (cw == 0 || ch == 0) return false;

			var n = stack.mallocInt(1);
			check(vkGetPhysicalDeviceSurfaceFormatsKHR(ctx.physical, surface, n, null), "surface formats");
			VkSurfaceFormatKHR.Buffer fs = VkSurfaceFormatKHR.malloc(n.get(0), stack);
			check(vkGetPhysicalDeviceSurfaceFormatsKHR(ctx.physical, surface, n, fs), "surface formats");
			int fmt = fs.get(0).format(), space = fs.get(0).colorSpace();
			for (int i = 0; i < fs.remaining(); i++) {
				int f = fs.get(i).format();
				if ((f == VK_FORMAT_B8G8R8A8_UNORM || f == VK_FORMAT_R8G8B8A8_UNORM) && fs.get(i).colorSpace() == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
					fmt = f;
					space = fs.get(i).colorSpace();
					break;
				}
			}

			int want = vsync ? 1 : 2;
			int count = Math.max(vsync ? 3 : 4, caps.minImageCount() + want + (vsync ? 0 : 1));
			if (caps.maxImageCount() > 0) count = Math.min(count, caps.maxImageCount());
			VkSwapchainCreateInfoKHR ci = VkSwapchainCreateInfoKHR.calloc(stack).sType$Default()
					.surface(surface).minImageCount(count).imageFormat(fmt).imageColorSpace(space)
					.imageArrayLayers(1).imageUsage(VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT)
					.imageSharingMode(VK_SHARING_MODE_EXCLUSIVE).preTransform(caps.currentTransform())
					.compositeAlpha(VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR).presentMode(presentMode(stack)).clipped(true).oldSwapchain(handle);
			ci.imageExtent().set(cw, ch);
			var lp = stack.mallocLong(1);
			check(vkCreateSwapchainKHR(ctx.device, ci, null, lp), "vkCreateSwapchainKHR");
			if (handle != 0) retired.add(new Retired(handle, renderDone, acquire, frame));
			handle = lp.get(0);
			format = fmt;
			width = cw;
			height = ch;

			check(vkGetSwapchainImagesKHR(ctx.device, handle, n, null), "swapchain images");
			var li = stack.mallocLong(n.get(0));
			check(vkGetSwapchainImagesKHR(ctx.device, handle, n, li), "swapchain images");
			images = new long[n.get(0)];
			ahead = Math.max(1, Math.min(want, images.length - caps.minImageCount()));
			renderDone = new long[images.length];
			acquire = new long[images.length + Gfx.FRAMES + 2];
			VkSemaphoreCreateInfo si = VkSemaphoreCreateInfo.calloc(stack).sType$Default();
			for (int i = 0; i < acquire.length; i++) {
				check(vkCreateSemaphore(ctx.device, si, null, lp), "vkCreateSemaphore");
				acquire[i] = lp.get(0);
			}
			for (int i = 0; i < images.length; i++) {
				images[i] = li.get(i);
				VkDebug.name(ctx.device, VK_OBJECT_TYPE_IMAGE, images[i], "Swapchain image " + i);
				check(vkCreateSemaphore(ctx.device, si, null, lp), "vkCreateSemaphore");
				renderDone[i] = lp.get(0);
			}
			dirty = false;
			return true;
		}
	}

	private int presentMode(MemoryStack stack) {
		if (vsync) return VK_PRESENT_MODE_FIFO_KHR;
		var n = stack.mallocInt(1);
		vkGetPhysicalDeviceSurfacePresentModesKHR(ctx.physical, surface, n, null);
		var modes = stack.mallocInt(n.get(0));
		vkGetPhysicalDeviceSurfacePresentModesKHR(ctx.physical, surface, n, modes);
		boolean mailbox = false;
		for (int i = 0; i < modes.remaining(); i++) {
			if (modes.get(i) == VK_PRESENT_MODE_IMMEDIATE_KHR && !Boolean.getBoolean("vesuvian.mailbox")) return VK_PRESENT_MODE_IMMEDIATE_KHR;
			if (modes.get(i) == VK_PRESENT_MODE_MAILBOX_KHR) mailbox = true;
		}
		return mailbox ? VK_PRESENT_MODE_MAILBOX_KHR : VK_PRESENT_MODE_FIFO_KHR;
	}

	private void free(Retired r) {
		for (long s : r.semaphores) vkDestroySemaphore(ctx.device, s, null);
		for (long s : r.acquire) vkDestroySemaphore(ctx.device, s, null);
		vkDestroySwapchainKHR(ctx.device, r.swapchain, null);
	}

	public void destroy() {
		while (!retired.isEmpty()) free(retired.poll());
		if (handle != 0) free(new Retired(handle, renderDone, acquire, 0));
		vkDestroySurfaceKHR(ctx.instance, surface, null);
	}
}
