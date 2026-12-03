package dev.vesuvian.entity;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.vesuvian.mixin.SpriteCoordinateExpanderAccessor;
import net.minecraft.client.renderer.SpriteCoordinateExpander;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.vesuvian.VulkanBootstrap;
import dev.vesuvian.config.VesuvianConfig;
import dev.vesuvian.memory.Vma;
import dev.vesuvian.vk.Gfx;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.util.ARGB;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.util.ArrayDeque;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

public final class InstanceBatcher {
	public static final int VERTICES_PER_CUBE = 24, INDICES_PER_CUBE = 36;
	private static final int MODEL = 120, PART = 40, CUBE = 12, CUBE_MESH = VERTICES_PER_CUBE * 32;
	private static final int NO_PARENT = -1;

	public interface Target {
		Batch vesuvian$batch();

		void vesuvian$setBatch(Batch batch);
	}

	public interface CubeId {
		int vesuvian$id();

		void vesuvian$setId(int id);
	}

	public interface Part {
		ModelPart.Cube[] vesuvian$cubes();

		ModelPart[] vesuvian$children();
	}

	public interface PoseTrust {
		boolean vesuvian$trustedNormals();
	}

	private static final class Records {
		final int stride;
		long ptr, capacity;
		int count;

		Records(int stride, int initial) {
			this.stride = stride;
			capacity = (long) stride * initial;
			ptr = MemoryUtil.nmemAllocChecked(capacity);
		}

		long append() {
			return append(1);
		}

		long append(int n) {
			long need = (count + (long) n) * stride;
			if (need > capacity) {
				capacity = Math.max(capacity * 2, need);
				ptr = MemoryUtil.nmemReallocChecked(ptr, capacity);
			}
			long at = ptr + (long) count * stride;
			count += n;
			return at;
		}

		long bytes() {
			return (long) count * stride;
		}
	}

	public static final class Batch {
		final Records models = new Records(MODEL, 16), parts = new Records(PART, 128), cubes = new Records(CUBE, 128);
		boolean farFirst;

		Batch() {
		}
	}

	private static final ArrayDeque<Batch> POOL = new ArrayDeque<>();
	private static Vma.Buffer meshes;
	private static int meshCount, meshCapacity;
	private static int drawCount;
	private static final long[] drawAddresses = new long[4];
	private static GpuBuffer drawIndices;
	private static VertexFormat.IndexType drawIndexType;
	public static int lastFrameCubes, frameCubes;

	private InstanceBatcher() {
	}

	public static boolean eligible(RenderType type) {
		if (type.mode() != VertexFormat.Mode.QUADS || !VesuvianConfig.get().gpuModels) return false;
		if (type.sortOnUpload()) return type.pipeline() == RenderPipelines.EYES;
		return type.format() == DefaultVertexFormat.NEW_ENTITY || type.pipeline() == RenderPipelines.GLINT;
	}

	public static Batch acquire(boolean farFirst) {
		Batch b = POOL.poll();
		if (b == null) b = new Batch();
		b.farFirst = farFirst;
		return b;
	}

	private static long[] order = new long[64];
	private static int[] starts = new int[65];

