package dev.vesuvian.terrain;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import dev.vesuvian.backend.*;
import dev.vesuvian.config.VesuvianConfig;
import dev.vesuvian.memory.ChunkArena;
import dev.vesuvian.memory.Vma;
import dev.vesuvian.terrain.mesh.*;
import dev.vesuvian.vk.Gfx;
import dev.vesuvian.vk.Shaders;
import dev.vesuvian.vk.VkDebug;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.CrashReport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.*;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.util.Comparator;
import java.util.OptionalDouble;
import java.util.OptionalInt;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.*;
import static org.lwjgl.vulkan.VK13.*;

public final class TerrainRenderer {
	private static final int MAX_QUADS_PER_DRAW = 131072;
	private static final int DRAW = 20;
	private static final int RUNS = 4;
	private static final int COUNTS = 32;

	private final Gfx gfx;
	private final VkEncoder enc;
	public final MeshWorkers workers;
	private final ChunkArena vertices, indices;
	private final SectionTable table;
	private final BindlessTable bindless;
	private final HiZPyramid pyramid;
	private final long cullSetLayout, cullLayout, cullPipeline, drawLayout;
	private final long solidPipeline, cutoutPipeline, translucentPipeline, tripwirePipeline;
	private final Vma.Buffer quadIndices, counts;
	private final Vma.Buffer[] stats = new Vma.Buffer[Gfx.FRAMES];
	private final Vma.Buffer[] draws = new Vma.Buffer[6];
	private Vma.Buffer visible, order;
	private int drawCapacity, orderCapacity;
	private final ObjectArrayList<GpuSectionMesh> orderedSections = new ObjectArrayList<>();
	private boolean orderDirty = true;
	private int orderCount, camSx = Integer.MIN_VALUE, camSy, camSz;
	private Vec3 camera = Vec3.ZERO;
	private final long epochMs = Util.getMillis();
	private long frameAddress;
	private boolean occlusion;
	public int tested, drawn;
	public final OcclusionReadback readback;
	private final ObjectArrayList<GpuSectionMesh> live = new ObjectArrayList<>();
	private Vma.Buffer opaqueOrder;
	private int opaqueOrderCapacity, opaqueCount;
	private boolean liveDirty = true;
	private int[] buckets = new int[256];
	private final Matrix4f modelViewNow = new Matrix4f(), projectionNow = new Matrix4f(), modelViewLast = new Matrix4f(), projectionLast = new Matrix4f();
	private Vec3 cameraNow = Vec3.ZERO, cameraLast = Vec3.ZERO;
	private int settingsLast, stableFrames;
	private VkTextureView depthLast;

