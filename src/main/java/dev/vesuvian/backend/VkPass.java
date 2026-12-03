package dev.vesuvian.backend;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.vesuvian.entity.InstanceBatcher;
import dev.vesuvian.vk.Gfx;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

import static org.lwjgl.vulkan.KHRPushDescriptor.vkCmdPushDescriptorSetKHR;
import static org.lwjgl.vulkan.VK10.*;

final class VkPass implements RenderPass {
	private record Tex(VkTextureView view, VkSampler sampler) {
	}

	private final VkEncoder enc;
	private final Gfx gfx;
	private final VkTextureView color, depth;
	private OptionalInt clearColor;
	private OptionalDouble clearDepth;
	private boolean closed;

	private VkPipelineObject pipeline;
	private final HashMap<String, GpuBufferSlice> uniforms = new HashMap<>();
	private final HashMap<String, Tex> textures = new HashMap<>();
	private GpuBuffer vertexBuffer, indexBuffer;
	private VertexFormat.IndexType indexType = VertexFormat.IndexType.INT;
	private boolean scissor, scissorUsed;
	private int sx, sy, sw, sh;
	private int epoch = -1;
	private VkPipelineObject boundPipeline;
	private GpuBuffer boundVertex, boundIndex;
	private VertexFormat.IndexType boundIndexType;
	private boolean descriptorsDirty, scissorDirty;

	private static final class Rec {
		VkTextureView color, depth;
		VkPipelineObject pipeline;
		HashMap<String, GpuBufferSlice> uniforms;
		HashMap<String, Tex> textures;
		GpuBuffer vertex, index, instanceIndices;
		VertexFormat.IndexType indexType, instanceType;
		boolean scissor;
		int sx, sy, sw, sh, kind, base, first, count, instances;
		long[] addresses;
	}

	private static @Nullable ArrayList<Rec> recording, recorded;
	private static long recordedFrame = -1;

	static void startRecording() {
		recording = new ArrayList<>();
	}

	static void stopRecording(Gfx gfx, boolean keep) {
		recorded = keep ? recording : null;
		recordedFrame = gfx.frameNumber();
		recording = null;
	}

	static boolean hasRecording(Gfx gfx) {
		return recorded != null && recordedFrame == gfx.frameNumber();
	}

	static void replay(VkEncoder enc) {
		List<Rec> list = recorded;
		recorded = null;
		if (list == null) return;
		VkPass pass = null;
		for (Rec r : list) {
			if (r.color.isClosed() || r.depth != null && r.depth.isClosed()) continue;
			if (pass == null || pass.color != r.color || pass.depth != r.depth) {
				if (pass != null) pass.close();
				pass = (VkPass) enc.createRenderPass(() -> "entities", r.color, OptionalInt.empty(), r.depth, OptionalDouble.empty());
			}
			pass.pipeline = r.pipeline;
			pass.textures.clear();
			pass.textures.putAll(r.textures);
			pass.uniforms.clear();
			pass.uniforms.putAll(r.uniforms);
			pass.descriptorsDirty = true;
			pass.vertexBuffer = r.vertex;
			pass.indexBuffer = r.index;
			pass.indexType = r.indexType;
			if (r.scissor) pass.enableScissor(r.sx, r.sy, r.sw, r.sh);
			else pass.disableScissor();
			switch (r.kind) {
				case 0 -> {
					VkCommandBuffer cmd = pass.prepare(true);
					if (cmd != null) vkCmdDrawIndexed(cmd, r.count, Math.max(1, r.instances), r.first, r.base, 0);
				}
				case 1 -> {
					VkCommandBuffer cmd = pass.prepare(false);
					if (cmd != null) vkCmdDraw(cmd, r.count, 1, r.first, 0);
				}
				default -> pass.drawInstances(r.addresses, r.count, r.instanceIndices, r.instanceType);
			}
		}
		if (pass != null) pass.close();
	}

