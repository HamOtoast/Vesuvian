package dev.vesuvian.backend;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.vesuvian.vk.Gfx;
import dev.vesuvian.vk.VkDebug;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.util.List;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.KHRPushDescriptor.VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR;
import static org.lwjgl.vulkan.VK10.*;

public final class PackPipeline extends VkPipelineObject {
	public static final class Spec {
		public String label = "pack";
		public List<GlslTranslator.Binding> bindings = List.of();
		public int pushConstants;
		public @Nullable VertexFormat format;
		public int topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
		public int[] colorFormats = new int[0];
		public int[] writeMasks;
		public int[][] blends;
		public int depthFormat;
		public boolean depthTest, depthWrite;
		public int depthCompare = VK_COMPARE_OP_LESS_OR_EQUAL;
		public int cullMode = VK_CULL_MODE_NONE;
		public float biasConstant, biasSlope;
		public int alphaFunc;
		public float alphaRef;
		public boolean wireframe;
	}

	private final long vs, fs, pipeline;
	public final Spec spec;

	private PackPipeline(Gfx gfx, @Nullable RenderPipeline info, Spec spec, ByteBuffer vertex, ByteBuffer fragment, long setLayout, long layout) {
		super(gfx, info, spec.bindings.toArray(new GlslTranslator.Binding[0]), setLayout, layout);
		this.spec = spec;
		this.vs = VkPipelineObject.module(gfx, vertex);
		this.fs = VkPipelineObject.module(gfx, fragment);
		this.pipeline = create(gfx, spec, layout);
	}

	public static PackPipeline make(Gfx gfx, @Nullable RenderPipeline info, Spec spec, ByteBuffer vertex, ByteBuffer fragment) {
		long sl = setLayout(gfx, spec);
		return new PackPipeline(gfx, info, spec, vertex, fragment, sl, pipelineLayout(gfx, sl, spec.pushConstants));
	}

