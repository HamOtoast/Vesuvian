package dev.vesuvian.backend;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.textures.*;
import dev.vesuvian.shaderpack.SpirvCache;
import dev.vesuvian.vk.Gfx;
import dev.vesuvian.vk.VkContext;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Supplier;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.VK10.*;

public final class VkGpuDevice implements GpuDevice {
	private static final Logger LOG = LoggerFactory.getLogger("Vesuvian/Backend");
	public final Gfx gfx;
	public final VkEncoder encoder;
	public final SpirvCache spirv;
	private final ShaderSource shaders;
	private final IdentityHashMap<RenderPipeline, VkPipelineObject> pipelines = new IdentityHashMap<>();
	private final IdentityHashMap<RenderPipeline, VkPipelineObject> instancedPipelines = new IdentityHashMap<>(), farPipelines = new IdentityHashMap<>();
	private final Map<String, String> sources = new HashMap<>();
	private boolean closed;
	private final Set<String> warned = new HashSet<>();
	final VkTextureView fallback;
	final VkSampler fallbackSampler;
	@SuppressWarnings("unchecked")
	private final ArrayList<Long>[] pools = new ArrayList[Gfx.FRAMES];
	private final int[] poolIndex = new int[Gfx.FRAMES];

	public VkGpuDevice(Gfx gfx, Path cacheDir, ShaderSource shaders) {
		this.gfx = gfx;
		this.shaders = shaders;
		this.spirv = new SpirvCache(cacheDir.resolve("spirv"));
		this.encoder = new VkEncoder(this);
		for (int i = 0; i < pools.length; i++) pools[i] = new ArrayList<>();
		VkTexture white = new VkTexture(gfx, GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, "Vesuvian fallback", TextureFormat.RGBA8, 1, 1, 1, 1);
		ByteBuffer px = MemoryUtil.memAlloc(4).putInt(0, -1);
		encoder.writeToTexture(white, px, com.mojang.blaze3d.platform.NativeImage.Format.RGBA, 0, 0, 0, 0, 1, 1);
		MemoryUtil.memFree(px);
		fallback = new VkTextureView(white, 0, 1);
		fallbackSampler = new VkSampler(gfx, AddressMode.REPEAT, AddressMode.REPEAT, FilterMode.NEAREST, FilterMode.NEAREST, 1, OptionalDouble.empty());
	}

	@Override
	public CommandEncoder createCommandEncoder() {
		return encoder;
	}

	@Override
	public GpuSampler createSampler(AddressMode u, AddressMode v, FilterMode min, FilterMode mag, int anisotropy, OptionalDouble maxLod) {
		return new VkSampler(gfx, u, v, min, mag, anisotropy, maxLod);
	}

	@Override
	public GpuTexture createTexture(@Nullable Supplier<String> label, int usage, TextureFormat format, int w, int h, int layers, int mips) {
		return createTexture(label == null ? null : label.get(), usage, format, w, h, layers, mips);
	}

	@Override
	public GpuTexture createTexture(@Nullable String label, int usage, TextureFormat format, int w, int h, int layers, int mips) {
		if (mips < 1 || layers < 1) throw new IllegalArgumentException("mipLevels and depthOrLayers must be at least 1");
		return new VkTexture(gfx, usage, label == null ? "texture" : label, format, w, h, layers, mips);
	}

	@Override
	public GpuTextureView createTextureView(GpuTexture t) {
		return createTextureView(t, 0, t.getMipLevels());
	}

	@Override
	public GpuTextureView createTextureView(GpuTexture t, int baseMip, int mips) {
		if (t.isClosed()) throw new IllegalArgumentException("Can't create texture view with closed texture");
		return new VkTextureView((VkTexture) t, baseMip, mips);
	}

	@Override
	public GpuBuffer createBuffer(@Nullable Supplier<String> label, int usage, long size) {
		if (size <= 0) throw new IllegalArgumentException("Buffer size must be greater than zero");
		return new VkGpuBuffer(gfx, label == null ? null : label.get(), usage, size);
	}