	private Rec record(int kind, int base, int first, int count, int instances) {
		Rec r = new Rec();
		r.color = color;
		r.depth = depth;
		r.pipeline = pipeline;
		r.uniforms = new HashMap<>(uniforms);
		r.textures = new HashMap<>(textures);
		r.vertex = vertexBuffer;
		r.index = indexBuffer;
		r.indexType = indexType;
		r.scissor = scissor;
		r.sx = sx;
		r.sy = sy;
		r.sw = sw;
		r.sh = sh;
		r.kind = kind;
		r.base = base;
		r.first = first;
		r.count = count;
		r.instances = instances;
		recording.add(r);
		return r;
	}

	private void recordInstances() {
		Rec r = record(2, 0, 0, InstanceBatcher.drawCount(), 1);
		r.addresses = InstanceBatcher.drawAddresses().clone();
		r.instanceIndices = InstanceBatcher.drawIndices();
		r.instanceType = InstanceBatcher.drawIndexType();
	}

	private boolean mainTarget() {
		return color.tex == ((VkTextureView) net.minecraft.client.Minecraft.getInstance().getMainRenderTarget().getColorTextureView()).tex;
	}

	VkPass(VkEncoder enc, VkTextureView color, @Nullable VkTextureView depth, OptionalInt clearColor, OptionalDouble clearDepth) {
		this.enc = enc;
		this.gfx = enc.gfx;
		this.color = color;
		this.depth = depth;
		this.clearColor = clearColor;
		this.clearDepth = clearDepth;
	}

	@Override
	public void pushDebugGroup(Supplier<String> label) {
	}

	@Override
	public void popDebugGroup() {
	}

	@Override
	public void setPipeline(RenderPipeline p) {
		pipeline = enc.device.pipeline(p);
	}

	@Override
	public void bindTexture(String name, @Nullable GpuTextureView view, @Nullable GpuSampler sampler) {
		if (view == null || sampler == null) textures.remove(name);
		else textures.put(name, new Tex((VkTextureView) view, (VkSampler) sampler));
		descriptorsDirty = true;
	}

	@Override
	public void setUniform(String name, GpuBuffer buffer) {
		setUniform(name, buffer.slice());
	}

	@Override
	public void setUniform(String name, GpuBufferSlice slice) {
		uniforms.put(name, slice);
		descriptorsDirty = true;
	}

	@Override
	public void enableScissor(int x, int y, int w, int h) {
		scissor = scissorUsed = true;
		sx = x;
		sy = y;
		sw = w;
		sh = h;
		scissorDirty = true;
	}

	@Override
	public void disableScissor() {
		scissorDirty |= scissor;
		scissor = false;
	}

	@Override
	public void setVertexBuffer(int slot, GpuBuffer buffer) {
		if (slot != 0) throw new IllegalArgumentException("Vertex buffer slot is out of range: " + slot);
		vertexBuffer = buffer;
	}

	@Override
	public void setIndexBuffer(GpuBuffer buffer, VertexFormat.IndexType type) {
		indexBuffer = buffer;
		indexType = type;
	}

	private void begin() {
		enc.ensureRendering(color, depth, clearColor, clearDepth);
		clearColor = OptionalInt.empty();
		clearDepth = OptionalDouble.empty();
	}

	private PackPipeline packBound;
	private int packEpoch = -2, packPhase = -1;
	private GpuBuffer packVertex, packIndex;
	private VertexFormat.IndexType packIndexType;

