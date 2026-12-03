package dev.vesuvian.backend;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.*;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.vesuvian.vk.Gfx;
import dev.vesuvian.vk.VkDebug;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.util.List;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.KHRPushDescriptor.VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR;
import static org.lwjgl.vulkan.VK10.*;

public class VkPipelineObject implements CompiledRenderPipeline {
	final Gfx gfx;
	final RenderPipeline info;
	final GlslTranslator.Binding[] bindings;
	final long setLayout, layout;
	private final long vertexModule, fragmentModule;
	private final Long2LongOpenHashMap variants = new Long2LongOpenHashMap();
	private final boolean valid, instanced;

	Object pack;

	VkPipelineObject(Gfx gfx, RenderPipeline info, GlslTranslator.Binding[] bindings, long setLayout, long layout) {
		this.gfx = gfx;
		this.info = info;
		this.bindings = bindings;
		this.setLayout = setLayout;
		this.layout = layout;
		this.vertexModule = this.fragmentModule = 0;
		this.valid = true;
		this.instanced = false;
	}

	VkPipelineObject(RenderPipeline info) {
		this.gfx = null;
		this.info = info;
		this.bindings = new GlslTranslator.Binding[0];
		this.setLayout = this.layout = this.vertexModule = this.fragmentModule = 0;
		this.valid = this.instanced = false;
	}

