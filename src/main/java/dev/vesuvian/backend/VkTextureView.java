package dev.vesuvian.backend;

import com.mojang.blaze3d.textures.GpuTextureView;
import dev.vesuvian.vk.Gfx;
import dev.vesuvian.vk.VkDebug;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.VK10.*;

public final class VkTextureView extends GpuTextureView {
	private final Gfx gfx;
	public final VkTexture tex;
	public final long sampled;
	final boolean exists;
	private long attachment;
	private boolean closed;
	public final long id;
	private static long nextId = 1;

	VkTextureView(VkTexture tex, int baseMip, int mips) {
		super(tex, baseMip, mips);
		this.tex = tex;
		this.gfx = tex.gfx;
		this.id = nextId++;
		this.sampled = create(tex.isCube() ? VK_IMAGE_VIEW_TYPE_CUBE : VK_IMAGE_VIEW_TYPE_2D, mips, tex.getDepthOrLayers());
		this.exists = baseMip < tex.realMips;
		tex.addView();
		gfx.live.add(this);
	}

	private long create(int type, int mips, int layers) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageViewCreateInfo ci = VkImageViewCreateInfo.calloc(stack).sType$Default().image(tex.handle()).viewType(type).format(tex.vkFormat);
			int base = Math.min(baseMipLevel(), tex.realMips - 1);
			ci.subresourceRange().aspectMask(tex.aspect).baseMipLevel(base).levelCount(Math.min(mips, tex.realMips - base)).baseArrayLayer(0).layerCount(layers);
			var lp = stack.mallocLong(1);
			check(vkCreateImageView(gfx.ctx.device, ci, null, lp), "vkCreateImageView");
			VkDebug.name(gfx.ctx.device, VK_OBJECT_TYPE_IMAGE_VIEW, lp.get(0), tex.getLabel());
			return lp.get(0);
		}
	}

	public long attachment() {
		if (mipLevels() == 1 && !tex.isCube()) return sampled;
		if (attachment == 0) attachment = create(VK_IMAGE_VIEW_TYPE_2D, 1, 1);
		return attachment;
	}

	@Override
	public void close() {
		if (closed) return;
		closed = true;
		gfx.live.remove(this);
		long a = attachment;
		gfx.defer(() -> {
			vkDestroyImageView(gfx.ctx.device, sampled, null);
			if (a != 0) vkDestroyImageView(gfx.ctx.device, a, null);
		});
		tex.removeView();
	}

	@Override
	public boolean isClosed() {
		return closed;
	}
}