	private static void copyFarFirst(Batch b, long models, long cubes) {
		int n = b.models.count;
		if (order.length < n) order = new long[Math.max(n, order.length * 2)];
		if (starts.length < n + 1) starts = new int[Math.max(n + 1, starts.length * 2)];
		for (int i = 0; i < n; i++) {
			long m = b.models.ptr + (long) i * MODEL;
			float x = MemoryUtil.memGetFloat(m + 36), y = MemoryUtil.memGetFloat(m + 40), z = MemoryUtil.memGetFloat(m + 44);
			int key = Float.floatToIntBits(x * x + y * y + z * z);
			order[i] = ((long) ~key << 32) | i;
		}
		java.util.Arrays.sort(order, 0, n);
		java.util.Arrays.fill(starts, 0, n + 1, b.cubes.count);
		for (int c = b.cubes.count - 1; c >= 0; c--) starts[MemoryUtil.memGetInt(b.cubes.ptr + (long) c * CUBE + 8)] = c;
		for (int i = n - 1; i >= 0; i--) if (starts[i] > starts[i + 1]) starts[i] = starts[i + 1];
		long out = cubes;
		for (int j = 0; j < n; j++) {
			int k = (int) order[j];
			MemoryUtil.memCopy(b.models.ptr + (long) k * MODEL, models + (long) j * MODEL, MODEL);
			int from = starts[k], to = starts[k + 1];
			for (int c = from; c < to; c++, out += CUBE) {
				long src = b.cubes.ptr + (long) c * CUBE;
				MemoryUtil.memPutInt(out, MemoryUtil.memGetInt(src));
				MemoryUtil.memPutInt(out + 4, MemoryUtil.memGetInt(src + 4));
				MemoryUtil.memPutInt(out + 8, j);
			}
		}
	}

	public static void addModel(Batch batch, ModelPart root, PoseStack.Pose pose, TextureAtlasSprite sprite, int light, int overlay, int argb) {
		int before = batch.cubes.count;
		int model = batch.models.count;
		int firstPart = batch.parts.count;
		addPart(batch, root, NO_PARENT, model, firstPart);
		EntityCache.Pose capture = recording;
		if (capture != null) {
			recording = null;
			int partInts = (batch.parts.count - firstPart) * (PART / 4), cubeInts = (batch.cubes.count - before) * 2;
			if (capture.parts == null || capture.parts.length != partInts) capture.parts = new int[partInts];
			long p = batch.parts.ptr + (long) firstPart * PART;
			for (int i = 0; i < capture.parts.length; i++) capture.parts[i] = MemoryUtil.memGetInt(p + i * 4L);
			if (capture.cubes == null || capture.cubes.length != cubeInts) capture.cubes = new int[cubeInts];
			capture.valid = true;
			p = batch.cubes.ptr + (long) before * CUBE;
			for (int i = 0; i < capture.cubes.length / 2; i++, p += CUBE) {
				capture.cubes[i * 2] = MemoryUtil.memGetInt(p);
				capture.cubes[i * 2 + 1] = MemoryUtil.memGetInt(p + 4);
			}
		}
		if (batch.cubes.count == before) return;
		writeModel(batch, firstPart, pose, sprite, light, overlay, argb);
	}

	private static EntityCache.Pose recording;

	public static void record(EntityCache.Pose pose) {
		recording = pose;
	}

	public static boolean addCached(VertexConsumer consumer, EntityCache.Pose cached, PoseStack.Pose pose, int light, int overlay, int argb) {
		TextureAtlasSprite sprite = null;
		if (consumer instanceof SpriteCoordinateExpander e) {
			SpriteCoordinateExpanderAccessor a = (SpriteCoordinateExpanderAccessor) e;
			sprite = a.vesuvian$sprite();
			consumer = a.vesuvian$delegate();
		}
		if (!(consumer instanceof BufferBuilder)) return false;
		Batch batch = ((Target) consumer).vesuvian$batch();
		if (batch == null) return false;
		if (cached.cubes.length == 0) return true;
		int model = batch.models.count, firstPart = batch.parts.count;
		int[] parts = cached.parts, cubes = cached.cubes;
		long p = batch.parts.append(parts.length / (PART / 4));
		for (int i = 0; i < parts.length; i++) MemoryUtil.memPutInt(p + i * 4L, parts[i]);
		p = batch.cubes.append(cubes.length / 2);
		for (int i = 0; i < cubes.length; i += 2, p += CUBE) {
			MemoryUtil.memPutInt(p, cubes[i]);
			MemoryUtil.memPutInt(p + 4, cubes[i + 1]);
			MemoryUtil.memPutInt(p + 8, model);
		}
		writeModel(batch, firstPart, pose, sprite, light, overlay, argb);
		return true;
	}

