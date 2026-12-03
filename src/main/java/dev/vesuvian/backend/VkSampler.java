package dev.vesuvian.backend;

import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import dev.vesuvian.vk.Gfx;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import java.util.OptionalDouble;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.VK10.*;

public final class VkSampler extends GpuSampler {
	private final Gfx gfx;
	public final long handle;
	private final AddressMode u, v;
	private final FilterMode min, mag;
	private final int anisotropy;
	private final OptionalDouble maxLod;
	private boolean closed;

	VkSampler(Gfx gfx, AddressMode u, AddressMode v, FilterMode min, FilterMode mag, int anisotropy, OptionalDouble maxLod) {
		this.gfx = gfx;
		this.u = u;
		this.v = v;
		this.min = min;
		this.mag = mag;
		this.anisotropy = anisotropy;
		this.maxLod = maxLod;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkSamplerCreateInfo ci = VkSamplerCreateInfo.calloc(stack).sType$Default()
					.minFilter(filter(min)).magFilter(filter(mag)).mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
					.addressModeU(mode(u)).addressModeV(mode(v)).addressModeW(VK_SAMPLER_ADDRESS_MODE_REPEAT)
					.minLod(0).maxLod(maxLod.isPresent() ? (float) maxLod.getAsDouble() : VK_LOD_CLAMP_NONE);
			if (anisotropy > 1 && gfx.ctx.anisotropy) ci.anisotropyEnable(true).maxAnisotropy(Math.min(anisotropy, gfx.ctx.maxAnisotropy));
			var lp = stack.mallocLong(1);
			check(vkCreateSampler(gfx.ctx.device, ci, null, lp), "vkCreateSampler");
			handle = lp.get(0);
			gfx.live.add(this);
		}
	}

	private static int filter(FilterMode m) {
		return m == FilterMode.LINEAR ? VK_FILTER_LINEAR : VK_FILTER_NEAREST;
	}

	private static int mode(AddressMode m) {
		return m == AddressMode.REPEAT ? VK_SAMPLER_ADDRESS_MODE_REPEAT : VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
	}

	@Override
	public AddressMode getAddressModeU() {
		return u;
	}

	@Override
	public AddressMode getAddressModeV() {
		return v;
	}

	@Override
	public FilterMode getMinFilter() {
		return min;
	}

	@Override
	public FilterMode getMagFilter() {
		return mag;
	}

	@Override
	public int getMaxAnisotropy() {
		return anisotropy;
	}

	@Override
	public OptionalDouble getMaxLod() {
		return maxLod;
	}

	boolean isClosed() {
		return closed;
	}

	@Override
	public void close() {
		if (closed) return;
		closed = true;
		gfx.live.remove(this);
		gfx.defer(() -> vkDestroySampler(gfx.ctx.device, handle, null));
	}
}