	public TerrainRenderer(VkGpuDevice device) {
		gfx = device.gfx;
		enc = device.encoder;
		Minecraft mc = Minecraft.getInstance();
		workers = new MeshWorkers(mc.getBlockRenderer(), mc.getBlockEntityRenderDispatcher(), VesuvianConfig.get().workerThreads);
		vertices = new ChunkArena(gfx, "Chunk vertices", TerrainVertex.QUAD, (192L << 20) / TerrainVertex.QUAD, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
		indices = new ChunkArena(gfx, "Translucent indices", 24, (8L << 20) / 24, VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
		table = new SectionTable(gfx, enc, 16384);
		bindless = new BindlessTable(gfx);
		quadIndices = createQuadIndices();
		counts = gfx.vma.buffer("Draw counts", COUNTS * 2, VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
				| VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, Vma.Kind.DEVICE);
		for (int i = 0; i < stats.length; i++) {
			stats[i] = gfx.vma.buffer("Draw statistics", COUNTS * 2, VK_BUFFER_USAGE_TRANSFER_DST_BIT, Vma.Kind.READBACK);
			MemoryUtil.memSet(stats[i].mapped, 0, COUNTS * 2);
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var lp = stack.mallocLong(1);
			VkDescriptorSetLayoutBinding.Buffer b = VkDescriptorSetLayoutBinding.calloc(1, stack);
			b.get(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			check(vkCreateDescriptorSetLayout(gfx.ctx.device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(b), null, lp), "cull set layout");
			cullSetLayout = lp.get(0);
		}
		pyramid = new HiZPyramid(gfx, cullSetLayout);
		readback = new OcclusionReadback(gfx);
		cullLayout = Shaders.layout(gfx, cullSetLayout, 56, VK_SHADER_STAGE_COMPUTE_BIT);
		cullPipeline = Shaders.compute(gfx, "cull.comp", cullLayout);
		drawLayout = Shaders.layout(gfx, bindless.setLayout, 56, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT);
		long vs = Shaders.load(gfx, "terrain.vert"), fs = Shaders.load(gfx, "terrain.frag");
		solidPipeline = pipeline(vs, fs, 0f, false, "terrain solid");
		cutoutPipeline = pipeline(vs, fs, 0.5f, false, "terrain cutout");
		translucentPipeline = pipeline(vs, fs, 0.01f, true, "terrain translucent");
		tripwirePipeline = pipeline(vs, fs, 0.1f, true, "terrain tripwire");
		vkDestroyShaderModule(gfx.ctx.device, vs, null);
		vkDestroyShaderModule(gfx.ctx.device, fs, null);
	}

	private Vma.Buffer createQuadIndices() {
		long bytes = MAX_QUADS_PER_DRAW * 24L;
		Vma.Buffer b = gfx.vma.buffer("Quad indices", bytes, VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, Vma.Kind.DEVICE);
		long p = MemoryUtil.nmemAllocChecked(bytes);
		for (int q = 0; q < MAX_QUADS_PER_DRAW; q++) {
			long o = p + q * 24L;
			int v = q * 4;
			MemoryUtil.memPutInt(o, v);
			MemoryUtil.memPutInt(o + 4, v + 1);
			MemoryUtil.memPutInt(o + 8, v + 2);
			MemoryUtil.memPutInt(o + 12, v + 2);
			MemoryUtil.memPutInt(o + 16, v + 3);
			MemoryUtil.memPutInt(o + 20, v);
		}
		gfx.transfer.upload(p, bytes, b.handle, 0);
		MemoryUtil.nmemFree(p);
		return b;
	}

	private long pipeline(long vs, long fs, float cutout, boolean blend, String name) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkSpecializationMapEntry.Buffer me = VkSpecializationMapEntry.calloc(1, stack);
			me.get(0).set(0, 0, 4);
			ByteBuffer data = stack.malloc(4).putFloat(0, cutout);
			VkSpecializationInfo spec = VkSpecializationInfo.calloc(stack).pMapEntries(me).pData(data);
			VkPipelineShaderStageCreateInfo.Buffer st = VkPipelineShaderStageCreateInfo.calloc(2, stack);
			st.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vs).pName(stack.UTF8("main"));
			st.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fs).pName(stack.UTF8("main")).pSpecializationInfo(spec);
			VkPipelineColorBlendAttachmentState.Buffer ba = VkPipelineColorBlendAttachmentState.calloc(1, stack);
			ba.get(0).colorWriteMask(15);
			if (blend) {
				ba.get(0).blendEnable(true).srcColorBlendFactor(VK_BLEND_FACTOR_SRC_ALPHA).dstColorBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
						.srcAlphaBlendFactor(VK_BLEND_FACTOR_ONE).dstAlphaBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA);
			}
			VkPipelineRenderingCreateInfo rc = VkPipelineRenderingCreateInfo.calloc(stack).sType$Default().colorAttachmentCount(1)
					.pColorAttachmentFormats(stack.ints(VK_FORMAT_R8G8B8A8_UNORM)).depthAttachmentFormat(VK_FORMAT_D32_SFLOAT);
			VkGraphicsPipelineCreateInfo.Buffer ci = VkGraphicsPipelineCreateInfo.calloc(1, stack);
			ci.get(0).sType$Default().pNext(rc.address()).pStages(st).layout(drawLayout)
					.pVertexInputState(VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default())
					.pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default().topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST))
					.pViewportState(VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1))
					.pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default().cullMode(VK_CULL_MODE_BACK_BIT)
							.frontFace(VK_FRONT_FACE_CLOCKWISE).lineWidth(1))
					.pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default().rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
					.pDepthStencilState(VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default().depthTestEnable(true).depthWriteEnable(true)
							.depthCompareOp(VK_COMPARE_OP_LESS_OR_EQUAL))
					.pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default().pAttachments(ba))
					.pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default().pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR)));
			var lp = stack.mallocLong(1);
			check(vkCreateGraphicsPipelines(gfx.ctx.device, gfx.pipelineCache.handle, ci, null, lp), name);
			VkDebug.name(gfx.ctx.device, VK_OBJECT_TYPE_PIPELINE, lp.get(0), name);
			return lp.get(0);
		}
	}

	private Vma.Buffer storage(String name, long size, int extra) {
		return gfx.vma.buffer(name, size, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT | extra, Vma.Kind.DEVICE);
	}

	private void retire(Vma.Buffer b) {
		if (b != null) gfx.defer(() -> gfx.vma.destroy(b));
	}

	public void setMatrices(Matrix4f modelView, Matrix4f projection, Vec3 camera) {
		modelViewNow.set(modelView);
		projectionNow.set(projection);
		cameraNow = camera;
		readback.beginFrame();
	}

	public void setCamera(Vec3 pos) {
		camera = pos;
		workers.setCamera(pos.x, pos.y, pos.z);
	}

	public void rebuild(SectionRenderDispatcher.RenderSection section, RenderSectionRegion region, boolean now) {
		RenderSectionExt ext = (RenderSectionExt) section;
		MeshWorkers.Task t = MeshWorkers.Task.build(SectionPos.of(section.getSectionNode()), section, region, section.isDirtyFromPlayer());
		ext.vesuvian$setBuild(t);
		if (now) finish(workers.buildNow(t));
		else workers.submit(t);
	}

	public void resort(SectionRenderDispatcher.RenderSection section) {
		if (!(section.getSectionMesh() instanceof GpuSectionMesh m) || m.centers == null) return;
		TranslucencyPointOfView pov = TranslucencyPointOfView.of(camera, section.getSectionNode());
		if (!m.isDifferentPointOfView(pov) && !pov.isAxisAligned()) return;
		MeshWorkers.Task t = MeshWorkers.Task.sort(SectionPos.of(section.getSectionNode()), section, m.centers);
		((RenderSectionExt) section).vesuvian$setSort(t);
		m.pointOfView = pov;
		workers.submit(t);
	}

	public void drain() {
		MeshWorkers.Task t;
		while ((t = workers.poll()) != null) finish(t);
	}

	private void finish(MeshWorkers.Task t) {
		SectionRenderDispatcher.RenderSection section = (SectionRenderDispatcher.RenderSection) t.owner;
		RenderSectionExt ext = (RenderSectionExt) section;
		if (t.error != null) Minecraft.getInstance().delayCrash(CrashReport.forThrowable(t.error, "Meshing section"));
		boolean current = t.isSort() ? ext.vesuvian$sort() == t : ext.vesuvian$build() == t;
		if (current) {
			if (t.isSort()) ext.vesuvian$setSort(null);
			else ext.vesuvian$setBuild(null);
		}
		if (current && !t.cancelled && t.error == null) {
			if (t.isSort()) installSort(section, t);
			else install(section, ext, t);
		}
		t.discard();
	}

	private void install(SectionRenderDispatcher.RenderSection section, RenderSectionExt ext, MeshWorkers.Task t) {
		MeshResult r = t.mesh;
		boolean solid = false, cutout = false;
		for (int b = 0; b < QuadSink.BUCKETS; b++) {
			solid |= r.quads[0][b] > 0;
			cutout |= r.quads[1][b] > 0;
		}
		GpuSectionMesh m = new GpuSectionMesh(this, t.section.x(), t.section.y(), t.section.z(), r.visibility, r.blockEntities, solid, cutout,
				r.translucentQuads, r.tripwireQuads, r.translucentCenters, TranslucencyPointOfView.of(camera, section.getSectionNode()));
		m.animated = r.animated;
		if (!r.empty()) {
			if (ext.vesuvian$uploadedTime() == 0) ext.vesuvian$setUploadedTime(Util.getMillis());
			m.slot = table.allocate();
			m.liveIndex = live.size();
			live.add(m);
			liveDirty = true;
			m.vertexOffset = vertices.allocate(r.vertexCount / 4);
			gfx.transfer.upload(r.vertices, (long) r.vertexCount * TerrainVertex.STRIDE, vertices.buffer().handle, m.vertexOffset * TerrainVertex.QUAD);
			if (r.translucentQuads > 0) uploadIndices(m, r.translucentIndices);
			table.write(m.slot, t.section.minBlockX(), t.section.minBlockY(), t.section.minBlockZ(), r, (int) (m.vertexOffset * 4),
					(int) (Math.max(0, m.indexOffset) * 6), (int) (ext.vesuvian$uploadedTime() - epochMs), ext.vesuvian$fadeDuration());
			if (m.ordered()) {
				orderedSections.add(m);
				orderDirty = true;
			}
		}
		SectionChanges.meshes++;
		ext.vesuvian$install(m);
	}

	private void uploadIndices(GpuSectionMesh m, long data) {
		m.indexOffset = indices.allocate(m.translucentQuads);
		gfx.transfer.upload(data, m.translucentQuads * 24L, indices.buffer().handle, m.indexOffset * 24);
	}

	private void installSort(SectionRenderDispatcher.RenderSection section, MeshWorkers.Task t) {
		if (!(section.getSectionMesh() instanceof GpuSectionMesh m) || m.slot < 0 || m.centers != t.centers()) return;
		long old = m.indexOffset;
		uploadIndices(m, t.sortedIndices);
		indices.free(old);
		table.setTranslucentFirstIndex(m.slot, (int) (m.indexOffset * 6));
	}

	void release(GpuSectionMesh m) {
		SectionChanges.meshes++;
		if (m.slot < 0) return;
		GpuSectionMesh last = live.removeLast();
		if (last != m) {
			live.set(m.liveIndex, last);
			last.liveIndex = m.liveIndex;
		}
		liveDirty = true;
		table.release(m.slot);
		vertices.free(m.vertexOffset);
		if (m.indexOffset >= 0) indices.free(m.indexOffset);
		if (m.ordered()) {
			orderedSections.remove(m);
			orderDirty = true;
		}
		m.slot = -1;
	}

	public void beginFrame(Matrix4fc modelView) {
		boolean changed = liveDirty || orderDirty || table.hasChanges();
		ensureBuffers();
		updateOrder();
		gfx.transfer.submitPending();
		table.upload();
		VesuvianConfig cfg = VesuvianConfig.get();
		int settings = (cfg.occlusionCulling ? 1 : 0) | (cfg.faceCulling ? 2 : 0);
		VkTextureView depthNow = (VkTextureView) Minecraft.getInstance().getMainRenderTarget().getDepthTextureView();
		changed |= settings != settingsLast || depthNow != depthLast || !modelViewNow.equals(modelViewLast) || !projectionNow.equals(projectionLast)
				|| !cameraNow.equals(cameraLast);
		stableFrames = changed ? 0 : stableFrames + 1;
		settingsLast = settings;
		depthLast = depthNow;
		modelViewLast.set(modelViewNow);
		projectionLast.set(projectionNow);
		cameraLast = cameraNow;

		Vma.Buffer st = stats[gfx.frameSlot()];
		tested = MemoryUtil.memGetInt(st.mapped + 16);
		drawn = MemoryUtil.memGetInt(st.mapped + 20) + MemoryUtil.memGetInt(st.mapped + COUNTS + 20);

		Minecraft mc = Minecraft.getInstance();
		VkTextureView atlas = (VkTextureView) mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
		VkTextureView light = (VkTextureView) mc.gameRenderer.lightTexture().getTextureView();
		VkSampler lightSampler = (VkSampler) RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
		RenderTarget main = mc.getMainRenderTarget();
		pyramid.ensure((VkTextureView) main.getDepthTextureView());
		occlusion = VesuvianConfig.get().occlusionCulling;
		if (!occlusion || opaqueCount == 0) readback.invalidate();

		long off = gfx.staging.allocate(160, 64);
		long p = gfx.staging.pointer(off);
		frameAddress = gfx.staging.address(off);
		modelView.getToAddress(p);
		MemoryUtil.memPutLong(p + 64, table.address());
		MemoryUtil.memPutLong(p + 72, vertices.buffer().address);
		MemoryUtil.memPutLong(p + 80, address(RenderSystem.getProjectionMatrixBuffer()));
		MemoryUtil.memPutLong(p + 88, ((VkGpuBuffer) RenderSystem.getGlobalSettingsUniform()).address());
		MemoryUtil.memPutLong(p + 96, address(RenderSystem.getShaderFog()));
		framePointer = p;
		MemoryUtil.memPutInt(p + 108, bindless.index(light, lightSampler));
		MemoryUtil.memPutInt(p + 112, atlas.getWidth(0));
		MemoryUtil.memPutInt(p + 116, atlas.getHeight(0));
		MemoryUtil.memPutInt(p + 120, (int) (Util.getMillis() - epochMs));
		MemoryUtil.memPutInt(p + 124, opaqueCount);
		MemoryUtil.memPutInt(p + 128, VesuvianConfig.get().faceCulling ? 1 : 0);
		MemoryUtil.memPutInt(p + 132, occlusion ? 1 : 0);
		MemoryUtil.memPutFloat(p + 136, pyramid.depthWidth);
		MemoryUtil.memPutFloat(p + 140, pyramid.depthHeight);
		MemoryUtil.memPutInt(p + 144, pyramid.levels);
		MemoryUtil.memPutInt(p + 148, orderCount);
		atlasView = atlas;
		lightView = light;
	}

	private long framePointer;
	private VkTextureView atlasView, lightView;

	private static long address(GpuBufferSlice s) {
		return ((VkGpuBuffer) s.buffer()).address() + s.offset();
	}

	private void ensureBuffers() {
		if (drawCapacity < table.capacity()) {
			drawCapacity = table.capacity();
			for (int i = 0; i < 4; i++) {
				retire(draws[i]);
				draws[i] = storage("Opaque draws " + i, (long) drawCapacity * RUNS * DRAW, VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT);
			}
			retire(visible);
			visible = storage("Section visibility", drawCapacity * 4L, 0);
			vkCmdFillBuffer(enc.beginTransfer(), visible.handle, 0, VK_WHOLE_SIZE, 1);
		}
	}

	private void updateOrder() {
		int sx = SectionPos.posToSectionCoord(camera.x), sy = SectionPos.posToSectionCoord(camera.y), sz = SectionPos.posToSectionCoord(camera.z);
		boolean moved = sx != camSx || sy != camSy || sz != camSz;
		if (liveDirty || moved) sortOpaque(sx, sy, sz);
		if (!orderDirty && !moved) return;
		orderDirty = false;
		camSx = sx;
		camSy = sy;
		camSz = sz;
		orderCount = orderedSections.size();
		if (orderCount > orderCapacity || orderCapacity == 0) {
			orderCapacity = Math.max(4096, orderCount * 2);
			retire(order);
			order = storage("Translucent order", orderCapacity * 4L, 0);
			for (int i = 4; i < 6; i++) {
				retire(draws[i]);
				draws[i] = storage("Ordered draws " + i, (long) orderCapacity * DRAW, VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT);
			}
		}
		if (orderCount == 0) return;
		for (GpuSectionMesh m : orderedSections) m.distance = Math.abs(m.sectionX - sx) + Math.abs(m.sectionY - sy) + Math.abs(m.sectionZ - sz);
		orderedSections.sort(Comparator.comparingInt((GpuSectionMesh m) -> -m.distance));
		long so = gfx.staging.allocate(orderCount * 4L, 16), p = gfx.staging.pointer(so);
		for (int i = 0; i < orderCount; i++) MemoryUtil.memPutInt(p + i * 4L, orderedSections.get(i).slot);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCopy.Buffer c = VkBufferCopy.calloc(1, stack);
			c.get(0).set(so, 0, orderCount * 4L);
			vkCmdCopyBuffer(enc.beginTransfer(), gfx.staging.handle(), order.handle, c);
		}
	}

	private void sortOpaque(int sx, int sy, int sz) {
		liveDirty = false;
		opaqueCount = live.size();
		if (opaqueCount > opaqueOrderCapacity || opaqueOrderCapacity == 0) {
			opaqueOrderCapacity = Math.max(16384, opaqueCount * 2);
			retire(opaqueOrder);
			opaqueOrder = storage("Opaque order", opaqueOrderCapacity * 4L, 0);
		}
		if (opaqueCount == 0) return;
		java.util.Arrays.fill(buckets, 0);
		int top = buckets.length - 2;
		for (int i = 0; i < opaqueCount; i++) {
			GpuSectionMesh m = live.get(i);
			m.distance = Math.min(top, Math.abs(m.sectionX - sx) + Math.abs(m.sectionY - sy) + Math.abs(m.sectionZ - sz));
			buckets[m.distance + 1]++;
		}
		for (int i = 1; i < buckets.length; i++) buckets[i] += buckets[i - 1];
		long so = gfx.staging.allocate(opaqueCount * 4L, 16), p = gfx.staging.pointer(so);
		for (int i = 0; i < opaqueCount; i++) {
			GpuSectionMesh m = live.get(i);
			MemoryUtil.memPutInt(p + buckets[m.distance]++ * 4L, m.slot);
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCopy.Buffer c = VkBufferCopy.calloc(1, stack);
			c.get(0).set(so, 0, opaqueCount * 4L);
			vkCmdCopyBuffer(enc.beginTransfer(), gfx.staging.handle(), opaqueOrder.handle, c);
		}
	}

	private void dispatch(int mode, int items) {
		VkCommandBuffer cmd = gfx.outside();
		int base = mode == 1 ? 2 : mode == 2 ? 4 : 0;
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, cullPipeline);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, cullLayout, 0, stack.longs(pyramid.cullSet), null);
			ByteBuffer pc = stack.malloc(56);
			pc.putLong(0, frameAddress).putLong(8, draws[base].address).putLong(16, draws[base + 1].address)
					.putLong(24, counts.address + (mode == 1 ? COUNTS : 0)).putLong(32, visible.address).putLong(40, mode == 2 ? order.address : opaqueOrder.address)
					.putInt(48, mode).putInt(52, drawCapacity * RUNS);
			vkCmdPushConstants(cmd, cullLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, pc);
		}
		vkCmdDispatch(cmd, (items + 63) / 64, 1, 1);
		gfx.memoryBarrier(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT,
				VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT | VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
				VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT | VK_ACCESS_2_SHADER_STORAGE_READ_BIT | VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT);
	}

	private dev.vesuvian.backend.PackRenderer pack;
	private long packAtlasSampler, packLightSampler;
	private final ByteBuffer packPush = MemoryUtil.memAlloc(dev.vesuvian.backend.PackRenderer.TERRAIN_PUSH);

	public void render(ChunkSectionLayerGroup group, GpuSampler sampler) {
		pack = dev.vesuvian.backend.PackRenderer.get();
		if (pack != null && !pack.inLevel()) pack = null;
		if (pack != null) {
			packAtlasSampler = pack.atlasSampler;
			packLightSampler = ((VkSampler) RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)).handle;
			packPush.putLong(0, table.address()).putLong(8, vertices.buffer().address)
					.putLong(16, ((VkGpuBuffer) RenderSystem.getGlobalSettingsUniform()).address()).putInt(24, 0).putInt(28, 0);
			if (group == ChunkSectionLayerGroup.OPAQUE) pack.setPhase(dev.vesuvian.backend.PackRenderer.Phase.TERRAIN);
			if (group != ChunkSectionLayerGroup.OPAQUE && !flushing) {
				pendingSampler = sampler;
				if (group == ChunkSectionLayerGroup.TRANSLUCENT) pendingTranslucent = true;
				else pendingTripwire = true;
				return;
			}
			if (group == ChunkSectionLayerGroup.OPAQUE) pendingTranslucent = pendingTripwire = false;
			if (group == ChunkSectionLayerGroup.OPAQUE && pack.shadowEnabled()) {
				dev.vesuvian.vk.Prof.mark("shader shadow terrain");
				shadowPass();
			}
			boolean opaque = group == ChunkSectionLayerGroup.OPAQUE;
			dev.vesuvian.vk.Prof.mark(opaque ? "terrain setup & uploads" : "shader water & glass");
			try {
				render0(group, sampler);
			} finally {
				if (group == ChunkSectionLayerGroup.OPAQUE) pack.setPhase(dev.vesuvian.backend.PackRenderer.Phase.ENTITIES);
			}
			dev.vesuvian.vk.Prof.mark(opaque ? "entities & block entities" : "shader after water");
			return;
		}
		dev.vesuvian.vk.Prof.mark(group == ChunkSectionLayerGroup.OPAQUE ? "terrain setup & uploads" : "terrain translucent");
		render0(group, sampler);
		dev.vesuvian.vk.Prof.mark(group == ChunkSectionLayerGroup.OPAQUE ? "entities & block entities" : "main pass other");
	}

	private boolean pendingTranslucent, pendingTripwire, flushing;
	private GpuSampler pendingSampler;

	public void flushTranslucent() {
		if (!pendingTranslucent && !pendingTripwire) return;
		flushing = true;
		try {
			if (pendingTranslucent) render(ChunkSectionLayerGroup.TRANSLUCENT, pendingSampler);
			if (pendingTripwire) render(ChunkSectionLayerGroup.TRIPWIRE, pendingSampler);
		} finally {
			flushing = false;
			pendingTranslucent = pendingTripwire = false;
		}
	}

	private final Vma.Buffer[] shadowDraws = new Vma.Buffer[2];
	private Vma.Buffer shadowCounts;
	private int shadowCapacity;

	private void shadowPass() {
		if (opaqueCount == 0 || atlasView == null) return;
		int cap = drawCapacity * RUNS;
		if (shadowCapacity != cap) {
			retire(shadowDraws[0]);
			retire(shadowDraws[1]);
			shadowDraws[0] = storage("Shadow draws 0", 2L * cap * DRAW, VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT);
			shadowDraws[1] = storage("Shadow draws 1", (long) cap * DRAW, VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT);
			shadowCapacity = cap;
		}
		if (shadowCounts == null) {
			shadowCounts = gfx.vma.buffer("Shadow counts", COUNTS, VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
					| VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, Vma.Kind.DEVICE);
		}
		long off = gfx.staging.allocate(160 + 64, 64), p = gfx.staging.pointer(off);
		MemoryUtil.memCopy(framePointer, p, 160);
		pack.uniforms.shadowView.getToAddress(p);
		pack.uniforms.shadowProj.getToAddress(p + 160);
		MemoryUtil.memPutLong(p + 80, gfx.staging.address(off) + 160);
		MemoryUtil.memPutInt(p + 128, 0);
		MemoryUtil.memPutInt(p + 132, 0);
		gfx.memoryBarrier(VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT | VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT | VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT,
				VK_PIPELINE_STAGE_2_CLEAR_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT);
		VkCommandBuffer cmd = gfx.outside();
		vkCmdFillBuffer(cmd, shadowCounts.handle, 0, VK_WHOLE_SIZE, 0);
		gfx.memoryBarrier(VK_PIPELINE_STAGE_2_CLEAR_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
				VK_ACCESS_2_SHADER_STORAGE_READ_BIT | VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT);
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, cullPipeline);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, cullLayout, 0, stack.longs(pyramid.cullSet), null);
			ByteBuffer pc = stack.malloc(56);
			pc.putLong(0, gfx.staging.address(off)).putLong(8, shadowDraws[0].address).putLong(16, shadowDraws[1].address)
					.putLong(24, shadowCounts.address).putLong(32, visible.address).putLong(40, opaqueOrder.address).putInt(48, 3).putInt(52, cap);
			vkCmdPushConstants(cmd, cullLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, pc);
		}
		vkCmdDispatch(cmd, (opaqueCount + 63) / 64, 1, 1);
		gfx.memoryBarrier(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT,
				VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT, VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT);
		enc.markWork();
		pack.beginShadowPass();
		for (int layer = 0; layer < 2; layer++) {
			dev.vesuvian.backend.PackRenderer.Draw d = pack.shadowTerrain(layer);
			if (d == null || d == dev.vesuvian.backend.PackRenderer.SKIP) continue;
			VkCommandBuffer c = pack.beginTerrain(d, atlasView, packAtlasSampler, lightView, packLightSampler, packPush);
			vkCmdBindIndexBuffer(c, quadIndices.handle, 0, VK_INDEX_TYPE_UINT32);
			vkCmdDrawIndexedIndirectCount(c, shadowDraws[layer].handle, 0, shadowCounts.handle, layer * 4L, cap, DRAW);
			enc.draws++;
		}
		enc.endRendering();
		dev.vesuvian.vk.Prof.mark("shader shadow entities");
		pack.renderShadowEntities();
		dev.vesuvian.vk.Prof.mark("shader shadow translucent");
		pack.shadowCopy();
		dev.vesuvian.backend.PackRenderer.Draw d = pack.shadowTerrain(2);
		if (d != null && d != dev.vesuvian.backend.PackRenderer.SKIP) {
			VkCommandBuffer c = pack.beginTerrain(d, atlasView, packAtlasSampler, lightView, packLightSampler, packPush);
			vkCmdBindIndexBuffer(c, indices.buffer().handle, 0, VK_INDEX_TYPE_UINT32);
			vkCmdDrawIndexedIndirectCount(c, shadowDraws[0].handle, (long) cap * DRAW, shadowCounts.handle, 8, cap, DRAW);
			enc.draws++;
		}
		enc.endRendering();
	}

	private void render0(ChunkSectionLayerGroup group, GpuSampler sampler) {
		RenderTarget target = group.outputTarget();
		VkTextureView color = (VkTextureView) target.getColorTextureView(), depth = (VkTextureView) target.getDepthTextureView();
		if (opaqueCount == 0) {
			if (group == ChunkSectionLayerGroup.OPAQUE) runSky();
			return;
		}
		switch (group) {
			case OPAQUE -> {
				atlasIndex = bindless.index(atlasView, (VkSampler) sampler);
				MemoryUtil.memPutInt(framePointer + 104, atlasIndex);
				rgss = Minecraft.getInstance().options.textureFiltering().get() == net.minecraft.client.TextureFilteringMethod.RGSS;
				writePush();
				dev.vesuvian.vk.Prof.mark("terrain upload flush");
				enc.flushTransfers();
				dev.vesuvian.vk.Prof.mark("terrain after upload flush");
				if (stableFrames >= 4 && VesuvianConfig.get().reuseWhenStill) {
					drawOpaque(color, depth, 0);
					dev.vesuvian.vk.Prof.mark("sky");
					runSky();
					return;
				}
				long now = System.nanoTime();
				boolean refresh = occlusion && (stableFrames > 0 || now - lastOcclusion >= VesuvianConfig.get().occlusionRefreshMs * 1_000_000L);
				if (refresh) lastOcclusion = now;
				gfx.memoryBarrier(VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT | VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_2_COPY_BIT,
						VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT, VK_PIPELINE_STAGE_2_CLEAR_BIT | VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
						VK_ACCESS_2_TRANSFER_WRITE_BIT | VK_ACCESS_2_SHADER_STORAGE_READ_BIT | VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT);
				dev.vesuvian.vk.Prof.mark("terrain culling (gpu)");
				vkCmdFillBuffer(gfx.cmd(), counts.handle, 0, VK_WHOLE_SIZE, 0);
				gfx.memoryBarrier(VK_PIPELINE_STAGE_2_CLEAR_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
						VK_ACCESS_2_SHADER_STORAGE_READ_BIT | VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT);
				dispatch(0, opaqueCount);
				drawOpaque(color, depth, 0);
				if (refresh) {
					dev.vesuvian.vk.Prof.mark("terrain occlusion recheck");
					pyramid.build();
					readback.record(pyramid, modelViewNow, projectionNow, cameraNow);
					dispatch(1, opaqueCount);
					drawOpaque(color, depth, 1);
				}
				dev.vesuvian.vk.Prof.mark("sky");
				runSky();
				dev.vesuvian.vk.Prof.mark("translucent sorting (gpu)");
				if (orderCount > 0) dispatch(2, orderCount);
				if (refresh) copyStats();
			}
			case TRANSLUCENT -> {
				drawOrdered(color, depth, translucentPipeline, draws[4], indices.buffer().handle);
			}
			case TRIPWIRE -> drawOrdered(color, depth, tripwirePipeline, draws[5], quadIndices.handle);
		}
	}

	private final ByteBuffer push = MemoryUtil.memAlloc(56);

	private void writePush() {
		push.putLong(0, frameAddress).putInt(8, atlasIndex).putInt(12, rgss ? 1 : 0).putFloat(48, 1f / atlasView.getWidth(0)).putFloat(52, 1f / atlasView.getHeight(0));
		GpuBufferSlice fog = RenderSystem.getShaderFog();
		MemoryUtil.memCopy(((VkGpuBuffer) fog.buffer()).mapped() + fog.offset(), MemoryUtil.memAddress(push) + 16, 32);
	}

	private Runnable sky;
	private int atlasIndex;
	private boolean rgss;
	private long lastOcclusion;

	public void deferSky(Runnable draw) {
		sky = draw;
	}

	private void runSky() {
		Runnable draw = sky;
		sky = null;
		if (draw == null) return;
		GpuBufferSlice fog = RenderSystem.getShaderFog();
		VkGpuDevice device = dev.vesuvian.VulkanBootstrap.device();
		device.farPlane = true;
		try {
			draw.run();
		} finally {
			device.farPlane = false;
			RenderSystem.setShaderFog(fog);
		}
	}

	private VkCommandBuffer begin(VkTextureView color, VkTextureView depth) {
		atlasView.tex.transition(VkTexture.State.SAMPLED);
		lightView.tex.transition(VkTexture.State.SAMPLED);
		VkCommandBuffer cmd = enc.ensureRendering(color, depth, OptionalInt.empty(), OptionalDouble.empty());
		gfx.epoch++;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, drawLayout, 0, stack.longs(bindless.set), null);
			vkCmdPushConstants(cmd, drawLayout, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, push);
		}
		return cmd;
	}

	private void drawOpaque(VkTextureView color, VkTextureView depth, int mode) {
		if (pack != null) {
			int max = Math.min(opaqueCount, drawCapacity) * RUNS;
			boolean[] early = new boolean[2];
			for (int layer = 0; layer < 2; layer++) {
				dev.vesuvian.backend.PackRenderer.Draw d = VesuvianConfig.get().packDepthPrepass ? pack.terrainDepth(layer) : null;
				if (d == null) continue;
				if (mode == 0) dev.vesuvian.vk.Prof.mark(layer == 0 ? "terrain depth pre-pass solid" : "terrain depth pre-pass cutout");
				early[layer] = true;
				VkCommandBuffer cmd = pack.beginTerrain(d, atlasView, packAtlasSampler, lightView, packLightSampler, packPush);
				vkCmdBindIndexBuffer(cmd, quadIndices.handle, 0, VK_INDEX_TYPE_UINT32);
				vkCmdDrawIndexedIndirectCount(cmd, draws[mode * 2 + layer].handle, 0, counts.handle, mode * COUNTS + layer * 4L, max, DRAW);
				enc.draws++;
			}
			for (int layer = 0; layer < 2; layer++) {
				dev.vesuvian.backend.PackRenderer.Draw d = early[layer] ? pack.terrainAfterDepth(layer) : pack.terrain(layer);
				if (d == null || d == dev.vesuvian.backend.PackRenderer.SKIP) continue;
				if (mode == 0) dev.vesuvian.vk.Prof.mark(layer == 0 ? "terrain solid blocks" : "terrain cutout blocks (leaves, grass)");
				VkCommandBuffer cmd = pack.beginTerrain(d, atlasView, packAtlasSampler, lightView, packLightSampler, packPush);
				vkCmdBindIndexBuffer(cmd, quadIndices.handle, 0, VK_INDEX_TYPE_UINT32);
				vkCmdDrawIndexedIndirectCount(cmd, draws[mode * 2 + layer].handle, 0, counts.handle, mode * COUNTS + layer * 4L, max, DRAW);
				enc.draws++;
			}
			return;
		}
		int max = Math.min(opaqueCount, drawCapacity) * RUNS;
		for (int layer = 0; layer < 2; layer++) {
			if (mode == 0) dev.vesuvian.vk.Prof.mark(layer == 0 ? "terrain solid blocks" : "terrain cutout blocks (leaves, grass)");
			VkCommandBuffer cmd = begin(color, depth);
			if (layer == 0 || dev.vesuvian.vk.Prof.ON) vkCmdBindIndexBuffer(cmd, quadIndices.handle, 0, VK_INDEX_TYPE_UINT32);
			vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layer == 0 ? solidPipeline : cutoutPipeline);
			vkCmdDrawIndexedIndirectCount(cmd, draws[mode * 2 + layer].handle, 0, counts.handle, mode * COUNTS + layer * 4L, max, DRAW);
			enc.draws++;
		}
	}

	private void drawOrdered(VkTextureView color, VkTextureView depth, long pipeline, Vma.Buffer list, long indexBuffer) {
		if (orderCount == 0) return;
		if (pack != null) {
			dev.vesuvian.backend.PackRenderer.Draw d = pack.terrain(pipeline == tripwirePipeline ? 3 : 2);
			if (d == null || d == dev.vesuvian.backend.PackRenderer.SKIP) return;
			VkCommandBuffer cmd = pack.beginTerrain(d, atlasView, packAtlasSampler, lightView, packLightSampler, packPush);
			vkCmdBindIndexBuffer(cmd, indexBuffer, 0, VK_INDEX_TYPE_UINT32);
			vkCmdDrawIndexedIndirect(cmd, list.handle, 0, orderCount, DRAW);
			enc.draws++;
			return;
		}
		VkCommandBuffer cmd = begin(color, depth);
		vkCmdBindIndexBuffer(cmd, indexBuffer, 0, VK_INDEX_TYPE_UINT32);
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
		vkCmdDrawIndexedIndirect(cmd, list.handle, 0, orderCount, DRAW);
		enc.draws++;
	}

	private void copyStats() {
		VkCommandBuffer cmd = gfx.outside();
		gfx.memoryBarrier(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT, VK_PIPELINE_STAGE_2_COPY_BIT, VK_ACCESS_2_TRANSFER_READ_BIT);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCopy.Buffer c = VkBufferCopy.calloc(1, stack);
			c.get(0).size(COUNTS * 2);
			vkCmdCopyBuffer(cmd, counts.handle, stats[gfx.frameSlot()].handle, c);
		}
		gfx.memoryBarrier(VK_PIPELINE_STAGE_2_COPY_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_2_HOST_BIT, VK_ACCESS_2_HOST_READ_BIT);
		enc.markWork();
	}

	public String stats() {
		return String.format("sections %d, tested %d, drawn %d, hidden entities %d/%d, queue %d, arena %d/%d MB", table.live(), tested, drawn, readback.hidden, readback.tested, workers.queued(),
				vertices.usedBytes() >> 20, vertices.capacityBytes() >> 20);
	}

	public void destroy() {
		workers.close();
		pyramid.destroy();
		gfx.drain();
		vertices.destroy();
		indices.destroy();
		table.destroy();
		bindless.destroy();
		for (Vma.Buffer b : stats) gfx.vma.destroy(b);
		for (Vma.Buffer b : draws) if (b != null) gfx.vma.destroy(b);
		for (Vma.Buffer b : shadowDraws) if (b != null) gfx.vma.destroy(b);
		if (shadowCounts != null) gfx.vma.destroy(shadowCounts);
		if (visible != null) gfx.vma.destroy(visible);
		if (order != null) gfx.vma.destroy(order);
		if (opaqueOrder != null) gfx.vma.destroy(opaqueOrder);
		readback.destroy();
		gfx.vma.destroy(counts);
		gfx.vma.destroy(quadIndices);
		VkDevice d = gfx.ctx.device;
		for (long p : new long[]{solidPipeline, cutoutPipeline, translucentPipeline, tripwirePipeline, cullPipeline}) vkDestroyPipeline(d, p, null);
		vkDestroyPipelineLayout(d, cullLayout, null);
		vkDestroyPipelineLayout(d, drawLayout, null);
		vkDestroyDescriptorSetLayout(d, cullSetLayout, null);
	}
}