	VkPipelineObject(Gfx gfx, RenderPipeline info, List<GlslTranslator.Binding> list, ByteBuffer vertex, ByteBuffer fragment, boolean instanced) {
		this.gfx = gfx;
		this.info = info;
		this.bindings = list.toArray(new GlslTranslator.Binding[0]);
		this.valid = true;
		this.instanced = instanced;
		VkDevice dev = gfx.ctx.device;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var lp = stack.mallocLong(1);
			VkDescriptorSetLayoutBinding.Buffer bs = VkDescriptorSetLayoutBinding.calloc(bindings.length, stack);
			for (int i = 0; i < bindings.length; i++) {
				bs.get(i).binding(bindings[i].index()).descriptorCount(1).descriptorType(type(bindings[i].kind()))
						.stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT);
			}
			VkDescriptorSetLayoutCreateInfo sl = VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bs);
			if (gfx.ctx.pushDescriptors) sl.flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR);
			check(vkCreateDescriptorSetLayout(dev, sl, null, lp), "vkCreateDescriptorSetLayout");
			setLayout = lp.get(0);
			VkPipelineLayoutCreateInfo pl = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(stack.longs(setLayout));
			if (instanced) {
				VkPushConstantRange.Buffer r = VkPushConstantRange.calloc(1, stack);
				r.get(0).stageFlags(VK_SHADER_STAGE_VERTEX_BIT).size(32);
				pl.pPushConstantRanges(r);
			}
			check(vkCreatePipelineLayout(dev, pl, null, lp), "vkCreatePipelineLayout");
			layout = lp.get(0);
			vertexModule = module(gfx, vertex);
			fragmentModule = module(gfx, fragment);
		}
	}

	static int type(GlslTranslator.Kind k) {
		return switch (k) {
			case UBO -> VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
			case SAMPLER -> VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
			case TEXEL -> VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER;
		};
	}

	public static long module(Gfx gfx, ByteBuffer spirv) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var lp = stack.mallocLong(1);
			check(vkCreateShaderModule(gfx.ctx.device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv), null, lp), "vkCreateShaderModule");
			return lp.get(0);
		}
	}

	@Override
	public boolean isValid() {
		return valid;
	}

	long pipeline(int colorFormat, int depthFormat, boolean useDepth) {
		long key = (long) colorFormat << 33 | (long) depthFormat << 1 | (useDepth ? 1 : 0);
		long p = variants.get(key);
		if (p == 0) variants.put(key, p = create(colorFormat, depthFormat, useDepth));
		return p;
	}

	private long create(int colorFormat, int depthFormat, boolean useDepth) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
			stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vertexModule).pName(stack.UTF8("main"));
			stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragmentModule).pName(stack.UTF8("main"));

			VertexFormat format = info.getVertexFormat();
			List<VertexFormatElement> elements = format.getElements();
			VkPipelineVertexInputStateCreateInfo vi = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default();
			if (!instanced && !elements.isEmpty()) {
				VkVertexInputBindingDescription.Buffer vb = VkVertexInputBindingDescription.calloc(1, stack);
				VertexRepack layout = VertexRepack.of(format);
				vb.get(0).binding(0).stride(layout.stride).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
				VkVertexInputAttributeDescription.Buffer va = VkVertexInputAttributeDescription.calloc(elements.size(), stack);
				for (int i = 0; i < elements.size(); i++) va.get(i).set(i, 0, attribute(elements.get(i)), layout.offsets[i]);
				vi.pVertexBindingDescriptions(vb).pVertexAttributeDescriptions(va);
			}
			VkPipelineInputAssemblyStateCreateInfo ia = VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default().topology(switch (info.getVertexFormatMode()) {
				case LINES, TRIANGLES, QUADS -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
				case DEBUG_LINES -> VK_PRIMITIVE_TOPOLOGY_LINE_LIST;
				case DEBUG_LINE_STRIP -> VK_PRIMITIVE_TOPOLOGY_LINE_STRIP;
				case POINTS -> VK_PRIMITIVE_TOPOLOGY_POINT_LIST;
				case TRIANGLE_STRIP -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP;
				case TRIANGLE_FAN -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_FAN;
			});
			VkPipelineViewportStateCreateInfo vp = VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1);
			boolean bias = info.getDepthBiasConstant() != 0 || info.getDepthBiasScaleFactor() != 0;
			VkPipelineRasterizationStateCreateInfo rs = VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
					.polygonMode(info.getPolygonMode() == PolygonMode.WIREFRAME ? VK_POLYGON_MODE_LINE : VK_POLYGON_MODE_FILL)
					.cullMode(info.isCull() ? VK_CULL_MODE_BACK_BIT : VK_CULL_MODE_NONE).frontFace(VK_FRONT_FACE_CLOCKWISE).lineWidth(1)
					.depthBiasEnable(bias).depthBiasConstantFactor(info.getDepthBiasConstant()).depthBiasSlopeFactor(info.getDepthBiasScaleFactor());
			VkPipelineMultisampleStateCreateInfo ms = VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default().rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
			DepthTestFunction df = info.getDepthTestFunction();
			boolean depthTest = df != DepthTestFunction.NO_DEPTH_TEST && depthFormat != 0 && useDepth;
			VkPipelineDepthStencilStateCreateInfo ds = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
					.depthTestEnable(depthTest).depthWriteEnable(depthTest && info.isWriteDepth()).depthCompareOp(switch (df) {
						case NO_DEPTH_TEST -> VK_COMPARE_OP_ALWAYS;
						case EQUAL_DEPTH_TEST -> VK_COMPARE_OP_EQUAL;
						case LEQUAL_DEPTH_TEST -> VK_COMPARE_OP_LESS_OR_EQUAL;
						case LESS_DEPTH_TEST -> VK_COMPARE_OP_LESS;
						case GREATER_DEPTH_TEST -> VK_COMPARE_OP_GREATER;
					});
			VkPipelineColorBlendAttachmentState.Buffer ba = VkPipelineColorBlendAttachmentState.calloc(1, stack);
			int mask = 0;
			if (info.isWriteColor()) mask |= VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT;
			if (info.isWriteAlpha()) mask |= VK_COLOR_COMPONENT_A_BIT;
			ba.get(0).colorWriteMask(mask);
			if (info.getBlendFunction().isPresent()) {
				BlendFunction b = info.getBlendFunction().get();
				ba.get(0).blendEnable(true).colorBlendOp(VK_BLEND_OP_ADD).alphaBlendOp(VK_BLEND_OP_ADD)
						.srcColorBlendFactor(factor(b.sourceColor())).dstColorBlendFactor(factor(b.destColor()))
						.srcAlphaBlendFactor(factor(b.sourceAlpha())).dstAlphaBlendFactor(factor(b.destAlpha()));
			}
			VkPipelineColorBlendStateCreateInfo cb = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default().pAttachments(ba);
			if (info.getColorLogic() == LogicOp.OR_REVERSE && gfx.ctx.logicOp) cb.logicOpEnable(true).logicOp(VK_LOGIC_OP_OR_REVERSE);
			VkPipelineDynamicStateCreateInfo dy = VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
					.pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
			VkPipelineRenderingCreateInfo rc = VkPipelineRenderingCreateInfo.calloc(stack).sType$Default()
					.colorAttachmentCount(1).pColorAttachmentFormats(stack.ints(colorFormat)).depthAttachmentFormat(depthFormat);
			VkGraphicsPipelineCreateInfo.Buffer ci = VkGraphicsPipelineCreateInfo.calloc(1, stack);
			ci.get(0).sType$Default().pNext(rc.address()).pStages(stages).pVertexInputState(vi).pInputAssemblyState(ia).pViewportState(vp)
					.pRasterizationState(rs).pMultisampleState(ms).pDepthStencilState(ds).pColorBlendState(cb).pDynamicState(dy).layout(layout);
			var lp = stack.mallocLong(1);
			check(vkCreateGraphicsPipelines(gfx.ctx.device, gfx.pipelineCache.handle, ci, null, lp), "pipeline " + info.getLocation());
			VkDebug.name(gfx.ctx.device, VK_OBJECT_TYPE_PIPELINE, lp.get(0), info.getLocation().toString());
			return lp.get(0);
		}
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

	private static int factor(SourceFactor f) {
		return switch (f) {
			case CONSTANT_ALPHA -> VK_BLEND_FACTOR_CONSTANT_ALPHA;
			case CONSTANT_COLOR -> VK_BLEND_FACTOR_CONSTANT_COLOR;
			case DST_ALPHA -> VK_BLEND_FACTOR_DST_ALPHA;
			case DST_COLOR -> VK_BLEND_FACTOR_DST_COLOR;
			case ONE -> VK_BLEND_FACTOR_ONE;
			case ONE_MINUS_CONSTANT_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_ALPHA;
			case ONE_MINUS_CONSTANT_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_COLOR;
			case ONE_MINUS_DST_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
			case ONE_MINUS_DST_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR;
			case ONE_MINUS_SRC_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
			case ONE_MINUS_SRC_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
			case SRC_ALPHA -> VK_BLEND_FACTOR_SRC_ALPHA;
			case SRC_ALPHA_SATURATE -> VK_BLEND_FACTOR_SRC_ALPHA_SATURATE;
			case SRC_COLOR -> VK_BLEND_FACTOR_SRC_COLOR;
			case ZERO -> VK_BLEND_FACTOR_ZERO;
		};
	}

	private static int factor(DestFactor f) {
		return factor(SourceFactor.valueOf(f.name()));
	}

	void destroy() {
		if (!valid) return;
		gfx.defer(() -> {
			VkDevice dev = gfx.ctx.device;
			for (long p : variants.values()) vkDestroyPipeline(dev, p, null);
			vkDestroyShaderModule(dev, vertexModule, null);
			vkDestroyShaderModule(dev, fragmentModule, null);
			vkDestroyPipelineLayout(dev, layout, null);
			vkDestroyDescriptorSetLayout(dev, setLayout, null);
		});
	}
}
