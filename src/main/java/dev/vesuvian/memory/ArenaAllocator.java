package dev.vesuvian.memory;

import it.unimi.dsi.fastutil.longs.Long2LongAVLTreeMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongAVLTreeSet;

public final class ArenaAllocator {
	private static final int OFFSET_BITS = 36;
	private static final long OFFSET_MASK = (1L << OFFSET_BITS) - 1;
	private static final long MAX_SIZE = (1L << (63 - OFFSET_BITS)) - 1;

	private final Long2LongAVLTreeMap freeByOffset = new Long2LongAVLTreeMap();
	private final LongAVLTreeSet freeBySize = new LongAVLTreeSet();
	private final Long2LongOpenHashMap live = new Long2LongOpenHashMap();
	private long capacity;
	private long used;

	public ArenaAllocator(long capacity) {
		if (capacity <= 0 || capacity > MAX_SIZE) throw new IllegalArgumentException("capacity " + capacity);
		live.defaultReturnValue(-1);
		freeByOffset.defaultReturnValue(-1);
		this.capacity = capacity;
		addFree(0, capacity);
	}

	public long allocate(long size) {
		if (size <= 0) throw new IllegalArgumentException("size " + size);
		var tail = freeBySize.tailSet(size << OFFSET_BITS);
		if (tail.isEmpty()) return -1;
		long key = tail.firstLong();
		long offset = key & OFFSET_MASK, block = key >>> OFFSET_BITS;
		removeFree(offset, block);
		if (block > size) addFree(offset + size, block - size);
		live.put(offset, size);
		used += size;
		return offset;
	}

	public void free(long offset) {
		long size = live.remove(offset);
		if (size < 0) throw new IllegalStateException("double free or bad offset " + offset);
		used -= size;
		long start = offset, len = size;
		var before = freeByOffset.headMap(offset);
		if (!before.isEmpty()) {
			long po = before.lastLongKey(), pl = freeByOffset.get(po);
			if (po + pl == offset) {
				removeFree(po, pl);
				start = po;
				len += pl;
			}
		}
		long nl = freeByOffset.get(offset + size);
		if (nl >= 0) {
			removeFree(offset + size, nl);
			len += nl;
		}
		addFree(start, len);
	}

	public void grow(long newCapacity) {
		if (newCapacity <= capacity) throw new IllegalArgumentException("not larger");
		if (newCapacity > MAX_SIZE) throw new IllegalStateException("arena limit reached");
		long start = capacity, len = newCapacity - capacity;
		if (!freeByOffset.isEmpty()) {
			long lo = freeByOffset.lastLongKey(), ll = freeByOffset.get(lo);
			if (lo + ll == capacity) {
				removeFree(lo, ll);
				start = lo;
				len += ll;
			}
		}
		capacity = newCapacity;
		addFree(start, len);
	}

	private void addFree(long offset, long size) {
		freeByOffset.put(offset, size);
		freeBySize.add(size << OFFSET_BITS | offset);
	}

	private void removeFree(long offset, long size) {
		freeByOffset.remove(offset);
		freeBySize.remove(size << OFFSET_BITS | offset);
	}

	public long capacity() {
		return capacity;
	}

	public long used() {
		return used;
	}
}
