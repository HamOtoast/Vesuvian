package dev.vesuvian.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.VK10.*;

public final class PipelineCacheFile {
	private static final Logger LOG = LoggerFactory.getLogger("Vesuvian/PipelineCache");
	private final VkContext ctx;
	private final Path file;
	public final long handle;

	public PipelineCacheFile(VkContext ctx, Path dir) {
		this.ctx = ctx;
		this.file = dir.resolve(String.format("pipelines-%08x-%08x.bin", ctx.vendorId, ctx.driverVersion));
		ByteBuffer data = null;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (Files.isRegularFile(file)) {
				byte[] bytes = Files.readAllBytes(file);
				data = MemoryUtil.memAlloc(bytes.length);
				data.put(bytes).flip();
			}
			var lp = stack.mallocLong(1);
			VkPipelineCacheCreateInfo ci = VkPipelineCacheCreateInfo.calloc(stack).sType$Default().pInitialData(data);
			int r = vkCreatePipelineCache(ctx.device, ci, null, lp);
			if (r != VK_SUCCESS) {
				LOG.warn("Discarding unusable pipeline cache ({})", r);
				check(vkCreatePipelineCache(ctx.device, ci.pInitialData(null), null, lp), "vkCreatePipelineCache");
			}
			handle = lp.get(0);
		} catch (java.io.IOException e) {
			throw new java.io.UncheckedIOException(e);
		} finally {
			if (data != null) MemoryUtil.memFree(data);
		}
	}

	public void save() {
		ByteBuffer data = null;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var size = stack.mallocPointer(1);
			check(vkGetPipelineCacheData(ctx.device, handle, size, null), "pipeline cache size");
			data = MemoryUtil.memAlloc((int) size.get(0));
			check(vkGetPipelineCacheData(ctx.device, handle, size, data), "pipeline cache data");
			byte[] bytes = new byte[(int) size.get(0)];
			data.get(bytes);
			Files.createDirectories(file.getParent());
			Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.write(tmp, bytes);
			Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
		} catch (Exception e) {
			LOG.warn("Could not save the pipeline cache", e);
		} finally {
			if (data != null) MemoryUtil.memFree(data);
		}
	}

	public void destroy() {
		save();
		vkDestroyPipelineCache(ctx.device, handle, null);
	}
}