	@Override
	public GpuBuffer createBuffer(@Nullable Supplier<String> label, int usage, ByteBuffer data) {
		VkGpuBuffer b = (VkGpuBuffer) createBuffer(label, usage, data.remaining());
		if (b.mapped() != 0) MemoryUtil.memCopy(MemoryUtil.memAddress(data), b.mapped(), data.remaining());
		else encoder.upload(b, 0, MemoryUtil.memAddress(data), data.remaining());
		return b;
	}

	public GpuBuffer transientBuffer(int usage, ByteBuffer data) {
		int size = data.remaining();
		if (size > gfx.staging.maxAllocation()) return createBuffer(null, usage, data);
		long o = gfx.staging.allocate(size, 16);
		MemoryUtil.memCopy(MemoryUtil.memAddress(data), gfx.staging.pointer(o), size);
		return new VkGpuBuffer(gfx, usage, size, gfx.staging.handle(), o);
	}

	VkPipelineObject instancedPipeline(RenderPipeline p) {
		VkPipelineObject o = instancedPipelines.get(p);
		if (o == null) instancedPipelines.put(p, o = compile(p, shaders, true));
		return o;
	}

	public boolean farPlane;

	VkPipelineObject pipeline(RenderPipeline p) {
		if (farPlane) {
			VkPipelineObject f = farPipelines.get(p);
			if (f == null) farPipelines.put(p, f = compile(p, shaders, false, true));
			return f;
		}
		VkPipelineObject o = pipelines.get(p);
		if (o == null) pipelines.put(p, o = compile(p, shaders, false));
		return o;
	}

	@Override
	public CompiledRenderPipeline precompilePipeline(RenderPipeline p, @Nullable ShaderSource source) {
		VkPipelineObject o = pipelines.get(p);
		if (o == null) pipelines.put(p, o = compile(p, source == null ? shaders : source, false));
		return o;
	}

	private VkPipelineObject compile(RenderPipeline p, ShaderSource source, boolean instanced) {
		return compile(p, source, instanced, false);
	}

	private VkPipelineObject compile(RenderPipeline p, ShaderSource source, boolean instanced, boolean farPlane) {
		String vs = source(source, p.getVertexShader(), ShaderType.VERTEX), fs = source(source, p.getFragmentShader(), ShaderType.FRAGMENT);
		if (vs == null || fs == null) {
			LOG.error("Couldn't find shader source for pipeline {}", p.getLocation());
			return new VkPipelineObject(p);
		}
		ByteBuffer v = null, f = null;
		String name = p.getLocation().toString();
		try {
			GlslTranslator t = new GlslTranslator(spirv);
			String vt = t.vertex(GlslPreprocessor.injectDefines(vs, p.getShaderDefines()), p.getVertexFormat(), name + ".vsh", instanced, farPlane);
			String ft = t.fragment(GlslPreprocessor.injectDefines(fs, p.getShaderDefines()), name + ".fsh");
			v = spirv.compile(vt, true, name + ".vsh");
			f = spirv.compile(ft, false, name + ".fsh");
			return new VkPipelineObject(gfx, p, List.copyOf(t.bindings.values()), v, f, instanced);
		} catch (SpirvCache.CompileException e) {
			LOG.error("Couldn't compile pipeline {}: {}", name, e.getMessage());
			return new VkPipelineObject(p);
		} finally {
			if (v != null) MemoryUtil.memFree(v);
			if (f != null) MemoryUtil.memFree(f);
		}
	}

	private String source(ShaderSource source, Identifier id, ShaderType type) {
		String key = type + ":" + id;
		String s = sources.get(key);
		if (s == null) {
			s = source.get(id, type);
			if (s != null) sources.put(key, s);
		}
		return s;
	}

