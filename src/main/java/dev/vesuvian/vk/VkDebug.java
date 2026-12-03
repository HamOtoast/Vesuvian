package dev.vesuvian.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicInteger;

import static org.lwjgl.vulkan.EXTDebugUtils.*;
import static org.lwjgl.vulkan.VK10.VK_FALSE;

public final class VkDebug {
	private static final Logger LOG = LoggerFactory.getLogger("Vesuvian/Validation");
	public static final AtomicInteger ERRORS = new AtomicInteger();
	public static final AtomicInteger WARNINGS = new AtomicInteger();
	private static boolean names;
	private static VkDebugUtilsMessengerCallbackEXT callback;

	private VkDebug() {
	}

	static VkDebugUtilsMessengerCreateInfoEXT messengerInfo(MemoryStack stack) {
		if (callback == null) {
			callback = VkDebugUtilsMessengerCallbackEXT.create((severity, types, data, user) -> {
				String msg = VkDebugUtilsMessengerCallbackDataEXT.create(data).pMessageString();
				if ((severity & VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT) != 0) {
					ERRORS.incrementAndGet();
					LOG.error("{}", msg, new Throwable("validation call site"));
				} else {
					WARNINGS.incrementAndGet();
					LOG.warn("{}", msg);
				}
				return VK_FALSE;
			});
		}
		return VkDebugUtilsMessengerCreateInfoEXT.calloc(stack).sType$Default()
				.messageSeverity(VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT)
				.messageType(VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT)
				.pfnUserCallback(callback);
	}

	static long install(VkInstance instance, MemoryStack stack) {
		var out = stack.mallocLong(1);
		VkCheck.check(vkCreateDebugUtilsMessengerEXT(instance, messengerInfo(stack), null, out), "vkCreateDebugUtilsMessengerEXT");
		names = true;
		return out.get(0);
	}

	public static void name(VkDevice device, int type, long handle, String name) {
		if (!names || name == null) return;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			vkSetDebugUtilsObjectNameEXT(device, VkDebugUtilsObjectNameInfoEXT.calloc(stack).sType$Default()
					.objectType(type).objectHandle(handle).pObjectName(stack.UTF8(name)));
		}
	}
}
