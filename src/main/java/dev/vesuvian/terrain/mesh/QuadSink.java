package dev.vesuvian.terrain.mesh;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.util.ARGB;

public final class QuadSink implements VertexConsumer {
	public static final int BUCKETS = 7;

	private final boolean bucketed;
	private final NativeVector[] buckets;
	private final float[] x = new float[4], y = new float[4], z = new float[4], u = new float[4], v = new float[4];
	private final int[] color = new int[4], block = new int[4], sky = new int[4];
	private int n = -1;
	int blockId = 0xFFFF, blockPos, blockFlags;
	boolean separateAo;
	private int quadId = 0xFFFF, quadPos, quadFlags;
	float minX, minY, minZ, maxX, maxY, maxZ;

	QuadSink(boolean bucketed) {
		this.bucketed = bucketed;
		buckets = new NativeVector[bucketed ? BUCKETS : 1];
		for (int i = 0; i < buckets.length; i++) buckets[i] = new NativeVector(16 << 10);
		reset();
	}

	void reset() {
		for (NativeVector b : buckets) b.clear();
		n = -1;
		lastSprite = null;
		minX = minY = minZ = Float.POSITIVE_INFINITY;
		maxX = maxY = maxZ = Float.NEGATIVE_INFINITY;
	}

	void finish() {
		if (n == 3) emit();
		n = -1;
	}

	int quads(int bucket) {
		return (int) (buckets[bucket].size() / TerrainVertex.QUAD);
	}

	long pointer(int bucket) {
		return buckets[bucket].pointer();
	}

	private void emit() {
		int facing = facing();
		long p = buckets[bucketed ? facing : 0].append(TerrainVertex.QUAD);
		for (int i = 0; i < 4; i++) {
			TerrainVertex.write(p + (long) i * TerrainVertex.STRIDE, x[i], y[i], z[i], facing, u[i], v[i], color[i], block[i], sky[i], i == 0 ? quadId : i == 1 ? quadPos : i == 2 ? quadFlags : 0);
			minX = Math.min(minX, x[i]);
			minY = Math.min(minY, y[i]);
			minZ = Math.min(minZ, z[i]);
			maxX = Math.max(maxX, x[i]);
			maxY = Math.max(maxY, y[i]);
			maxZ = Math.max(maxZ, z[i]);
		}
	}

	private int facing() {
		float ax = x[2] - x[0], ay = y[2] - y[0], az = z[2] - z[0];
		float bx = x[3] - x[1], by = y[3] - y[1], bz = z[3] - z[1];
		if (same(y)) {
			float ny = az * bx - ax * bz;
			return ny == 0 ? 6 : ny > 0 ? 1 : 0;
		}
		if (same(z)) {
			float nz = ax * by - ay * bx;
			return nz == 0 ? 6 : nz > 0 ? 3 : 2;
		}
		if (same(x)) {
			float nx = ay * bz - az * by;
			return nx == 0 ? 6 : nx > 0 ? 5 : 4;
		}
		return 6;
	}

	private static boolean same(float[] a) {
		return a[0] == a[1] && a[1] == a[2] && a[2] == a[3];
	}

	private net.minecraft.client.renderer.texture.TextureAtlasSprite lastSprite;
	java.util.Set<net.minecraft.client.renderer.texture.SpriteContents> animated;

	@Override
	public void putBulkData(com.mojang.blaze3d.vertex.PoseStack.Pose pose, net.minecraft.client.renderer.block.model.BakedQuad quad, float[] brightness,
			float r, float g, float b, float a, int[] light, int overlay) {
		if (quad.sprite() != lastSprite) {
			lastSprite = quad.sprite();
			if (lastSprite.contents().isAnimated()) animated.add(lastSprite.contents());
		}
		if (separateAo) {
			VertexConsumer.super.putBulkData(pose, quad, ONES, r, g, b, a, light, overlay);
			if (n == 3) for (int i = 0; i < 4; i++) color[i] = color[i] & 0x00FFFFFF | Math.clamp(Math.round(brightness[i] * 255f), 0, 255) << 24;
			return;
		}
		VertexConsumer.super.putBulkData(pose, quad, brightness, r, g, b, a, light, overlay);
	}

	private static final float[] ONES = {1, 1, 1, 1};

	@Override
	public VertexConsumer addVertex(float px, float py, float pz) {
		if (n == 3) {
			emit();
			n = -1;
		}
		n++;
		if (n == 0) {
			quadId = blockId;
			quadPos = blockPos;
			quadFlags = blockFlags;
		}
		x[n] = px;
		y[n] = py;
		z[n] = pz;
		color[n] = -1;
		return this;
	}

	@Override
	public void addVertex(float px, float py, float pz, int argb, float tu, float tv, int overlay, int light, float nx, float ny, float nz) {
		addVertex(px, py, pz);
		color[n] = ARGB.toABGR(argb);
		u[n] = tu;
		v[n] = tv;
		block[n] = light & 0xFFFF;
		sky[n] = light >>> 16;
	}

	@Override
	public VertexConsumer setColor(int r, int g, int b, int a) {
		color[n] = (r & 255) | (g & 255) << 8 | (b & 255) << 16 | a << 24;
		return this;
	}

	@Override
	public VertexConsumer setColor(int argb) {
		color[n] = ARGB.toABGR(argb);
		return this;
	}

	@Override
	public VertexConsumer setUv(float tu, float tv) {
		u[n] = tu;
		v[n] = tv;
		return this;
	}

	@Override
	public VertexConsumer setUv1(int a, int b) {
		return this;
	}

	@Override
	public VertexConsumer setUv2(int b, int s) {
		block[n] = b;
		sky[n] = s;
		return this;
	}

	@Override
	public VertexConsumer setNormal(float nx, float ny, float nz) {
		return this;
	}

	@Override
	public VertexConsumer setLineWidth(float w) {
		return this;
	}

	void free() {
		for (NativeVector b : buckets) b.free();
	}
}
