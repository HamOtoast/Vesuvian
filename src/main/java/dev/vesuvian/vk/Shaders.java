package dev.vesuvian.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.VK10.*;

public final class Shaders {
	private Shaders() {
	}

	public static long load(Gfx gfx, String name) {
		ByteBuffer code = null;
		try (InputStream in = Shaders.class.getResourceAsStream("/assets/vesuvian/spirv/" + name + ".spv"); MemoryStack stack = MemoryStack.stackPush()) {
			if (in == null) throw new IllegalStateException("Missing shader " + name);
			byte[] b = in.readAllBytes();
			code = MemoryUtil.memAlloc(b.length);
			code.put(b).flip();
			var lp = stack.mallocLong(1);
			check(vkCreateShaderModule(gfx.ctx.device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(code), null, lp), "module " + name);
			VkDebug.name(gfx.ctx.device, VK_OBJECT_TYPE_SHADER_MODULE, lp.get(0), name);
			return lp.get(0);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		} finally {
			if (code != null) MemoryUtil.memFree(code);
		}
	}

	public static long layout(Gfx gfx, long setLayout, int pushBytes, int pushStages) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPushConstantRange.Buffer r = VkPushConstantRange.calloc(1, stack);
			r.get(0).stageFlags(pushStages).size(pushBytes);
			var lp = stack.mallocLong(1);
			check(vkCreatePipelineLayout(gfx.ctx.device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
					.pSetLayouts(stack.longs(setLayout)).pPushConstantRanges(r), null, lp), "vkCreatePipelineLayout");
			return lp.get(0);
		}
	}

	public static long compute(Gfx gfx, String name, long layout) {
		long module = load(gfx, name);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkComputePipelineCreateInfo.Buffer ci = VkComputePipelineCreateInfo.calloc(1, stack);
			ci.get(0).sType$Default().layout(layout);
			ci.get(0).stage().sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main"));
			var lp = stack.mallocLong(1);
			check(vkCreateComputePipelines(gfx.ctx.device, gfx.pipelineCache.handle, ci, null, lp), "compute " + name);
			VkDebug.name(gfx.ctx.device, VK_OBJECT_TYPE_PIPELINE, lp.get(0), name);
			return lp.get(0);
		} finally {
			vkDestroyShaderModule(gfx.ctx.device, module, null);
		}
	}
}
