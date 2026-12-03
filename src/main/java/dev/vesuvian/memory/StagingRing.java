package dev.vesuvian.memory;

import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
public final class StagingRing {
	public interface Timeline {
		long pending();

		long completed();

		void submitAndWait(long value);
	}

	private final Vma.Buffer buffer;
	private final Vma vma;
	private final Timeline timeline;
	private final long capacity;
	private long head, tail;
	private final LongArrayFIFOQueue marks = new LongArrayFIFOQueue();
	private long marked;

	public StagingRing(Vma vma, Timeline timeline, String name, long capacity, int usage) {
		this.vma = vma;
		this.timeline = timeline;
		this.capacity = capacity;
		this.buffer = vma.buffer(name, capacity, usage, Vma.Kind.UPLOAD);
	}

	public long maxAllocation() {
		return capacity / 2;
	}

	public long allocate(long size, int alignment) {
		if (size > maxAllocation()) throw new IllegalArgumentException("staging allocation too large: " + size);
		reclaim(false);
		long pos = alignUp(head, alignment);
		long phys = pos % capacity;
		if (phys + size > capacity) pos += capacity - phys;
		while (pos + size - tail > capacity) reclaim(true);
		head = pos + size;
		return pos % capacity;
	}

	public void close(long value) {
		if (head == marked) return;
		marked = head;
		marks.enqueue(head);
		marks.enqueue(value);
	}

	private void reclaim(boolean block) {
		long done = timeline.completed();
		boolean freed = false;
		while (!marks.isEmpty()) {
			long pos = marks.dequeueLong();
			long value = marks.dequeueLong();
			if (value > done) {
				if (!block || freed) {
					marks.enqueueFirst(value);
					marks.enqueueFirst(pos);
					return;
				}
				timeline.submitAndWait(value);
				done = timeline.completed();
			}
			tail = pos;
			freed = true;
		}
		if (block && !freed) {
			timeline.submitAndWait(timeline.pending());
			tail = marked = head;
		}
	}

	public long handle() {
		return buffer.handle;
	}

	public long address(long offset) {
		return buffer.address + offset;
	}

	public long pointer(long offset) {
		return buffer.mapped + offset;
	}

	private static long alignUp(long v, int a) {
		return (v + a - 1) / a * a;
	}

	public void destroy() {
		vma.destroy(buffer);
	}
}
