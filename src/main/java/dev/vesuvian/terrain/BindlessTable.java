package dev.vesuvian.terrain;

import dev.vesuvian.backend.VkSampler;
import dev.vesuvian.backend.VkTextureView;
import dev.vesuvian.vk.Gfx;
import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.util.ArrayList;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.*;

public final class BindlessTable {
	private static final int SIZE = 1024;

	private static final class Entry {
		VkTextureView view;
		VkSampler sampler;
		int index;
		long lastUsed;
	}

	private final Gfx gfx;
	public final long setLayout;
	public final long set;
	private final long pool;
	private final ArrayList<Entry> entries = new ArrayList<>();
	private final IntArrayFIFOQueue free = new IntArrayFIFOQueue();
	private int next;

	public BindlessTable(Gfx gfx) {
		this.gfx = gfx;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var lp = stack.mallocLong(1);
			VkDescriptorSetLayoutBinding.Buffer b = VkDescriptorSetLayoutBinding.calloc(1, stack);
			b.get(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(SIZE).stageFlags(VK_SHADER_STAGE_ALL);
			VkDescriptorSetLayoutBindingFlagsCreateInfo bf = VkDescriptorSetLayoutBindingFlagsCreateInfo.calloc(stack).sType$Default().bindingCount(1)
					.pBindingFlags(stack.ints(VK_DESCRIPTOR_BINDING_PARTIALLY_BOUND_BIT | VK_DESCRIPTOR_BINDING_UPDATE_AFTER_BIND_BIT
							| VK_DESCRIPTOR_BINDING_UPDATE_UNUSED_WHILE_PENDING_BIT));
			check(vkCreateDescriptorSetLayout(gfx.ctx.device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pNext(bf.address())
					.flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_UPDATE_AFTER_BIND_POOL_BIT).pBindings(b), null, lp), "bindless layout");
			setLayout = lp.get(0);
			VkDescriptorPoolSize.Buffer ps = VkDescriptorPoolSize.calloc(1, stack);
			ps.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(SIZE);
			check(vkCreateDescriptorPool(gfx.ctx.device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
					.flags(VK_DESCRIPTOR_POOL_CREATE_UPDATE_AFTER_BIND_BIT).maxSets(1).pPoolSizes(ps), null, lp), "bindless pool");
			pool = lp.get(0);
			check(vkAllocateDescriptorSets(gfx.ctx.device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
					.descriptorPool(pool).pSetLayouts(stack.longs(setLayout)), lp), "bindless set");
			set = lp.get(0);
		}
	}

	public int index(VkTextureView view, VkSampler sampler) {
		for (int i = 0; i < entries.size(); i++) {
			Entry e = entries.get(i);
			if (e.view == view && e.sampler == sampler) {
				e.lastUsed = gfx.pending();
				return e.index;
			}
		}
		collect();
		Entry e = new Entry();
		e.view = view;
		e.sampler = sampler;
		e.lastUsed = gfx.pending();
		if (free.isEmpty() && next == SIZE) throw new IllegalStateException("Bindless table is full");
		e.index = free.isEmpty() ? next++ : free.dequeueInt();
		entries.add(e);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorImageInfo.Buffer ii = VkDescriptorImageInfo.calloc(1, stack);
			ii.get(0).set(sampler.handle, view.sampled, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
			VkWriteDescriptorSet.Buffer w = VkWriteDescriptorSet.calloc(1, stack);
			w.get(0).sType$Default().dstSet(set).dstArrayElement(e.index).descriptorCount(1)
					.descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(ii);
			vkUpdateDescriptorSets(gfx.ctx.device, w, null);
		}
		return e.index;
	}

	private void collect() {
		long done = gfx.completed();
		entries.removeIf(e -> {
			boolean dead = e.view.isClosed() && e.lastUsed <= done;
			if (dead) free.enqueue(e.index);
			return dead;
		});
	}

	public void destroy() {
		vkDestroyDescriptorPool(gfx.ctx.device, pool, null);
		vkDestroyDescriptorSetLayout(gfx.ctx.device, setLayout, null);
	}
}