	private static void writeModel(Batch batch, int firstPart, PoseStack.Pose pose, TextureAtlasSprite sprite, int light, int overlay, int argb) {
		long p = batch.models.append();
		MemoryUtil.memPutInt(p + 116, firstPart);
		Matrix4f m = pose.pose();
		MemoryUtil.memPutFloat(p, m.m00());
		MemoryUtil.memPutFloat(p + 4, m.m01());
		MemoryUtil.memPutFloat(p + 8, m.m02());
		MemoryUtil.memPutFloat(p + 12, m.m10());
		MemoryUtil.memPutFloat(p + 16, m.m11());
		MemoryUtil.memPutFloat(p + 20, m.m12());
		MemoryUtil.memPutFloat(p + 24, m.m20());
		MemoryUtil.memPutFloat(p + 28, m.m21());
		MemoryUtil.memPutFloat(p + 32, m.m22());
		MemoryUtil.memPutFloat(p + 36, m.m30());
		MemoryUtil.memPutFloat(p + 40, m.m31());
		MemoryUtil.memPutFloat(p + 44, m.m32());
		Matrix3f n = pose.normal();
		MemoryUtil.memPutFloat(p + 48, n.m00());
		MemoryUtil.memPutFloat(p + 52, n.m01());
		MemoryUtil.memPutFloat(p + 56, n.m02());
		MemoryUtil.memPutFloat(p + 60, n.m10());
		MemoryUtil.memPutFloat(p + 64, n.m11());
		MemoryUtil.memPutFloat(p + 68, n.m12());
		MemoryUtil.memPutFloat(p + 72, n.m20());
		MemoryUtil.memPutFloat(p + 76, n.m21());
		MemoryUtil.memPutFloat(p + 80, n.m22());
		float u0 = 0, v0 = 0, du = 1, dv = 1;
		if (sprite != null) {
			u0 = sprite.getU0();
			v0 = sprite.getV0();
			du = sprite.getU1() - u0;
			dv = sprite.getV1() - v0;
		}
		MemoryUtil.memPutFloat(p + 84, u0);
		MemoryUtil.memPutFloat(p + 88, v0);
		MemoryUtil.memPutFloat(p + 92, du);
		MemoryUtil.memPutFloat(p + 96, dv);
		MemoryUtil.memPutInt(p + 100, ARGB.toABGR(argb));
		MemoryUtil.memPutInt(p + 104, light);
		MemoryUtil.memPutInt(p + 108, overlay);
		MemoryUtil.memPutInt(p + 112, ((PoseTrust) (Object) pose).vesuvian$trustedNormals() ? 1 : 0);
	}

	private static void addPart(Batch batch, ModelPart part, int parent, int model, int firstPart) {
		if (!part.visible) return;
		Part access = (Part) (Object) part;
		ModelPart.Cube[] cubes = access.vesuvian$cubes();
		ModelPart[] children = access.vesuvian$children();
		if (cubes.length == 0 && children.length == 0) return;

		int index = batch.parts.count - firstPart;
		long p = batch.parts.append();
		MemoryUtil.memPutFloat(p, part.x / 16.0F);
		MemoryUtil.memPutFloat(p + 4, part.y / 16.0F);
		MemoryUtil.memPutFloat(p + 8, part.z / 16.0F);
		MemoryUtil.memPutFloat(p + 12, part.xRot);
		MemoryUtil.memPutFloat(p + 16, part.yRot);
		MemoryUtil.memPutFloat(p + 20, part.zRot);
		MemoryUtil.memPutFloat(p + 24, part.xScale);
		MemoryUtil.memPutFloat(p + 28, part.yScale);
		MemoryUtil.memPutFloat(p + 32, part.zScale);
		MemoryUtil.memPutInt(p + 36, parent);

		if (!part.skipDraw) {
			for (ModelPart.Cube cube : cubes) {
				CubeId id = (CubeId) cube;
				if (id.vesuvian$id() == 0) id.vesuvian$setId(register(cube) + 1);
				long c = batch.cubes.append();
				MemoryUtil.memPutInt(c, id.vesuvian$id() - 1);
				MemoryUtil.memPutInt(c + 4, index);
				MemoryUtil.memPutInt(c + 8, model);
			}
		}
		for (ModelPart child : children) addPart(batch, child, index, model, firstPart);
	}

