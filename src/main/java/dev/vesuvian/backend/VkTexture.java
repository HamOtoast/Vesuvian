package dev.vesuvian.backend;

import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.TextureFormat;
import dev.vesuvian.memory.Vma;
import dev.vesuvian.vk.Gfx;
import org.lwjgl.system.MemoryStack;
import net.minecraft.util.ARGB;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageSubresourceRange;

import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK13.*;

public final class VkTexture extends GpuTexture {
	public enum State {
		UNDEFINED(VK_IMAGE_LAYOUT_UNDEFINED, VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT, 0, true),
		SAMPLED(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
				VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
				VK_ACCESS_2_SHADER_SAMPLED_READ_BIT, false),
		COLOR(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
				VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT, true),
		DEPTH(VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL, VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT,
				VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT, true),
		COPY_SRC(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_READ_BIT, false),
		COPY_DST(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT, true);

		final int layout;
		final long stage, access;
		final boolean writes;

		State(int layout, long stage, long access, boolean writes) {
			this.layout = layout;
			this.stage = stage;
			this.access = access;
			this.writes = writes;
		}
	}

	final Gfx gfx;
	private final Vma.Image image;
	public final int vkFormat, aspect, realMips;
	private State state = State.UNDEFINED;
	private boolean closed;
	private int views;

	VkTexture(Gfx gfx, int usage, String label, TextureFormat format, int width, int height, int layers, int mips) {
		super(usage, label, format, width, height, layers, mips);
		this.gfx = gfx;
		this.realMips = Math.min(mips, 32 - Integer.numberOfLeadingZeros(Math.max(width, height)));
		this.vkFormat = format(format);
		this.aspect = format.hasDepthAspect() ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int flags = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
			if ((usage & USAGE_RENDER_ATTACHMENT) != 0) {
				flags |= format.hasDepthAspect() ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
			}
			VkImageCreateInfo ci = VkImageCreateInfo.calloc(stack).sType$Default().imageType(VK_IMAGE_TYPE_2D).format(vkFormat)
					.mipLevels(realMips).arrayLayers(layers).samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL)
					.usage(flags).sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
			if (isCube()) ci.flags(VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT);
			ci.extent().set(width, height, 1);
			image = gfx.vma.image(label, ci);
			gfx.live.add(this);
		}
	}

	static int format(TextureFormat f) {
		return switch (f) {
			case RGBA8 -> VK_FORMAT_R8G8B8A8_UNORM;
			case RED8 -> VK_FORMAT_R8_UNORM;
			case RED8I -> VK_FORMAT_R8_SINT;
			case DEPTH32 -> VK_FORMAT_D32_SFLOAT;
		};
	}

	public VkTexture(Gfx gfx, String label, int vkFormat, boolean depth, int width, int height, int mips, int depthOrLayers3d) {
		super(USAGE_RENDER_ATTACHMENT | USAGE_TEXTURE_BINDING | USAGE_COPY_DST | USAGE_COPY_SRC, label, depth ? TextureFormat.DEPTH32 : TextureFormat.RGBA8, width, height, 1, mips);
		this.gfx = gfx;
		this.realMips = Math.min(mips, 32 - Integer.numberOfLeadingZeros(Math.max(width, height)));
		this.vkFormat = vkFormat;
		this.aspect = depth ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int flags = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT
					| (depth ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT);
			VkImageCreateInfo ci = VkImageCreateInfo.calloc(stack).sType$Default().imageType(depthOrLayers3d > 1 ? VK_IMAGE_TYPE_3D : VK_IMAGE_TYPE_2D).format(vkFormat)
					.mipLevels(realMips).arrayLayers(1).samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL)
					.usage(flags).sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
			ci.extent().set(width, height, Math.max(1, depthOrLayers3d));
			image = gfx.vma.image(label, ci);
			gfx.live.add(this);
		}
	}

	private float[] clearFloats;

	public void deferClear(float r, float g, float b, float a) {
		clearPending = true;
		clearFloats = new float[]{r, g, b, a};
	}

	float[] clearFloats() {
		return clearFloats;
	}

	boolean isCube() {
		return (usage() & USAGE_CUBEMAP_COMPATIBLE) != 0;
	}

	public long handle() {
		return image.handle;
	}

	boolean needs(State to) {
		return state != to || to.writes;
	}

	State state() {
		return state;
	}

	private boolean clearPending;
	private int clearColor;
	private float clearDepth;

	void deferClear(int argb, double depth) {
		clearPending = true;
		clearFloats = null;
		clearColor = argb;
		clearDepth = (float) depth;
	}

	boolean clearPending() {
		return clearPending;
	}

	int clearColor() {
		return clearColor;
	}

	float clearDepth() {
		return clearDepth;
	}

	void clearApplied() {
		clearPending = false;
	}

	private void materializeClear() {
		clearPending = false;
		transition(State.COPY_DST);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack).aspectMask(aspect).levelCount(1).layerCount(1);
			if (aspect == VK_IMAGE_ASPECT_DEPTH_BIT) {
				vkCmdClearDepthStencilImage(gfx.outside(), image.handle, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VkClearDepthStencilValue.calloc(stack).depth(clearDepth), range);
			} else {
				VkClearColorValue c = VkClearColorValue.calloc(stack);
				if (clearFloats != null) c.float32(0, clearFloats[0]).float32(1, clearFloats[1]).float32(2, clearFloats[2]).float32(3, clearFloats[3]);
				else c.float32(0, ARGB.redFloat(clearColor)).float32(1, ARGB.greenFloat(clearColor)).float32(2, ARGB.blueFloat(clearColor)).float32(3, ARGB.alphaFloat(clearColor));
				vkCmdClearColorImage(gfx.outside(), image.handle, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, c, range);
			}
		}
	}

	public void transition(State to) {
		boolean attachment = to == State.COLOR || to == State.DEPTH;
		if (clearPending && !attachment) materializeClear();
		if (!needs(to)) return;
		long srcAccess = state.writes ? state.access : 0;
		int from = clearPending ? VK_IMAGE_LAYOUT_UNDEFINED : state.layout;
		gfx.imageBarrier(image.handle, aspect, from, to.layout, state.stage, srcAccess, to.stage, to.access);
		state = to;
	}

	void addView() {
		views++;
	}

	void removeView() {
		if (--views == 0 && closed) destroy();
	}

	private void destroy() {
		gfx.defer(() -> gfx.vma.destroy(image));
	}

	@Override
	public void close() {
		if (closed) return;
		closed = true;
		gfx.live.remove(this);
		if (views == 0) destroy();
	}

	@Override
	public boolean isClosed() {
		return closed;
	}
}
