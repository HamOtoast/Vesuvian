package dev.vesuvian.terrain;

import dev.vesuvian.memory.Vma;
import dev.vesuvian.vk.Gfx;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

public final class OcclusionReadback {
	private static final int MAX_TEXELS = 128 * 128;

	private static final class Slot {
		Vma.Buffer buffer;
		final Matrix4f viewProjection = new Matrix4f();
		double x, y, z;
		int width, height, shift, depthWidth, depthHeight;
		long value;
	}

	private final Gfx gfx;
	private final Slot[] slots = new Slot[Gfx.FRAMES + 2];
	private Slot current;
	public int tested, hidden;

	OcclusionReadback(Gfx gfx) {
		this.gfx = gfx;
		for (int i = 0; i < slots.length; i++) {
			slots[i] = new Slot();
			slots[i].buffer = gfx.vma.buffer("Occlusion readback", MAX_TEXELS * 4L, VK_BUFFER_USAGE_TRANSFER_DST_BIT, Vma.Kind.READBACK);
		}
	}

	void beginFrame() {
		long done = gfx.completed();
		for (Slot s : slots) if (s.value > 0 && s.value <= done && (current == null || s.value > current.value)) current = s;
		tested = hidden = 0;
	}

	void record(HiZPyramid pyramid, Matrix4f modelView, Matrix4f projection, Vec3 camera) {
		long done = gfx.completed();
		Slot s = null;
		for (Slot c : slots) if (c != current && c.value <= done && (s == null || c.value < s.value)) s = c;
		if (s == null) return;
		int level = 0;
		while ((pyramid.levelWidth(level) > 128 || pyramid.levelHeight(level) > 128) && level + 1 < pyramid.levels) level++;
		s.width = pyramid.levelWidth(level);
		s.height = pyramid.levelHeight(level);
		s.shift = level + 1;
		s.depthWidth = pyramid.depthWidth;
		s.depthHeight = pyramid.depthHeight;
		s.viewProjection.set(projection).mul(modelView);
		s.x = camera.x;
		s.y = camera.y;
		s.z = camera.z;
		s.value = gfx.pending();
		pyramid.copyLevel(level, s.buffer.handle);
	}

	void invalidate() {
		current = null;
		for (Slot s : slots) if (s.value <= gfx.completed()) s.value = 0;
	}

	public boolean hidden(AABB box, Vec3 camera) {
		Slot s = current;
		if (s == null) return false;
		double moved = Math.abs(camera.x - s.x) + Math.abs(camera.y - s.y) + Math.abs(camera.z - s.z);
		if (moved > 4) return false;
		tested++;
		double grow = 0.25 + moved;
		float x0 = (float) (box.minX - grow - s.x), y0 = (float) (box.minY - grow - s.y), z0 = (float) (box.minZ - grow - s.z);
		float x1 = (float) (box.maxX + grow - s.x), y1 = (float) (box.maxY + grow - s.y), z1 = (float) (box.maxZ + grow - s.z);
		Matrix4f m = s.viewProjection;
		float loX = Float.MAX_VALUE, loY = Float.MAX_VALUE, hiX = -Float.MAX_VALUE, hiY = -Float.MAX_VALUE, near = Float.MAX_VALUE;
		for (int i = 0; i < 8; i++) {
			float x = (i & 1) == 0 ? x0 : x1, y = (i & 2) == 0 ? y0 : y1, z = (i & 4) == 0 ? z0 : z1;
			float cw = m.m03() * x + m.m13() * y + m.m23() * z + m.m33();
			float cz = m.m02() * x + m.m12() * y + m.m22() * z + m.m32();
			if (cw <= 0.05f || cz < -cw) return false;
			float cx = (m.m00() * x + m.m10() * y + m.m20() * z + m.m30()) / cw;
			float cy = (m.m01() * x + m.m11() * y + m.m21() * z + m.m31()) / cw;
			if (cx < -1 || cx > 1 || cy < -1 || cy > 1) return false;
			loX = Math.min(loX, cx);
			loY = Math.min(loY, cy);
			hiX = Math.max(hiX, cx);
			hiY = Math.max(hiY, cy);
			near = Math.min(near, cz / cw * 0.5f + 0.5f);
		}
		int px0 = (int) ((loX * 0.5f + 0.5f) * s.depthWidth) >> s.shift, px1 = (int) ((hiX * 0.5f + 0.5f) * s.depthWidth) >> s.shift;
		int py0 = (int) ((loY * 0.5f + 0.5f) * s.depthHeight) >> s.shift, py1 = (int) ((hiY * 0.5f + 0.5f) * s.depthHeight) >> s.shift;
		px1 = Math.min(px1, s.width - 1);
		py1 = Math.min(py1, s.height - 1);
		if ((px1 - px0 + 1) * (py1 - py0 + 1) > 256) return false;
		long base = s.buffer.mapped;
		for (int y = py0; y <= py1; y++) {
			for (int x = px0; x <= px1; x++) {
				if (near <= MemoryUtil.memGetFloat(base + ((long) y * s.width + x) * 4)) return false;
			}
		}
		hidden++;
		return true;
	}

	void destroy() {
		for (Slot s : slots) gfx.vma.destroy(s.buffer);
	}
}