	private @Nullable VkCommandBuffer preparePack(PackRenderer pr, boolean indexed) {
		VkPipelineObject vp = pipeline;
		if (vp == null || vp.info == null || !color.exists) return null;
		Tex t0 = textures.get("Sampler0");
		VkTextureView mainDepth = depth != null ? depth : (VkTextureView) net.minecraft.client.Minecraft.getInstance().getMainRenderTarget().getDepthTextureView();
		PackRenderer.Draw d = pr.resolve(vp.info, t0 == null ? null : t0.view, mainDepth, instancing);
		if (d == null || d == PackRenderer.SKIP) return null;
		java.util.function.Function<String, Object[]> vanilla = n -> {
			Tex t = textures.get(n);
			return t == null ? null : new Object[]{t.view, t.sampler};
		};
		boolean same = packBound == d.pipeline() && packEpoch == gfx.epoch && packPhase == pr.phase.ordinal() && enc.isOpen(d.colors(), d.depth());
		if (!same) pr.prepareTextures(d.pipeline(), vanilla, d.colors(), d.depth());
		VkCommandBuffer cmd = enc.ensureRendering(d.colors(), d.depth());
		boundPipeline = null;
		epoch = -1;
		if (packBound != d.pipeline() || packEpoch != gfx.epoch) {
			vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, d.pipeline().handle());
			packVertex = packIndex = null;
			descriptorsDirty = true;
		}
		boolean writeSets = descriptorsDirty || packBound != d.pipeline() || packEpoch != gfx.epoch || packPhase != pr.phase.ordinal();
		packBound = d.pipeline();
		packEpoch = gfx.epoch;
		packPhase = pr.phase.ordinal();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (writeSets) {
				if (!pr.writeDescriptors(cmd, d.pipeline(), vanilla, uniforms::get, d.colors(), stack)) {
					packBound = null;
					return null;
				}
				descriptorsDirty = false;
			}
			VkTextureView c0 = d.colors().length > 0 ? d.colors()[0] : d.depth();
			int w = c0.getWidth(0), h = c0.getHeight(0);
			VkRect2D.Buffer r = VkRect2D.calloc(1, stack);
			if (scissor) {
				int x0 = Math.clamp(sx, 0, w), y0 = Math.clamp(sy, 0, h), x1 = Math.clamp(sx + sw, x0, w), y1 = Math.clamp(sy + sh, y0, h);
				r.get(0).offset().set(x0, y0);
				r.get(0).extent().set(x1 - x0, y1 - y0);
			} else r.get(0).extent().set(w, h);
			vkCmdSetScissor(cmd, 0, r);
			scissorDirty = true;
			if (vertexBuffer != null && packVertex != vertexBuffer) {
				VkGpuBuffer v = (VkGpuBuffer) vertexBuffer;
				vkCmdBindVertexBuffers(cmd, 0, stack.longs(v.handle), stack.longs(v.base));
				packVertex = vertexBuffer;
			}
		}
		if (indexed && indexBuffer != null && (packIndex != indexBuffer || packIndexType != indexType)) {
			VkGpuBuffer i = (VkGpuBuffer) indexBuffer;
			vkCmdBindIndexBuffer(cmd, i.handle, i.base, indexType == VertexFormat.IndexType.INT ? VK_INDEX_TYPE_UINT32 : VK_INDEX_TYPE_UINT16);
			packIndex = indexBuffer;
			packIndexType = indexType;
		}
		enc.draws++;
		return cmd;
	}

	private @Nullable VkCommandBuffer prepare(boolean indexed) {
		if (closed) throw new IllegalStateException("Can't use a closed render pass");
		PackRenderer pr = PackRenderer.get();
		if (pr != null && pr.inLevel() && color.tex == ((VkTextureView) net.minecraft.client.Minecraft.getInstance().getMainRenderTarget().getColorTextureView()).tex) {
			return preparePack(pr, indexed);
		}
		VkPipelineObject p = pipeline;
		if (p == null || !p.isValid() || !color.exists) return null;
		for (GlslTranslator.Binding b : p.bindings) {
			if (b.kind() != GlslTranslator.Kind.SAMPLER) continue;
			Tex t = textures.get(b.name());
			VkTexture tex = t == null ? enc.device.fallback.tex : t.view.tex;
			if (tex != color.tex && (depth == null || tex != depth.tex)) tex.transition(VkTexture.State.SAMPLED);
		}
		begin();
		VkCommandBuffer cmd = gfx.cmd();
		if (epoch != gfx.epoch) {
			epoch = gfx.epoch;
			boundPipeline = null;
			boundVertex = boundIndex = null;
			descriptorsDirty = true;
			scissorDirty = scissor || scissorDirty;
		}
		if (boundPipeline != p) {
			vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipeline(color.tex.vkFormat, enc.openDepthFormat(), depth != null));
			boundPipeline = p;
			descriptorsDirty = true;
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (scissorDirty) {
				scissorDirty = false;
				int w = color.getWidth(0), h = color.getHeight(0);
				VkRect2D.Buffer r = VkRect2D.calloc(1, stack);
				if (scissor) {
					int x0 = Math.clamp(sx, 0, w), y0 = Math.clamp(sy, 0, h), x1 = Math.clamp(sx + sw, x0, w), y1 = Math.clamp(sy + sh, y0, h);
					r.get(0).offset().set(x0, y0);
					r.get(0).extent().set(x1 - x0, y1 - y0);
				} else {
					r.get(0).extent().set(w, h);
				}
				vkCmdSetScissor(cmd, 0, r);
			}
			if (descriptorsDirty) {
				descriptorsDirty = false;
				if (!writeDescriptors(cmd, p, stack)) return null;
			}
			if (vertexBuffer != null && boundVertex != vertexBuffer) {
				VkGpuBuffer v = (VkGpuBuffer) vertexBuffer;
				vkCmdBindVertexBuffers(cmd, 0, stack.longs(v.handle), stack.longs(v.base));
				boundVertex = vertexBuffer;
			}
		}
		if (indexed && (boundIndex != indexBuffer || boundIndexType != indexType)) {
			VkGpuBuffer i = (VkGpuBuffer) indexBuffer;
			vkCmdBindIndexBuffer(cmd, i.handle, i.base, indexType == VertexFormat.IndexType.INT ? VK_INDEX_TYPE_UINT32 : VK_INDEX_TYPE_UINT16);
			boundIndex = indexBuffer;
			boundIndexType = indexType;
		}
		enc.draws++;
		return cmd;
	}

	private boolean writeDescriptors(VkCommandBuffer cmd, VkPipelineObject p, MemoryStack stack) {
		int n = p.bindings.length;
		if (n == 0) return true;
		long set = gfx.ctx.pushDescriptors ? 0 : enc.device.allocateSet(p.setLayout);
		VkWriteDescriptorSet.Buffer w = VkWriteDescriptorSet.calloc(n, stack);
		for (int i = 0; i < n; i++) {
			GlslTranslator.Binding b = p.bindings[i];
			VkWriteDescriptorSet d = w.get(i).sType$Default().dstSet(set).dstBinding(b.index()).descriptorCount(1).descriptorType(VkPipelineObject.type(b.kind()));
			switch (b.kind()) {
				case SAMPLER -> {
					Tex t = textures.get(b.name());
					VkTextureView view = t == null ? enc.device.fallback : t.view;
					long sampler = t == null ? enc.device.fallbackSampler.handle : t.sampler.handle;
					VkDescriptorImageInfo.Buffer ii = VkDescriptorImageInfo.calloc(1, stack);
					ii.get(0).set(sampler, view.sampled, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
					d.pImageInfo(ii);
				}
				case UBO -> {
					GpuBufferSlice s = uniforms.get(b.name());
					if (s == null) {
						enc.device.missing(p, b.name());
						return false;
					}
					VkGpuBuffer g = (VkGpuBuffer) s.buffer();
					VkDescriptorBufferInfo.Buffer bi = VkDescriptorBufferInfo.calloc(1, stack);
					bi.get(0).set(g.handle, g.base + s.offset(), s.length());
					d.pBufferInfo(bi);
				}
				case TEXEL -> {
					GpuBufferSlice s = uniforms.get(b.name());
					if (s == null) {
						enc.device.missing(p, b.name());
						return false;
					}
					int format = VK_FORMAT_R8_SINT;
					for (RenderPipeline.UniformDescription u : p.info.getUniforms()) {
						if (u.name().equals(b.name()) && u.textureFormat() != null) format = VkTexture.format(u.textureFormat());
					}
					d.pTexelBufferView(stack.longs(((VkGpuBuffer) s.buffer()).texelView(format)));
				}
			}
		}
		if (set == 0) {
			vkCmdPushDescriptorSetKHR(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.layout, 0, w);
		} else {
			vkUpdateDescriptorSets(gfx.ctx.device, w, null);
			vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.layout, 0, stack.longs(set), null);
		}
		return true;
	}

	@Override
	public void drawIndexed(int baseVertex, int firstIndex, int count, int instances) {
		if (recording != null) {
			record(0, baseVertex, firstIndex, count, instances);
			if (InstanceBatcher.drawCount() > 0) recordInstances();
			if (!mainTarget()) return;
		}
		VkCommandBuffer cmd = prepare(true);
		if (cmd != null) vkCmdDrawIndexed(cmd, count, Math.max(1, instances), firstIndex, baseVertex, 0);
		if (InstanceBatcher.drawCount() > 0)
			drawInstances(InstanceBatcher.drawAddresses(), InstanceBatcher.drawCount(), InstanceBatcher.drawIndices(), InstanceBatcher.drawIndexType());
	}

	private boolean instancing;

	private void drawInstances(long[] addresses, int count, GpuBuffer indices, VertexFormat.IndexType indicesType) {
		PackRenderer pr = PackRenderer.get();
		if (pr != null && pr.inLevel() && color.tex == ((VkTextureView) net.minecraft.client.Minecraft.getInstance().getMainRenderTarget().getColorTextureView()).tex) {
			GpuBuffer ib = indexBuffer;
			VertexFormat.IndexType type = indexType;
			indexBuffer = indices;
			indexType = indicesType;
			instancing = true;
			try {
				VkCommandBuffer cmd = preparePack(pr, true);
				if (cmd != null && packBound != null) {
					try (MemoryStack stack = MemoryStack.stackPush()) {
						vkCmdPushConstants(cmd, packBound.layout, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, stack.longs(addresses));
					}
					vkCmdDrawIndexed(cmd, count * InstanceBatcher.INDICES_PER_CUBE, 1, 0, 0, 0);
				}
			} finally {
				instancing = false;
				indexBuffer = ib;
				indexType = type;
			}
			return;
		}
		VkPipelineObject p = pipeline;
		GpuBuffer ib = indexBuffer;
		VertexFormat.IndexType type = indexType;
		pipeline = enc.device.instancedPipeline(p.info);
		indexBuffer = indices;
		indexType = indicesType;
		VkCommandBuffer cmd = prepare(true);
		if (cmd != null) {
			vkCmdPushConstants(cmd, pipeline.layout, VK_SHADER_STAGE_VERTEX_BIT, 0, addresses);
			vkCmdDrawIndexed(cmd, count * InstanceBatcher.INDICES_PER_CUBE, 1, 0, 0, 0);
		}
		pipeline = p;
		indexBuffer = ib;
		indexType = type;
	}

	@Override
	public <T> void drawMultipleIndexed(Collection<Draw<T>> draws, @Nullable GpuBuffer sharedIndex, VertexFormat.@Nullable IndexType sharedType,
			Collection<String> dynamicUniforms, T context) {
		VertexFormat.IndexType fallbackType = sharedType == null ? VertexFormat.IndexType.SHORT : sharedType;
		for (Draw<T> d : draws) {
			setIndexBuffer(d.indexBuffer() == null ? sharedIndex : d.indexBuffer(), d.indexType() == null ? fallbackType : d.indexType());
			setVertexBuffer(d.slot(), d.vertexBuffer());
			BiConsumer<T, UniformUploader> up = d.uniformUploaderConsumer();
			if (up != null) up.accept(context, this::setUniform);
			if (recording != null) {
				record(0, 0, d.firstIndex(), d.indexCount(), 1);
				if (!mainTarget()) continue;
			}
			VkCommandBuffer cmd = prepare(true);
			if (cmd != null) vkCmdDrawIndexed(cmd, d.indexCount(), 1, d.firstIndex(), 0, 0);
		}
	}

	@Override
	public void draw(int first, int count) {
		if (recording != null) {
			record(1, 0, first, count, 1);
			if (!mainTarget()) return;
		}
		VkCommandBuffer cmd = prepare(false);
		if (cmd != null) vkCmdDraw(cmd, count, 1, first, 0);
	}

	@Override
	public void close() {
		if (closed) return;
		if (color.exists && (clearColor.isPresent() || clearDepth.isPresent())) begin();
		closed = true;
		enc.passClosed();
		if (scissorUsed) gfx.endRendering.run();
	}
}
