package dev.vesuvian.vk;

import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

public final class VkCheck {
	private VkCheck() {
	}

	public static void check(int result, String what) {
		if (result != VK_SUCCESS) throw new VulkanException(what + " failed with VkResult " + result, result);
	}

	public static final class VulkanException extends RuntimeException {
		public final int result;

		public VulkanException(String message, int result) {
			super(message);
			this.result = result;
		}
	}
}
