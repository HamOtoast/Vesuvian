package dev.vesuvian.terrain.mesh;

import org.lwjgl.system.MemoryUtil;

public final class TerrainVertex {
	public static final int STRIDE = 20;
	public static final int QUAD = STRIDE * 4;
	private static final float POS_SCALE = 2048f, POS_BIAS = 8f;

	private TerrainVertex() {
	}

	public static void write(long p, float x, float y, float z, int normal, float u, float v, int abgr, int block, int sky) {
		write(p, x, y, z, normal, u, v, abgr, block, sky, 0);
	}

	public static void write(long p, float x, float y, float z, int normal, float u, float v, int abgr, int block, int sky, int extra) {
		MemoryUtil.memPutInt(p, pos(x) | pos(y) << 16);
		MemoryUtil.memPutInt(p + 4, pos(z) | normal << 16);
		MemoryUtil.memPutInt(p + 8, uv(u) | uv(v) << 16);
		MemoryUtil.memPutInt(p + 12, abgr);
		MemoryUtil.memPutInt(p + 16, (block & 255) | (sky & 255) << 8 | (extra & 0xFFFF) << 16);
	}

	private static int pos(float f) {
		return Math.clamp(Math.round((f + POS_BIAS) * POS_SCALE), 0, 65535);
	}

	private static int uv(float f) {
		return Math.clamp(Math.round(f * 65536f), 0, 65535);
	}
}
