package dev.vesuvian.terrain.mesh;

import org.lwjgl.system.MemoryUtil;

final class NativeVector {
	private long ptr;
	private long capacity;
	private long size;

	NativeVector(long initial) {
		capacity = initial;
		ptr = MemoryUtil.nmemAllocChecked(initial);
	}

	long append(long bytes) {
		long need = size + bytes;
		if (need > capacity) {
			capacity = Math.max(capacity * 2, need);
			ptr = MemoryUtil.nmemReallocChecked(ptr, capacity);
		}
		long at = ptr + size;
		size = need;
		return at;
	}

	long pointer() {
		return ptr;
	}

	long size() {
		return size;
	}

	void clear() {
		size = 0;
	}

	void free() {
		MemoryUtil.nmemFree(ptr);
		ptr = 0;
	}
}
