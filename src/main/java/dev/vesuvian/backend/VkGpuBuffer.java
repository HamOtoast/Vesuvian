package dev.vesuvian.backend;

import com.mojang.blaze3d.buffers.GpuBuffer;
import dev.vesuvian.memory.Vma;
import dev.vesuvian.vk.Gfx;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferViewCreateInfo;

import java.nio.ByteBuffer;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

public final class VkGpuBuffer extends GpuBuffer {
	private static final int USAGE = VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT
			| VK_BUFFER_USAGE_UNIFORM_TEXEL_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT
			| VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

	private final Gfx gfx;
	private final Vma.Buffer allocation;
	final long handle, base;
	private long texelView;
	private boolean closed;

	VkGpuBuffer(Gfx gfx, String label, int usage, long size) {
		super(usage, size);
		this.gfx = gfx;
		Vma.Kind kind = (usage & USAGE_MAP_READ) != 0 ? Vma.Kind.READBACK : (usage & USAGE_MAP_WRITE) != 0 ? Vma.Kind.UPLOAD : Vma.Kind.DEVICE;
		allocation = gfx.vma.buffer(label == null ? "buffer" : label, size, USAGE, kind);
		handle = allocation.handle;
		base = 0;
		gfx.live.add(this);
	}

	VkGpuBuffer(Gfx gfx, int usage, long size, long handle, long base) {
		super(usage, size);
		this.gfx = gfx;
		this.allocation = null;
		this.handle = handle;
		this.base = base;
	}

	public long mapped() {
		return allocation == null ? 0 : allocation.mapped;
	}

	public long address() {
		return allocation.address;
	}

	ByteBuffer map(long offset, long length) {
		return MemoryUtil.memByteBuffer(mapped() + offset, (int) length);
	}

	long texelView(int format) {
		if (texelView == 0) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				var lp = stack.mallocLong(1);
				check(vkCreateBufferView(gfx.ctx.device, VkBufferViewCreateInfo.calloc(stack).sType$Default()
						.buffer(handle).format(format).offset(0).range(VK_WHOLE_SIZE), null, lp), "vkCreateBufferView");
				texelView = lp.get(0);
			}
		}
		return texelView;
	}

	@Override
	public boolean isClosed() {
		return closed;
	}

	@Override
	public void close() {
		if (closed) return;
		closed = true;
		if (allocation == null) return;
		gfx.live.remove(this);
		long view = texelView;
		gfx.defer(() -> {
			if (view != 0) vkDestroyBufferView(gfx.ctx.device, view, null);
			gfx.vma.destroy(allocation);
		});
	}
}
