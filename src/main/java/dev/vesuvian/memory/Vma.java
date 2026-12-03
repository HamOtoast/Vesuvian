package dev.vesuvian.memory;

import dev.vesuvian.vk.VkContext;
import dev.vesuvian.vk.VkDebug;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.*;
import org.lwjgl.vulkan.*;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.*;

public final class Vma {
	public enum Kind {
		DEVICE,
		UPLOAD,
		READBACK
	}

	public static final class Buffer {
		public final long handle, allocation, size, mapped, address;

		Buffer(long handle, long allocation, long size, long mapped, long address) {
			this.handle = handle;
			this.allocation = allocation;
			this.size = size;
			this.mapped = mapped;
			this.address = address;
		}
	}

	public static final class Image {
		public final long handle, allocation;

		Image(long handle, long allocation) {
			this.handle = handle;
			this.allocation = allocation;
		}
	}

	private final VkContext ctx;
	private final long allocator;

	public Vma(VkContext ctx) {
		this.ctx = ctx;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VmaVulkanFunctions fn = VmaVulkanFunctions.calloc(stack).set(ctx.instance, ctx.device);
			int flags = VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT;
			if (ctx.memoryBudget) flags |= VMA_ALLOCATOR_CREATE_EXT_MEMORY_BUDGET_BIT;
			PointerBuffer pp = stack.mallocPointer(1);
			check(vmaCreateAllocator(VmaAllocatorCreateInfo.calloc(stack).flags(flags).instance(ctx.instance)
					.physicalDevice(ctx.physical).device(ctx.device).vulkanApiVersion(VK13.VK_API_VERSION_1_3).pVulkanFunctions(fn), pp), "vmaCreateAllocator");
			allocator = pp.get(0);
		}
	}

	public Buffer buffer(String name, long size, int usage, Kind kind) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			boolean bda = (usage & VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT) != 0;
			VkBufferCreateInfo bi = VkBufferCreateInfo.calloc(stack).sType$Default().size(size).usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE);
			VmaAllocationCreateInfo ai = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO);
			switch (kind) {
				case DEVICE -> ai.usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
				case UPLOAD -> ai.flags(VMA_ALLOCATION_CREATE_MAPPED_BIT | VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT)
						.requiredFlags(VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
				case READBACK -> ai.flags(VMA_ALLOCATION_CREATE_MAPPED_BIT | VMA_ALLOCATION_CREATE_HOST_ACCESS_RANDOM_BIT)
						.requiredFlags(VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
			}
			var lp = stack.mallocLong(1);
			PointerBuffer pp = stack.mallocPointer(1);
			VmaAllocationInfo info = VmaAllocationInfo.calloc(stack);
			check(vmaCreateBuffer(allocator, bi, ai, lp, pp, info), "vmaCreateBuffer(" + name + ", " + size + ")");
			VkDebug.name(ctx.device, VK_OBJECT_TYPE_BUFFER, lp.get(0), name);
			long address = bda ? vkGetBufferDeviceAddress(ctx.device, VkBufferDeviceAddressInfo.calloc(stack).sType$Default().buffer(lp.get(0))) : 0;
			return new Buffer(lp.get(0), pp.get(0), size, info.pMappedData(), address);
		}
	}

	public Image image(String name, VkImageCreateInfo ci) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VmaAllocationCreateInfo ai = VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
			var lp = stack.mallocLong(1);
			PointerBuffer pp = stack.mallocPointer(1);
			check(vmaCreateImage(allocator, ci, ai, lp, pp, null), "vmaCreateImage(" + name + ")");
			VkDebug.name(ctx.device, VK_OBJECT_TYPE_IMAGE, lp.get(0), name);
			return new Image(lp.get(0), pp.get(0));
		}
	}

	public void destroy(Buffer b) {
		vmaDestroyBuffer(allocator, b.handle, b.allocation);
	}

	public void destroy(Image i) {
		vmaDestroyImage(allocator, i.handle, i.allocation);
	}

	public long[] deviceLocalUsage() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPhysicalDeviceMemoryProperties mp = VkPhysicalDeviceMemoryProperties.malloc(stack);
			vkGetPhysicalDeviceMemoryProperties(ctx.physical, mp);
			VmaBudget.Buffer b = VmaBudget.calloc(VK_MAX_MEMORY_HEAPS, stack);
			vmaGetHeapBudgets(allocator, b);
			long used = 0, budget = 0;
			for (int i = 0; i < mp.memoryHeapCount(); i++) {
				if ((mp.memoryHeaps(i).flags() & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) == 0) continue;
				used += b.get(i).usage();
				budget += b.get(i).budget();
			}
			return new long[]{used, budget};
		}
	}

	public void destroy() {
		vmaDestroyAllocator(allocator);
	}
}