	void missing(VkPipelineObject p, String uniform) {
		if (warned.add(p.info.getLocation() + uniform)) LOG.error("Pipeline {} drawn without uniform {}", p.info.getLocation(), uniform);
	}

	long allocateSet(long layout) {
		int slot = gfx.frameSlot();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var lp = stack.mallocLong(1);
			while (true) {
				if (poolIndex[slot] == pools[slot].size()) {
					VkDescriptorPoolSize.Buffer s = VkDescriptorPoolSize.calloc(3, stack);
					s.get(0).set(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 8192);
					s.get(1).set(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 6144);
					s.get(2).set(VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER, 256);
					check(vkCreateDescriptorPool(gfx.ctx.device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(2048).pPoolSizes(s), null, lp), "vkCreateDescriptorPool");
					pools[slot].add(lp.get(0));
				}
				int r = vkAllocateDescriptorSets(gfx.ctx.device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
						.descriptorPool(pools[slot].get(poolIndex[slot])).pSetLayouts(stack.longs(layout)), lp);
				if (r == VK_SUCCESS) return lp.get(0);
				poolIndex[slot]++;
			}
		}
	}

	void frameEnded() {
		int slot = gfx.frameSlot();
		for (long p : pools[slot]) vkResetDescriptorPool(gfx.ctx.device, p, 0);
		poolIndex[slot] = 0;
	}

	@Override
	public void clearPipelineCache() {
		pipelines.values().forEach(VkPipelineObject::destroy);
		pipelines.clear();
		sources.clear();
		instancedPipelines.values().forEach(VkPipelineObject::destroy);
		instancedPipelines.clear();
		farPipelines.values().forEach(VkPipelineObject::destroy);
		farPipelines.clear();
	}

	@Override
	public String getImplementationInformation() {
		return getRenderer() + " " + getVersion();
	}

	@Override
	public List<String> getLastDebugMessages() {
		return List.of();
	}

	@Override
	public boolean isDebuggingEnabled() {
		return gfx.ctx.validationActive;
	}

	@Override
	public String getVendor() {
		return switch (gfx.ctx.vendorId) {
			case 0x1002 -> "AMD";
			case 0x10DE -> "NVIDIA";
			case 0x8086 -> "Intel";
			default -> String.format("0x%04X", gfx.ctx.vendorId);
		};
	}

	@Override
	public String getBackendName() {
		return "Vulkan (Vesuvian)";
	}

	@Override
	public String getVersion() {
		int v = gfx.ctx.apiVersion;
		return "Vulkan " + VK_VERSION_MAJOR(v) + "." + VK_VERSION_MINOR(v) + "." + VK_VERSION_PATCH(v);
	}

	@Override
	public String getRenderer() {
		return gfx.ctx.deviceName;
	}

	@Override
	public int getMaxTextureSize() {
		return gfx.ctx.maxTextureSize;
	}

	@Override
	public int getUniformOffsetAlignment() {
		return gfx.ctx.uniformAlignment;
	}

	@Override
	public List<String> getEnabledExtensions() {
		VkContext c = gfx.ctx;
		List<String> out = new ArrayList<>();
		if (c.pushDescriptors) out.add("VK_KHR_push_descriptor");
		if (c.meshShaders) out.add("VK_EXT_mesh_shader");
		if (c.memoryBudget) out.add("VK_EXT_memory_budget");
		return out;
	}

	@Override
	public int getMaxSupportedAnisotropy() {
		return gfx.ctx.anisotropy ? (int) gfx.ctx.maxAnisotropy : 1;
	}

	@Override
	public void close() {
		if (closed) return;
		closed = true;
		clearPipelineCache();
		fallback.close();
		fallback.tex.close();
		fallbackSampler.close();
		gfx.drain();
		for (ArrayList<Long> l : pools) for (long p : l) vkDestroyDescriptorPool(gfx.ctx.device, p, null);
		spirv.destroy();
	}
}
