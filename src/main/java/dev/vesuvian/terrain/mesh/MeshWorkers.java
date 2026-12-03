package dev.vesuvian.terrain.mesh;

import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.SectionPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

public final class MeshWorkers {
	private static final Logger LOG = LoggerFactory.getLogger("Vesuvian/Mesh");

	public static final class Task {
		public final SectionPos section;
		public final Object owner;
		final RenderSectionRegion region;
		final float[] centers;
		final boolean urgent;
		public volatile boolean cancelled;
		public volatile boolean visible = true;
		public MeshResult mesh;
		public long sortedIndices;
		public Throwable error;
		private double cost;

		private Task(SectionPos section, Object owner, RenderSectionRegion region, float[] centers, boolean urgent) {
			this.section = section;
			this.owner = owner;
			this.region = region;
			this.centers = centers;
			this.urgent = urgent;
		}

		public static Task build(SectionPos section, Object owner, RenderSectionRegion region, boolean urgent) {
			return new Task(section, owner, region, null, urgent);
		}

		public static Task sort(SectionPos section, Object owner, float[] centers) {
			return new Task(section, owner, null, centers, false);
		}

		public float[] centers() {
			return centers;
		}

		public boolean isSort() {
			return centers != null;
		}

		public void discard() {
			if (mesh != null) mesh.free();
			if (sortedIndices != 0) org.lwjgl.system.MemoryUtil.nmemFree(sortedIndices);
			mesh = null;
			sortedIndices = 0;
		}
	}

	private final BlockRenderDispatcher blocks;
	private final BlockEntityRenderDispatcher blockEntities;
	private final List<Thread> threads = new ArrayList<>();
	private final ArrayList<Task> queue = new ArrayList<>();
	private final ConcurrentLinkedQueue<Task> finished = new ConcurrentLinkedQueue<>();
	private final SectionMesher inline;
	private volatile double camX, camY, camZ;
	private double queueX, queueY, queueZ;
	private boolean sorted = true;
	private boolean closed;

	public MeshWorkers(BlockRenderDispatcher blocks, BlockEntityRenderDispatcher blockEntities, int threadCount) {
		this.blocks = blocks;
		this.blockEntities = blockEntities;
		this.inline = new SectionMesher(blocks, blockEntities);
		int n = threadCount > 0 ? threadCount : Math.max(1, Runtime.getRuntime().availableProcessors() / 2 - 1);
		for (int i = 0; i < n; i++) {
			Thread t = new Thread(this::run, "Vesuvian mesh worker " + i);
			t.setDaemon(true);
			t.setPriority(Thread.NORM_PRIORITY - 1);
			t.start();
			threads.add(t);
		}
	}

	public void setCamera(double x, double y, double z) {
		camX = x;
		camY = y;
		camZ = z;
		double dx = x - queueX, dy = y - queueY, dz = z - queueZ;
		if (dx * dx + dy * dy + dz * dz < 64) return;
		queueX = x;
		queueY = y;
		queueZ = z;
		synchronized (queue) {
			sorted = false;
		}
	}

	private final java.util.concurrent.atomic.AtomicInteger outstanding = new java.util.concurrent.atomic.AtomicInteger();

	public int outstanding() {
		return outstanding.get();
	}

	public void submit(Task task) {
		outstanding.incrementAndGet();
		synchronized (queue) {
			queue.add(task);
			sorted = false;
			queue.notify();
		}
	}

	public Task buildNow(Task task) {
		execute(task, inline);
		return task;
	}

	public Task poll() {
		Task t = finished.poll();
		if (t != null) outstanding.decrementAndGet();
		return t;
	}

	public int queued() {
		synchronized (queue) {
			return queue.size();
		}
	}

	private Task take() throws InterruptedException {
		synchronized (queue) {
			while (true) {
				if (closed) return null;
				if (queue.isEmpty()) {
					queue.wait();
					continue;
				}
				if (!sorted) {
					double cx = camX, cy = camY, cz = camZ;
					int before = queue.size();
					queue.removeIf(t -> t.cancelled);
					outstanding.addAndGet(queue.size() - before);
					for (Task t : queue) t.cost = cost(t, cx, cy, cz);
					queue.sort(Comparator.comparingDouble((Task t) -> t.cost).reversed());
					sorted = true;
					continue;
				}
				Task t = queue.removeLast();
				if (!t.cancelled) return t;
				outstanding.decrementAndGet();
			}
		}
	}

	private static double cost(Task t, double cx, double cy, double cz) {
		double dx = t.section.minBlockX() + 8 - cx, dy = t.section.minBlockY() + 8 - cy, dz = t.section.minBlockZ() + 8 - cz;
		double d = dx * dx + dy * dy + dz * dz;
		if (t.urgent) return d - 1e12;
		return t.visible ? d : d + 1e9;
	}

	private void run() {
		SectionMesher mesher = new SectionMesher(blocks, blockEntities);
		try {
			Task t;
			while ((t = take()) != null) {
				execute(t, mesher);
				finished.add(t);
			}
		} catch (InterruptedException ignored) {
		} finally {
			mesher.free();
		}
	}

	private void execute(Task t, SectionMesher mesher) {
		try {
			float x = (float) (camX - t.section.minBlockX()), y = (float) (camY - t.section.minBlockY()), z = (float) (camZ - t.section.minBlockZ());
			if (t.isSort()) t.sortedIndices = TranslucentSort.sortedIndices(t.centers, x, y, z);
			else t.mesh = mesher.build(t.section, t.region, x, y, z);
		} catch (Throwable e) {
			LOG.error("Meshing {} failed", t.section, e);
			t.error = e;
		}
	}

	public void close() {
		synchronized (queue) {
			closed = true;
			queue.clear();
			queue.notifyAll();
		}
		for (Thread t : threads) {
			try {
				t.join(5000);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		Task t;
		while ((t = finished.poll()) != null) t.discard();
		inline.free();
	}
}
