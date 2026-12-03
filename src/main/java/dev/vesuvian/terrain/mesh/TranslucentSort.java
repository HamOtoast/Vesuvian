package dev.vesuvian.terrain.mesh;

import org.lwjgl.system.MemoryUtil;

public final class TranslucentSort {
	private TranslucentSort() {
	}

	public static float[] centers(long vertices, int quads) {
		float[] out = new float[quads * 3];
		for (int q = 0; q < quads; q++) {
			long p = vertices + (long) q * TerrainVertex.QUAD;
			long r = p + 2L * TerrainVertex.STRIDE;
			out[q * 3] = mid(MemoryUtil.memGetShort(p), MemoryUtil.memGetShort(r));
			out[q * 3 + 1] = mid(MemoryUtil.memGetShort(p + 2), MemoryUtil.memGetShort(r + 2));
			out[q * 3 + 2] = mid(MemoryUtil.memGetShort(p + 4), MemoryUtil.memGetShort(r + 4));
		}
		return out;
	}

	private static float mid(short a, short b) {
		return ((a & 0xFFFF) + (b & 0xFFFF)) / 4096f - 8f;
	}

	public static long sortedIndices(float[] centers, float cx, float cy, float cz) {
		int quads = centers.length / 3;
		long[] keys = new long[quads];
		for (int q = 0; q < quads; q++) {
			float dx = centers[q * 3] - cx, dy = centers[q * 3 + 1] - cy, dz = centers[q * 3 + 2] - cz;
			long d = Float.floatToRawIntBits(dx * dx + dy * dy + dz * dz);
			keys[q] = (0x7FFFFFFFL - d) << 32 | q;
		}
		java.util.Arrays.sort(keys);
		long p = MemoryUtil.nmemAllocChecked(quads * 24L);
		for (int i = 0; i < quads; i++) {
			int base = (int) keys[i] * 4;
			long o = p + i * 24L;
			MemoryUtil.memPutInt(o, base);
			MemoryUtil.memPutInt(o + 4, base + 1);
			MemoryUtil.memPutInt(o + 8, base + 2);
			MemoryUtil.memPutInt(o + 12, base + 2);
			MemoryUtil.memPutInt(o + 16, base + 3);
			MemoryUtil.memPutInt(o + 20, base);
		}
		return p;
	}
}
