package dev.vesuvian.terrain;

import dev.vesuvian.backend.VkEncoder;
import dev.vesuvian.memory.Vma;
import dev.vesuvian.terrain.mesh.MeshResult;
import dev.vesuvian.terrain.mesh.QuadSink;
import dev.vesuvian.vk.Gfx;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntHeapPriorityQueue;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferCopy;

import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

final class SectionTable {
	static final int STRIDE = 128;
	private final Gfx gfx;
	private final VkEncoder enc;
	private Vma.Buffer buffer;
	private long mirror;
	private int capacity;
	private final IntHeapPriorityQueue free = new IntHeapPriorityQueue();
	private final IntArrayList dirty = new IntArrayList();
	private boolean[] isDirty;
	private int high;

	SectionTable(Gfx gfx, VkEncoder enc, int capacity) {
		this.gfx = gfx;
		this.enc = enc;
		this.capacity = capacity;
		mirror = MemoryUtil.nmemCallocChecked(capacity, STRIDE);
		isDirty = new boolean[capacity];
		buffer = create();
	}

	private Vma.Buffer create() {
		return gfx.vma.buffer("Section table", (long) capacity * STRIDE, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
				| VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, Vma.Kind.DEVICE);
	}

	int allocate() {
		if (!free.isEmpty()) return free.dequeueInt();
		if (high == capacity) grow();
		return high++;
	}

	private void grow() {
		int old = capacity;
		capacity *= 2;
		mirror = MemoryUtil.nmemReallocChecked(mirror, (long) capacity * STRIDE);
		MemoryUtil.memSet(mirror + (long) old * STRIDE, 0, (long) old * STRIDE);
		isDirty = java.util.Arrays.copyOf(isDirty, capacity);
		Vma.Buffer b = buffer;
		gfx.defer(() -> gfx.vma.destroy(b));
		buffer = create();
		for (int i = 0; i < high; i++) mark(i);
	}

	void write(int slot, int x, int y, int z, MeshResult m, int firstVertex, int translucentFirstIndex, int fadeStart, float fadeDuration) {
		long p = mirror + (long) slot * STRIDE;
		MemoryUtil.memPutInt(p, x);
		MemoryUtil.memPutInt(p + 4, y);
		MemoryUtil.memPutInt(p + 8, z);
		MemoryUtil.memPutInt(p + 12, 1);
		MemoryUtil.memPutFloat(p + 16, m.minX);
		MemoryUtil.memPutFloat(p + 20, m.minY);
		MemoryUtil.memPutFloat(p + 24, m.minZ);
		MemoryUtil.memPutInt(p + 28, fadeStart);
		MemoryUtil.memPutFloat(p + 32, m.maxX);
		MemoryUtil.memPutFloat(p + 36, m.maxY);
		MemoryUtil.memPutFloat(p + 40, m.maxZ);
		MemoryUtil.memPutFloat(p + 44, fadeDuration);
		MemoryUtil.memPutInt(p + 48, firstVertex);
		for (int l = 0; l < 2; l++) {
			for (int b = 0; b < QuadSink.BUCKETS; b++) MemoryUtil.memPutInt(p + 52 + (l * QuadSink.BUCKETS + b) * 4L, m.quads[l][b]);
		}
		MemoryUtil.memPutInt(p + 108, m.translucentQuads);
		MemoryUtil.memPutInt(p + 112, translucentFirstIndex);
		MemoryUtil.memPutInt(p + 116, m.tripwireQuads);
		mark(slot);
	}

	void setTranslucentFirstIndex(int slot, int index) {
		MemoryUtil.memPutInt(mirror + (long) slot * STRIDE + 112, index);
		mark(slot);
	}

	void release(int slot) {
		MemoryUtil.memPutInt(mirror + (long) slot * STRIDE + 12, 0);
		mark(slot);
		free.enqueue(slot);
	}

	private void mark(int slot) {
		if (isDirty[slot]) return;
		isDirty[slot] = true;
		dirty.add(slot);
	}

	boolean hasChanges() {
		return !dirty.isEmpty();
	}

	void upload() {
		int at = 0, total = dirty.size();
		while (at < total) {
			int n = Math.min(total - at, 4096);
			long so = gfx.staging.allocate((long) n * STRIDE, 16), p = gfx.staging.pointer(so);
			VkBufferCopy.Buffer c = VkBufferCopy.calloc(n);
			for (int i = 0; i < n; i++) {
				int slot = dirty.getInt(at + i);
				isDirty[slot] = false;
				MemoryUtil.memCopy(mirror + (long) slot * STRIDE, p + (long) i * STRIDE, STRIDE);
				c.get(i).set(so + (long) i * STRIDE, (long) slot * STRIDE, STRIDE);
			}
			vkCmdCopyBuffer(enc.beginTransfer(), gfx.staging.handle(), buffer.handle, c);
			c.free();
			at += n;
		}
		dirty.clear();
	}

	long address() {
		return buffer.address;
	}

	int capacity() {
		return capacity;
	}

	int count() {
		return high;
	}

	int live() {
		return high - free.size();
	}

	void destroy() {
		gfx.vma.destroy(buffer);
		MemoryUtil.nmemFree(mirror);
	}
}
