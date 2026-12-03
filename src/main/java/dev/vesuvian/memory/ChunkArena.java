package dev.vesuvian.memory;

import dev.vesuvian.vk.Gfx;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferCopy;

import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

public final class ChunkArena {
	private final Gfx gfx;
	private final String name;
	private final int stride, usage;
	private final ArenaAllocator allocator;
	private Vma.Buffer buffer;

	public ChunkArena(Gfx gfx, String name, int stride, long elements, int usage) {
		this.gfx = gfx;
		this.name = name;
		this.stride = stride;
		this.usage = usage | VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
		this.allocator = new ArenaAllocator(elements);
		this.buffer = gfx.vma.buffer(name, elements * stride, this.usage, Vma.Kind.DEVICE);
	}

	public long allocate(long elements) {
		long o = allocator.allocate(elements);
		if (o >= 0) return o;
		grow(Math.max(allocator.capacity() * 2, allocator.capacity() + elements));
		return allocator.allocate(elements);
	}

	public void free(long offset) {
		gfx.defer(() -> allocator.free(offset));
	}

	private void grow(long elements) {
		Vma.Buffer old = buffer;
		Vma.Buffer bigger = gfx.vma.buffer(name, elements * stride, usage, Vma.Kind.DEVICE);
		gfx.transfer.submitPending();
		gfx.fullBarrier();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCopy.Buffer c = VkBufferCopy.calloc(1, stack);
			c.get(0).size(allocator.capacity() * stride);
			vkCmdCopyBuffer(gfx.outside(), old.handle, bigger.handle, c);
		}
		gfx.fullBarrier();
		allocator.grow(elements);
		buffer = bigger;
		gfx.defer(() -> gfx.vma.destroy(old));
	}

	public Vma.Buffer buffer() {
		return buffer;
	}

	public long usedBytes() {
		return allocator.used() * stride;
	}

	public long capacityBytes() {
		return allocator.capacity() * stride;
	}

	public int stride() {
		return stride;
	}

	public void destroy() {
		gfx.vma.destroy(buffer);
	}
}
