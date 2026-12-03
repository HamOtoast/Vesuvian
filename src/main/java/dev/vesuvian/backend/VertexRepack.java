package dev.vesuvian.backend;

import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import java.util.List;

public final class VertexRepack {
	private static final IdentityHashMap<VertexFormat, VertexRepack> CACHE = new IdentityHashMap<>();
	private static ByteBuffer scratch = MemoryUtil.memAlloc(1 << 16);

	public final int[] offsets;
	public final int stride;
	private final int[] sources, sizes;
	private final int sourceStride;
	private final boolean needed;

	private VertexRepack(VertexFormat format) {
		List<VertexFormatElement> elements = format.getElements();
		offsets = new int[elements.size()];
		sources = new int[offsets.length];
		sizes = new int[offsets.length];
		sourceStride = format.getVertexSize();
		boolean bad = sourceStride % 4 != 0;
		for (int i = 0; i < offsets.length; i++) {
			sources[i] = format.getOffset(elements.get(i));
			sizes[i] = elements.get(i).byteSize();
			bad |= sources[i] % 4 != 0;
		}
		needed = bad;
		if (!bad) {
			System.arraycopy(sources, 0, offsets, 0, offsets.length);
			stride = sourceStride;
			return;
		}
		int at = 0;
		for (int i = 0; i < offsets.length; i++) {
			offsets[i] = at;
			at += (sizes[i] + 3) & ~3;
		}
		stride = at;
	}

	public static VertexRepack of(VertexFormat format) {
		VertexRepack r = CACHE.get(format);
		if (r == null) CACHE.put(format, r = new VertexRepack(format));
		return r;
	}

	public ByteBuffer apply(ByteBuffer data) {
		if (!needed) return data;
		int n = data.remaining() / sourceStride, bytes = n * stride;
		if (scratch.capacity() < bytes) scratch = MemoryUtil.memRealloc(scratch, Math.max(bytes, scratch.capacity() * 2));
		long s = MemoryUtil.memAddress(data), d = MemoryUtil.memAddress0(scratch);
		for (int v = 0; v < n; v++, s += sourceStride, d += stride) {
			for (int i = 0; i < offsets.length; i++) MemoryUtil.memCopy(s + sources[i], d + offsets[i], sizes[i]);
		}
		scratch.clear().limit(bytes);
		return scratch;
	}
}
