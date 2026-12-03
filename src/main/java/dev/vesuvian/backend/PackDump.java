package dev.vesuvian.backend;

import dev.vesuvian.Vesuvian;
import dev.vesuvian.memory.Vma;
import dev.vesuvian.vk.Gfx;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferImageCopy;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK13.*;

final class PackDump {
	static volatile @org.jspecify.annotations.Nullable Path request;

	private PackDump() {
	}

	record Item(String name, VkTexture tex) {
	}

	static void dump(Gfx gfx, Path dir, List<Item> items) {
		List<Vma.Buffer> buffers = new ArrayList<>();
		List<Item> taken = new ArrayList<>();
		for (Item it : items) {
			VkTexture t = it.tex();
			int bpp = bytes(t.vkFormat);
			if (t == null || t.isClosed() || bpp == 0) continue;
			int w = t.getWidth(0), h = t.getHeight(0);
			Vma.Buffer b = gfx.vma.buffer("dump " + it.name(), (long) w * h * bpp, VK_BUFFER_USAGE_TRANSFER_DST_BIT, Vma.Kind.READBACK);
			t.transition(VkTexture.State.COPY_SRC);
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkBufferImageCopy.Buffer c = VkBufferImageCopy.calloc(1, stack);
				c.get(0).imageSubresource().aspectMask(t.aspect).mipLevel(0).layerCount(1);
				c.get(0).imageExtent().set(w, h, 1);
				vkCmdCopyImageToBuffer(gfx.outside(), t.handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, b.handle, c);
			}
			buffers.add(b);
			taken.add(it);
		}
		gfx.memoryBarrier(VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_2_HOST_BIT, VK_ACCESS_2_HOST_READ_BIT);
		gfx.wait(gfx.flush(), -1L);
		StringBuilder stats = new StringBuilder();
		try {
			Files.createDirectories(dir);
			for (int i = 0; i < taken.size(); i++) {
				VkTexture t = taken.get(i).tex();
				int w = t.getWidth(0), h = t.getHeight(0);
				long p = buffers.get(i).mapped;
				BufferedImage rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), alpha = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
				double[] min = {1e30, 1e30, 1e30, 1e30}, max = {-1e30, -1e30, -1e30, -1e30}, sum = new double[4];
				long nan = 0;
				float[] px = new float[4];
				int bpp = bytes(t.vkFormat);
				for (int y = 0; y < h; y++) {
					for (int x = 0; x < w; x++) {
						decode(t.vkFormat, p + ((long) y * w + x) * bpp, px);
						for (int c = 0; c < 4; c++) {
							if (Float.isNaN(px[c]) || Float.isInfinite(px[c])) {
								nan++;
								px[c] = 0;
							}
							min[c] = Math.min(min[c], px[c]);
							max[c] = Math.max(max[c], px[c]);
							sum[c] += px[c];
						}
						rgb.setRGB(x, y, (q(px[0]) << 16) | (q(px[1]) << 8) | q(px[2]));
						alpha.setRGB(x, y, q(px[3]) * 0x010101);
					}
				}
				String n = taken.get(i).name();
				ImageIO.write(rgb, "png", dir.resolve(n + ".png").toFile());
				if (min[3] != max[3]) ImageIO.write(alpha, "png", dir.resolve(n + "_a.png").toFile());
				if (t.vkFormat == VK_FORMAT_D32_SFLOAT) {
					float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
					for (int k = 0; k < w * h; k++) {
						float d = MemoryUtil.memGetFloat(p + k * 4L);
						if (d < 1f) {
							lo = Math.min(lo, d);
							hi = Math.max(hi, d);
						}
					}
					BufferedImage z = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
					float range = Math.max(1e-6f, hi - lo);
					for (int y = 0; y < h; y++) {
						for (int x = 0; x < w; x++) {
							float d = MemoryUtil.memGetFloat(p + ((long) y * w + x) * 4L);
							int g = d >= 1f ? 255 : q((d - lo) / range);
							int r = d >= 1f ? 255 : q(((d - lo) / range * 16f) % 1f);
							z.setRGB(x, y, (r << 16) | (g << 8) | g);
						}
					}
					ImageIO.write(z, "png", dir.resolve(n + "_n.png").toFile());
				}
				double count = (double) w * h;
				stats.append(String.format(Locale.ROOT, "%-28s fmt %3d  min %s  max %s  mean %s  bad %d%n", n, t.vkFormat, v(min), v(max),
						v(new double[]{sum[0] / count, sum[1] / count, sum[2] / count, sum[3] / count}), nan));
			}
			Files.writeString(dir.resolve("stats.txt"), stats.toString(), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
		} catch (IOException e) {
			Vesuvian.LOG.warn("Dump failed", e);
		} finally {
			for (Vma.Buffer b : buffers) gfx.vma.destroy(b);
		}
	}

	private static String v(double[] d) {
		return String.format(Locale.ROOT, "(%.3f %.3f %.3f %.3f)", d[0], d[1], d[2], d[3]);
	}

	private static int q(float f) {
		return Math.clamp(Math.round(f * 255), 0, 255);
	}

	static int bytes(int f) {
		return switch (f) {
			case VK_FORMAT_R8_UNORM, VK_FORMAT_R8_SNORM -> 1;
			case VK_FORMAT_R8G8_UNORM, VK_FORMAT_R8G8_SNORM, VK_FORMAT_R16_SFLOAT, VK_FORMAT_R16_UNORM -> 2;
			case VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R8G8B8A8_SNORM, VK_FORMAT_B8G8R8A8_UNORM, VK_FORMAT_R16G16_SFLOAT, VK_FORMAT_R16G16_UNORM, VK_FORMAT_R32_SFLOAT,
					VK_FORMAT_B10G11R11_UFLOAT_PACK32, VK_FORMAT_A2B10G10R10_UNORM_PACK32, VK_FORMAT_D32_SFLOAT -> 4;
			case VK_FORMAT_R16G16B16A16_SFLOAT, VK_FORMAT_R16G16B16A16_UNORM, VK_FORMAT_R32G32_SFLOAT -> 8;
			case VK_FORMAT_R32G32B32A32_SFLOAT -> 16;
			default -> 0;
		};
	}

	private static float half(int h) {
		return Float.float16ToFloat((short) h);
	}

	private static float ufloat(int bits, int mantissaBits) {
		int e = bits >> mantissaBits, m = bits & ((1 << mantissaBits) - 1);
		if (e == 0) return (float) (m / (double) (1 << mantissaBits) * Math.pow(2, -14));
		if (e == 31) return Float.NaN;
		return (float) ((1 + m / (double) (1 << mantissaBits)) * Math.pow(2, e - 15));
	}

	private static void decode(int f, long a, float[] o) {
		o[0] = o[1] = o[2] = 0;
		o[3] = 1;
		switch (f) {
			case VK_FORMAT_R8_UNORM -> o[0] = o[1] = o[2] = (MemoryUtil.memGetByte(a) & 255) / 255f;
			case VK_FORMAT_R8_SNORM -> o[0] = o[1] = o[2] = MemoryUtil.memGetByte(a) / 127f * 0.5f + 0.5f;
			case VK_FORMAT_R8G8_UNORM -> {
				o[0] = (MemoryUtil.memGetByte(a) & 255) / 255f;
				o[1] = (MemoryUtil.memGetByte(a + 1) & 255) / 255f;
			}
			case VK_FORMAT_R8G8_SNORM -> {
				o[0] = MemoryUtil.memGetByte(a) / 127f * 0.5f + 0.5f;
				o[1] = MemoryUtil.memGetByte(a + 1) / 127f * 0.5f + 0.5f;
			}
			case VK_FORMAT_R8G8B8A8_UNORM -> {
				for (int c = 0; c < 4; c++) o[c] = (MemoryUtil.memGetByte(a + c) & 255) / 255f;
			}
			case VK_FORMAT_B8G8R8A8_UNORM -> {
				for (int c = 0; c < 4; c++) o[c == 3 ? 3 : 2 - c] = (MemoryUtil.memGetByte(a + c) & 255) / 255f;
			}
			case VK_FORMAT_R8G8B8A8_SNORM -> {
				for (int c = 0; c < 4; c++) o[c] = Math.max(-1, MemoryUtil.memGetByte(a + c) / 127f) * 0.5f + 0.5f;
			}
			case VK_FORMAT_R16_SFLOAT -> o[0] = o[1] = o[2] = half(MemoryUtil.memGetShort(a));
			case VK_FORMAT_R16_UNORM -> o[0] = o[1] = o[2] = (MemoryUtil.memGetShort(a) & 0xFFFF) / 65535f;
			case VK_FORMAT_R16G16_SFLOAT -> {
				o[0] = half(MemoryUtil.memGetShort(a));
				o[1] = half(MemoryUtil.memGetShort(a + 2));
			}
			case VK_FORMAT_R16G16_UNORM -> {
				o[0] = (MemoryUtil.memGetShort(a) & 0xFFFF) / 65535f;
				o[1] = (MemoryUtil.memGetShort(a + 2) & 0xFFFF) / 65535f;
			}
			case VK_FORMAT_R32_SFLOAT, VK_FORMAT_D32_SFLOAT -> o[0] = o[1] = o[2] = MemoryUtil.memGetFloat(a);
			case VK_FORMAT_B10G11R11_UFLOAT_PACK32 -> {
				int v = MemoryUtil.memGetInt(a);
				o[0] = ufloat(v & 0x7FF, 6);
				o[1] = ufloat((v >>> 11) & 0x7FF, 6);
				o[2] = ufloat((v >>> 22) & 0x3FF, 5);
			}
			case VK_FORMAT_A2B10G10R10_UNORM_PACK32 -> {
				int v = MemoryUtil.memGetInt(a);
				o[0] = (v & 0x3FF) / 1023f;
				o[1] = ((v >>> 10) & 0x3FF) / 1023f;
				o[2] = ((v >>> 20) & 0x3FF) / 1023f;
				o[3] = ((v >>> 30) & 3) / 3f;
			}
			case VK_FORMAT_R16G16B16A16_SFLOAT -> {
				for (int c = 0; c < 4; c++) o[c] = half(MemoryUtil.memGetShort(a + c * 2L));
			}
			case VK_FORMAT_R16G16B16A16_UNORM -> {
				for (int c = 0; c < 4; c++) o[c] = (MemoryUtil.memGetShort(a + c * 2L) & 0xFFFF) / 65535f;
			}
			case VK_FORMAT_R32G32_SFLOAT -> {
				o[0] = MemoryUtil.memGetFloat(a);
				o[1] = MemoryUtil.memGetFloat(a + 4);
			}
			case VK_FORMAT_R32G32B32A32_SFLOAT -> {
				for (int c = 0; c < 4; c++) o[c] = MemoryUtil.memGetFloat(a + c * 4L);
			}
			default -> {
			}
		}
	}
}