	private static int register(ModelPart.Cube cube) {
		Gfx gfx = VulkanBootstrap.gfx();
		if (meshCount == meshCapacity) {
			int grown = Math.max(4096, meshCapacity * 2);
			Vma.Buffer bigger = gfx.vma.buffer("Cube meshes", (long) grown * CUBE_MESH,
					VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, Vma.Kind.UPLOAD);
			if (meshes != null) {
				Vma.Buffer old = meshes;
				MemoryUtil.memCopy(old.mapped, bigger.mapped, (long) meshCount * CUBE_MESH);
				gfx.defer(() -> gfx.vma.destroy(old));
			}
			meshes = bigger;
			meshCapacity = grown;
		}
		long p = meshes.mapped + (long) meshCount * CUBE_MESH;
		MemoryUtil.memSet(p, 0, CUBE_MESH);
		for (ModelPart.Polygon poly : cube.polygons) {
			for (ModelPart.Vertex v : poly.vertices()) {
				MemoryUtil.memPutFloat(p, v.worldX());
				MemoryUtil.memPutFloat(p + 4, v.worldY());
				MemoryUtil.memPutFloat(p + 8, v.worldZ());
				MemoryUtil.memPutFloat(p + 12, v.u());
				MemoryUtil.memPutFloat(p + 16, v.v());
				MemoryUtil.memPutFloat(p + 20, poly.normal().x());
				MemoryUtil.memPutFloat(p + 24, poly.normal().y());
				MemoryUtil.memPutFloat(p + 28, poly.normal().z());
				p += 32;
			}
		}
		return meshCount++;
	}

	public static void beginDraw(BufferBuilder builder) {
		Batch b = ((Target) builder).vesuvian$batch();
		if (b == null) return;
		((Target) builder).vesuvian$setBatch(null);
		if (b.cubes.count > 0) {
			Gfx gfx = VulkanBootstrap.gfx();
			long models = b.models.bytes(), parts = b.parts.bytes(), cubes = b.cubes.bytes();
			long o = gfx.staging.allocate(models + parts + cubes, 16);
			long p = gfx.staging.pointer(o), address = gfx.staging.address(o);
			MemoryUtil.memCopy(b.parts.ptr, p + models, parts);
			if (b.farFirst && b.models.count > 1) copyFarFirst(b, p, p + models + parts);
			else {
				MemoryUtil.memCopy(b.models.ptr, p, models);
				MemoryUtil.memCopy(b.cubes.ptr, p + models + parts, cubes);
			}
			drawAddresses[0] = address;
			drawAddresses[1] = address + models;
			drawAddresses[2] = address + models + parts;
			drawAddresses[3] = meshes.address;
			drawCount = b.cubes.count;
			frameCubes += drawCount;
			RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
			drawIndices = seq.getBuffer(drawCount * INDICES_PER_CUBE);
			drawIndexType = seq.type();
			for (int i = 0; i < 4; i++) builder.addVertex(0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0);
		}
		b.models.count = b.parts.count = b.cubes.count = 0;
		POOL.push(b);
	}

	public static void endDraw() {
		drawCount = 0;
		drawIndices = null;
	}

	public static int drawCount() {
		return drawCount;
	}

	public static long[] drawAddresses() {
		return drawAddresses;
	}

	public static GpuBuffer drawIndices() {
		return drawIndices;
	}

	public static VertexFormat.IndexType drawIndexType() {
		return drawIndexType;
	}

	public static void frameEnded() {
		lastFrameCubes = frameCubes;
		frameCubes = 0;
	}

	public static void destroy() {
		if (meshes != null) VulkanBootstrap.device().gfx.vma.destroy(meshes);
		meshes = null;
	}
}