	private static long setLayout(Gfx gfx, Spec spec) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorSetLayoutBinding.Buffer bs = VkDescriptorSetLayoutBinding.calloc(spec.bindings.size(), stack);
			for (int i = 0; i < spec.bindings.size(); i++) {
				GlslTranslator.Binding b = spec.bindings.get(i);
				bs.get(i).binding(b.index()).descriptorCount(1).descriptorType(type(b.kind())).stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT);
			}
			VkDescriptorSetLayoutCreateInfo sl = VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bs);
			if (gfx.ctx.pushDescriptors) sl.flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR);
			var lp = stack.mallocLong(1);
			check(vkCreateDescriptorSetLayout(gfx.ctx.device, sl, null, lp), "vkCreateDescriptorSetLayout");
			return lp.get(0);
		}
	}

	private static long pipelineLayout(Gfx gfx, long setLayout, int push) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPipelineLayoutCreateInfo pl = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(stack.longs(setLayout));
			if (push > 0) {
				VkPushConstantRange.Buffer r = VkPushConstantRange.calloc(1, stack);
				r.get(0).stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT).size(push);
				pl.pPushConstantRanges(r);
			}
			var lp = stack.mallocLong(1);
			check(vkCreatePipelineLayout(gfx.ctx.device, pl, null, lp), "vkCreatePipelineLayout");
			return lp.get(0);
		}
	}

	private long create(Gfx gfx, Spec s, long layout) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			ByteBuffer spec = stack.malloc(8);
			spec.putInt(0, s.alphaFunc).putFloat(4, s.alphaRef);
			VkSpecializationMapEntry.Buffer entries = VkSpecializationMapEntry.calloc(2, stack);
			entries.get(0).set(0, 0, 4);
			entries.get(1).set(1, 4, 4);
			VkSpecializationInfo si = VkSpecializationInfo.calloc(stack).pMapEntries(entries).pData(spec);
			VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
			stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vs).pName(stack.UTF8("main")).pSpecializationInfo(si);
			stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fs).pName(stack.UTF8("main")).pSpecializationInfo(si);
			VkPipelineVertexInputStateCreateInfo vi = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default();
			if (s.format != null && !s.format.getElements().isEmpty()) {
				List<VertexFormatElement> elements = s.format.getElements();
				VertexRepack repack = VertexRepack.of(s.format);
				VkVertexInputBindingDescription.Buffer vb = VkVertexInputBindingDescription.calloc(1, stack);
				vb.get(0).binding(0).stride(repack.stride).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
				VkVertexInputAttributeDescription.Buffer va = VkVertexInputAttributeDescription.calloc(elements.size(), stack);
				for (int i = 0; i < elements.size(); i++) va.get(i).set(i, 0, attribute(elements.get(i)), repack.offsets[i]);
				vi.pVertexBindingDescriptions(vb).pVertexAttributeDescriptions(va);
			}
			VkPipelineInputAssemblyStateCreateInfo ia = VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default().topology(s.topology);
			VkPipelineViewportStateCreateInfo vp = VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1);
			boolean bias = s.biasConstant != 0 || s.biasSlope != 0;
			VkPipelineRasterizationStateCreateInfo rs = VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
					.polygonMode(s.wireframe ? VK_POLYGON_MODE_LINE : VK_POLYGON_MODE_FILL).cullMode(s.cullMode).frontFace(VK_FRONT_FACE_CLOCKWISE).lineWidth(1)
					.depthBiasEnable(bias).depthBiasConstantFactor(s.biasConstant).depthBiasSlopeFactor(s.biasSlope);
			VkPipelineMultisampleStateCreateInfo ms = VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default().rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
			boolean depthTest = s.depthFormat != 0 && s.depthTest;
			VkPipelineDepthStencilStateCreateInfo ds = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
					.depthTestEnable(depthTest).depthWriteEnable(s.depthFormat != 0 && s.depthWrite).depthCompareOp(depthTest ? s.depthCompare : VK_COMPARE_OP_ALWAYS);
			int n = s.colorFormats.length;
			VkPipelineColorBlendAttachmentState.Buffer ba = VkPipelineColorBlendAttachmentState.calloc(Math.max(1, n), stack);
			for (int i = 0; i < n; i++) {
				ba.get(i).colorWriteMask(s.writeMasks == null ? 0xF : s.writeMasks[i]);
				int[] b = s.blends == null ? null : s.blends[i];
				if (b != null && !integerFormat(s.colorFormats[i])) {
					ba.get(i).blendEnable(true).colorBlendOp(VK_BLEND_OP_ADD).alphaBlendOp(VK_BLEND_OP_ADD)
							.srcColorBlendFactor(b[0]).dstColorBlendFactor(b[1]).srcAlphaBlendFactor(b[2]).dstAlphaBlendFactor(b[3]);
				}
			}
			VkPipelineColorBlendStateCreateInfo cb = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default();
			if (n > 0) cb.pAttachments(ba);
			VkPipelineDynamicStateCreateInfo dy = VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
					.pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
			VkPipelineRenderingCreateInfo rc = VkPipelineRenderingCreateInfo.calloc(stack).sType$Default().colorAttachmentCount(n).depthAttachmentFormat(s.depthFormat);
			if (n > 0) rc.pColorAttachmentFormats(stack.ints(s.colorFormats));
			VkGraphicsPipelineCreateInfo.Buffer ci = VkGraphicsPipelineCreateInfo.calloc(1, stack);
			ci.get(0).sType$Default().pNext(rc.address()).pStages(stages).pVertexInputState(vi).pInputAssemblyState(ia).pViewportState(vp)
					.pRasterizationState(rs).pMultisampleState(ms).pDepthStencilState(ds).pColorBlendState(cb).pDynamicState(dy).layout(layout);
			var lp = stack.mallocLong(1);
			check(vkCreateGraphicsPipelines(gfx.ctx.device, gfx.pipelineCache.handle, ci, null, lp), "pack pipeline " + s.label);
			VkDebug.name(gfx.ctx.device, VK_OBJECT_TYPE_PIPELINE, lp.get(0), s.label);
			return lp.get(0);
		}
	}

	static boolean integerFormat(int f) {
		return switch (f) {
			case VK_FORMAT_R8_UINT, VK_FORMAT_R8G8_UINT, VK_FORMAT_R8G8B8A8_UINT, VK_FORMAT_R8_SINT, VK_FORMAT_R8G8_SINT, VK_FORMAT_R8G8B8A8_SINT,
					VK_FORMAT_R16_UINT, VK_FORMAT_R16G16_UINT, VK_FORMAT_R16G16B16A16_UINT, VK_FORMAT_R16_SINT, VK_FORMAT_R16G16_SINT,
					VK_FORMAT_R16G16B16A16_SINT, VK_FORMAT_R32_UINT, VK_FORMAT_R32G32_UINT, VK_FORMAT_R32G32B32A32_UINT, VK_FORMAT_R32_SINT,
					VK_FORMAT_R32G32_SINT, VK_FORMAT_R32G32B32A32_SINT -> true;
			default -> false;
		};
	}

	private static int attribute(VertexFormatElement e) {
		boolean integer = e.usage() == VertexFormatElement.Usage.UV && e.type() != VertexFormatElement.Type.FLOAT;
		return switch (e.type()) {
			case FLOAT -> switch (e.count()) {
				case 1 -> VK_FORMAT_R32_SFLOAT;
				case 2 -> VK_FORMAT_R32G32_SFLOAT;
				case 3 -> VK_FORMAT_R32G32B32_SFLOAT;
				default -> VK_FORMAT_R32G32B32A32_SFLOAT;
			};
			case UBYTE -> VK_FORMAT_R8G8B8A8_UNORM;
			case BYTE -> VK_FORMAT_R8G8B8A8_SNORM;
			case SHORT -> integer ? VK_FORMAT_R16G16_SINT : VK_FORMAT_R16G16_SNORM;
			case USHORT -> integer ? VK_FORMAT_R16G16_UINT : VK_FORMAT_R16G16_UNORM;
			case INT -> VK_FORMAT_R32_SINT;
			case UINT -> VK_FORMAT_R32_UINT;
		};
	}

	@Override
	long pipeline(int colorFormat, int depthFormat, boolean useDepth) {
		return pipeline;
	}

	public long handle() {
		return pipeline;
	}

	@Override
	void destroy() {
		Gfx g = gfx;
		long p = pipeline, l = layout, sl = setLayout, v = vs, f = fs;
		g.defer(() -> {
			VkDevice d = g.ctx.device;
			vkDestroyPipeline(d, p, null);
			vkDestroyPipelineLayout(d, l, null);
			vkDestroyDescriptorSetLayout(d, sl, null);
			vkDestroyShaderModule(d, v, null);
			vkDestroyShaderModule(d, f, null);
		});
	}
}
