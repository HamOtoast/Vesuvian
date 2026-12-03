package dev.vesuvian.terrain;

import dev.vesuvian.backend.VkTexture;
import dev.vesuvian.backend.VkTextureView;
import dev.vesuvian.memory.Vma;
import dev.vesuvian.vk.Gfx;
import dev.vesuvian.vk.Shaders;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK13.*;

final class HiZPyramid {
	private final Gfx gfx;
	private final long setLayout, layout, pipeline, sampler;
	private Vma.Image image;
	private long pool, fullView;
	private long[] views = new long[0], sets = new long[0];
	long cullSet;
	private final long cullSetLayout;
	private VkTextureView depth;
	private int width, height;
	int levels = 1, depthWidth, depthHeight;

	HiZPyramid(Gfx gfx, long cullSetLayout) {
		this.gfx = gfx;
		this.cullSetLayout = cullSetLayout;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var lp = stack.mallocLong(1);
			VkDescriptorSetLayoutBinding.Buffer b = VkDescriptorSetLayoutBinding.calloc(2, stack);
			b.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			b.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			check(vkCreateDescriptorSetLayout(gfx.ctx.device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(b), null, lp), "hiz layout");
			setLayout = lp.get(0);
			check(vkCreateSampler(gfx.ctx.device, VkSamplerCreateInfo.calloc(stack).sType$Default().maxLod(VK_LOD_CLAMP_NONE)
					.addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE), null, lp), "hiz sampler");
			sampler = lp.get(0);
		}
		layout = Shaders.layout(gfx, setLayout, 16, VK_SHADER_STAGE_COMPUTE_BIT);
		pipeline = Shaders.compute(gfx, "hiz.comp", layout);
	}

	void ensure(VkTextureView depthView) {
		if (depth == depthView && image != null) return;
		release();
		depth = depthView;
		depthWidth = depthView.getWidth(0);
		depthHeight = depthView.getHeight(0);
		width = pot((depthWidth + 1) / 2);
		height = pot((depthHeight + 1) / 2);
		levels = 32 - Integer.numberOfLeadingZeros(Math.max(width, height));
		views = new long[levels];
		sets = new long[levels];
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var lp = stack.mallocLong(1);
			VkImageCreateInfo ci = VkImageCreateInfo.calloc(stack).sType$Default().imageType(VK_IMAGE_TYPE_2D).format(VK_FORMAT_R32_SFLOAT)
					.mipLevels(levels).arrayLayers(1).samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL)
					.usage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
			ci.extent().set(width, height, 1);
			image = gfx.vma.image("Hi-Z pyramid", ci);
			fullView = view(0, levels);
			for (int i = 0; i < levels; i++) views[i] = view(i, 1);

			VkDescriptorPoolSize.Buffer ps = VkDescriptorPoolSize.calloc(2, stack);
			ps.get(0).set(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, levels + 1);
			ps.get(1).set(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, levels);
			check(vkCreateDescriptorPool(gfx.ctx.device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(levels + 1).pPoolSizes(ps), null, lp), "hiz pool");
			pool = lp.get(0);
			VkWriteDescriptorSet.Buffer w = VkWriteDescriptorSet.calloc(2, stack);
			for (int i = 0; i < levels; i++) {
				sets[i] = allocate(stack, setLayout);
				VkDescriptorImageInfo.Buffer src = VkDescriptorImageInfo.calloc(1, stack), dst = VkDescriptorImageInfo.calloc(1, stack);
				src.get(0).set(sampler, i == 0 ? depthView.sampled : views[i - 1], i == 0 ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_GENERAL);
				dst.get(0).set(0, views[i], VK_IMAGE_LAYOUT_GENERAL);
				w.get(0).sType$Default().dstSet(sets[i]).dstBinding(0).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(src);
				w.get(1).sType$Default().dstSet(sets[i]).dstBinding(1).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(dst);
				vkUpdateDescriptorSets(gfx.ctx.device, w, null);
			}
			cullSet = allocate(stack, cullSetLayout);
			VkDescriptorImageInfo.Buffer all = VkDescriptorImageInfo.calloc(1, stack);
			all.get(0).set(sampler, fullView, VK_IMAGE_LAYOUT_GENERAL);
			w.limit(1);
			w.get(0).sType$Default().dstSet(cullSet).dstBinding(0).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(all);
			vkUpdateDescriptorSets(gfx.ctx.device, w, null);
		}
		gfx.imageBarrier(image.handle, VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
				VK_PIPELINE_STAGE_2_NONE, 0, VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT | VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);
	}

	int levelWidth(int level) {
		return Math.max(1, width >> level);
	}

	int levelHeight(int level) {
		return Math.max(1, height >> level);
	}

	void copyLevel(int level, long buffer) {
		gfx.memoryBarrier(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT, VK_PIPELINE_STAGE_2_COPY_BIT, VK_ACCESS_2_TRANSFER_READ_BIT);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferImageCopy.Buffer c = VkBufferImageCopy.calloc(1, stack);
			c.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level).layerCount(1);
			c.get(0).imageExtent().set(levelWidth(level), levelHeight(level), 1);
			vkCmdCopyImageToBuffer(gfx.outside(), image.handle, VK_IMAGE_LAYOUT_GENERAL, buffer, c);
		}
		gfx.memoryBarrier(VK_PIPELINE_STAGE_2_COPY_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_2_HOST_BIT, VK_ACCESS_2_HOST_READ_BIT);
	}

	private long allocate(MemoryStack stack, long l) {
		var lp = stack.mallocLong(1);
		check(vkAllocateDescriptorSets(gfx.ctx.device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
				.descriptorPool(pool).pSetLayouts(stack.longs(l)), lp), "hiz set");
		return lp.get(0);
	}

	private long view(int mip, int count) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var lp = stack.mallocLong(1);
			VkImageViewCreateInfo ci = VkImageViewCreateInfo.calloc(stack).sType$Default().image(image.handle).viewType(VK_IMAGE_VIEW_TYPE_2D).format(VK_FORMAT_R32_SFLOAT);
			ci.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(mip).levelCount(count).layerCount(1);
			check(vkCreateImageView(gfx.ctx.device, ci, null, lp), "hiz view");
			return lp.get(0);
		}
	}

	private static int pot(int v) {
		return v <= 1 ? 1 : Integer.highestOneBit(v - 1) << 1;
	}

	void build() {
		depth.tex.transition(VkTexture.State.SAMPLED);
		gfx.memoryBarrier(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_2_COPY_BIT, 0, VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, 0);
		VkCommandBuffer cmd = gfx.outside();
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
		int sw = depthWidth, sh = depthHeight;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			for (int i = 0; i < levels; i++) {
				int dw = Math.max(1, width >> i), dh = Math.max(1, height >> i);
				vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, stack.longs(sets[i]), null);
				vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, stack.ints(sw, sh, dw, dh));
				vkCmdDispatch(cmd, (dw + 7) / 8, (dh + 7) / 8, 1);
				gfx.memoryBarrier(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT,
						VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);
				sw = dw;
				sh = dh;
			}
		}
	}

	private void release() {
		if (image == null) return;
		Vma.Image im = image;
		long fv = fullView, p = pool;
		long[] vs = views;
		gfx.defer(() -> {
			vkDestroyDescriptorPool(gfx.ctx.device, p, null);
			vkDestroyImageView(gfx.ctx.device, fv, null);
			for (long v : vs) vkDestroyImageView(gfx.ctx.device, v, null);
			gfx.vma.destroy(im);
		});
		image = null;
	}

	void destroy() {
		release();
		gfx.defer(() -> {
			vkDestroyPipeline(gfx.ctx.device, pipeline, null);
			vkDestroyPipelineLayout(gfx.ctx.device, layout, null);
			vkDestroyDescriptorSetLayout(gfx.ctx.device, setLayout, null);
			vkDestroySampler(gfx.ctx.device, sampler, null);
		});
	}
}
