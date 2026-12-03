package dev.vesuvian.vk;

import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.EXTDebugUtils.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.*;
import static org.lwjgl.vulkan.VK13.VK_API_VERSION_1_3;

public final class VkContext {
	private static final Logger LOG = LoggerFactory.getLogger("Vesuvian/Vulkan");
	public static final boolean VALIDATION = Boolean.getBoolean("vesuvian.validation");
	private static final String VALIDATION_LAYER = "VK_LAYER_KHRONOS_validation";

	public final VkInstance instance;
	public final VkPhysicalDevice physical;
	public final VkDevice device;
	public final String deviceName;
	public final int apiVersion, vendorId, driverVersion;
	public final int graphicsFamily, computeFamily, transferFamily;
	public final VkQueue graphicsQueue, computeQueue, transferQueue;
	public final VkQueue presentQueue;
	private boolean twoGraphicsQueues;
	public final boolean validationActive, meshShaders, memoryBudget, pushDescriptors, anisotropy, logicOp;
	public final float maxAnisotropy, timestampPeriod;
	public final int maxTextureSize, uniformAlignment;
	private final long messenger;

	public VkContext() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (!GLFWVulkan.glfwVulkanSupported()) throw new IllegalStateException("No Vulkan loader or driver found");

			var ip = stack.mallocInt(1);
			check(vkEnumerateInstanceVersion(ip), "vkEnumerateInstanceVersion");
			if (ip.get(0) < VK_API_VERSION_1_3) throw new IllegalStateException("Vulkan loader is older than 1.3");

			boolean layer = VALIDATION && hasLayer(stack);
			if (VALIDATION && !layer) LOG.error("Validation requested but {} is not installed", VALIDATION_LAYER);
			validationActive = layer;

			PointerBuffer surfaceExt = GLFWVulkan.glfwGetRequiredInstanceExtensions();
			if (surfaceExt == null) throw new IllegalStateException("GLFW cannot create Vulkan surfaces here");
			PointerBuffer exts = stack.mallocPointer(surfaceExt.remaining() + 1);
			for (int i = 0; i < surfaceExt.remaining(); i++) exts.put(surfaceExt.get(i));
			if (layer) exts.put(stack.UTF8(VK_EXT_DEBUG_UTILS_EXTENSION_NAME));
			exts.flip();

			VkApplicationInfo app = VkApplicationInfo.calloc(stack).sType$Default()
					.pApplicationName(stack.UTF8("Minecraft")).pEngineName(stack.UTF8("Vesuvian")).apiVersion(VK_API_VERSION_1_3);
			VkInstanceCreateInfo ici = VkInstanceCreateInfo.calloc(stack).sType$Default().pApplicationInfo(app).ppEnabledExtensionNames(exts);
			if (layer) {
				ici.ppEnabledLayerNames(stack.pointers(stack.UTF8(VALIDATION_LAYER)));
				VkValidationFeaturesEXT vf = VkValidationFeaturesEXT.calloc(stack).sType$Default()
						.pEnabledValidationFeatures(stack.ints(EXTValidationFeatures.VK_VALIDATION_FEATURE_ENABLE_SYNCHRONIZATION_VALIDATION_EXT))
						.pNext(VkDebug.messengerInfo(stack).address());
				ici.pNext(vf.address());
			}
			PointerBuffer pp = stack.mallocPointer(1);
			check(vkCreateInstance(ici, null, pp), "vkCreateInstance");
			instance = new VkInstance(pp.get(0), ici);
			messenger = layer ? VkDebug.install(instance, stack) : 0;

			physical = pick(stack);
			VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.malloc(stack);
			vkGetPhysicalDeviceProperties(physical, props);
			deviceName = props.deviceNameString();
			apiVersion = props.apiVersion();
			vendorId = props.vendorID();
			driverVersion = props.driverVersion();
			maxAnisotropy = props.limits().maxSamplerAnisotropy();
			timestampPeriod = props.limits().timestampPeriod();
			maxTextureSize = props.limits().maxImageDimension2D();
			uniformAlignment = (int) Math.max(16, props.limits().minUniformBufferOffsetAlignment());

			int[] fam = queueFamilies(stack);
			graphicsFamily = fam[0];
			boolean minimal = "minimal".equals(System.getProperty("vesuvian.simulate"));
			if (minimal) {
				twoGraphicsQueues = false;
				fam[1] = fam[2] = fam[0];
			}
			computeFamily = fam[1];
			transferFamily = fam[2];

			Set<String> devExt = deviceExtensions(physical);
			if (minimal) devExt.clear();
			meshShaders = devExt.contains(EXTMeshShader.VK_EXT_MESH_SHADER_EXTENSION_NAME) && meshFeature(stack);
			memoryBudget = devExt.contains(EXTMemoryBudget.VK_EXT_MEMORY_BUDGET_EXTENSION_NAME);

			pushDescriptors = devExt.contains(KHRPushDescriptor.VK_KHR_PUSH_DESCRIPTOR_EXTENSION_NAME);

			VkPhysicalDeviceFeatures have = VkPhysicalDeviceFeatures.malloc(stack);
			vkGetPhysicalDeviceFeatures(physical, have);
			anisotropy = have.samplerAnisotropy();
			logicOp = have.logicOp();

			device = createDevice(stack, have);
			graphicsQueue = queue(stack, graphicsFamily, 0);
			computeQueue = computeFamily == graphicsFamily ? graphicsQueue : queue(stack, computeFamily, 0);
			presentQueue = twoGraphicsQueues ? queue(stack, graphicsFamily, 1) : graphicsQueue;
			transferQueue = transferFamily == graphicsFamily ? graphicsQueue
					: transferFamily == computeFamily ? computeQueue : queue(stack, transferFamily, 0);
		}
		LOG.info("Vulkan ready: {} (API {}.{}.{}), queues g={} c={} t={}, validation={}, meshShaders={}", deviceName,
				VK_VERSION_MAJOR(apiVersion), VK_VERSION_MINOR(apiVersion), VK_VERSION_PATCH(apiVersion),
				graphicsFamily, computeFamily, transferFamily, validationActive, meshShaders);
	}

	private static boolean hasLayer(MemoryStack stack) {
		var n = stack.mallocInt(1);
		vkEnumerateInstanceLayerProperties(n, null);
		VkLayerProperties.Buffer layers = VkLayerProperties.malloc(n.get(0));
		try {
			vkEnumerateInstanceLayerProperties(n, layers);
			for (VkLayerProperties l : layers) if (l.layerNameString().equals(VALIDATION_LAYER)) return true;
			return false;
		} finally {
			layers.free();
		}
	}

	private static Set<String> deviceExtensions(VkPhysicalDevice pd) {
		Set<String> out = new HashSet<>();
		int[] n = new int[1];
		vkEnumerateDeviceExtensionProperties(pd, (String) null, n, null);
		VkExtensionProperties.Buffer b = VkExtensionProperties.malloc(n[0]);
		try {
			vkEnumerateDeviceExtensionProperties(pd, (String) null, n, b);
			for (VkExtensionProperties e : b) out.add(e.extensionNameString());
		} finally {
			b.free();
		}
		return out;
	}

	private static String unusable(VkPhysicalDevice pd) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPhysicalDeviceProperties p = VkPhysicalDeviceProperties.malloc(stack);
			vkGetPhysicalDeviceProperties(pd, p);
			if (p.apiVersion() < VK_API_VERSION_1_3) return "no Vulkan 1.3";
			if (!deviceExtensions(pd).contains(KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME)) return "no swapchain";
			VkPhysicalDeviceVulkan11Features f11 = VkPhysicalDeviceVulkan11Features.calloc(stack).sType$Default();
			VkPhysicalDeviceVulkan12Features f12 = VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default();
			VkPhysicalDeviceVulkan13Features f13 = VkPhysicalDeviceVulkan13Features.calloc(stack).sType$Default();
			VkPhysicalDeviceFeatures2 f2 = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(f11).pNext(f12).pNext(f13);
			vkGetPhysicalDeviceFeatures2(pd, f2);
			if (!f13.dynamicRendering() || !f13.synchronization2()) return "no dynamic rendering / synchronization2";
			if (!f12.timelineSemaphore() || !f12.bufferDeviceAddress() || !f12.drawIndirectCount()) return "no timeline/BDA/drawIndirectCount";
			if (!f12.runtimeDescriptorArray() || !f12.descriptorBindingPartiallyBound()
					|| !f12.shaderSampledImageArrayNonUniformIndexing() || !f12.descriptorBindingSampledImageUpdateAfterBind()) return "no bindless descriptors";
			if (!f11.shaderDrawParameters() || !f2.features().multiDrawIndirect() || !f2.features().drawIndirectFirstInstance() || !f12.scalarBlockLayout()) return "no multiDrawIndirect/shaderDrawParameters";
			return null;
		}
	}

	private VkPhysicalDevice pick(MemoryStack stack) {
		var n = stack.mallocInt(1);
		check(vkEnumeratePhysicalDevices(instance, n, null), "vkEnumeratePhysicalDevices");
		if (n.get(0) == 0) throw new IllegalStateException("No Vulkan devices");
		PointerBuffer pds = stack.mallocPointer(n.get(0));
		check(vkEnumeratePhysicalDevices(instance, n, pds), "vkEnumeratePhysicalDevices");
		VkPhysicalDevice best = null;
		int bestScore = -1;
		List<String> why = new ArrayList<>();
		VkPhysicalDeviceProperties p = VkPhysicalDeviceProperties.malloc(stack);
		for (int i = 0; i < pds.remaining(); i++) {
			VkPhysicalDevice pd = new VkPhysicalDevice(pds.get(i), instance);
			vkGetPhysicalDeviceProperties(pd, p);
			String bad = unusable(pd);
			if (bad != null) {
				why.add(p.deviceNameString() + ": " + bad);
				continue;
			}
			int score = switch (p.deviceType()) {
				case VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU -> 3;
				case VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU -> 2;
				case VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU -> 1;
				default -> 0;
			};
			if (score > bestScore) {
				bestScore = score;
				best = pd;
			}
		}
		if (best == null) throw new IllegalStateException("No suitable GPU: " + why);
		return best;
	}

	private int[] queueFamilies(MemoryStack stack) {
		var n = stack.mallocInt(1);
		vkGetPhysicalDeviceQueueFamilyProperties(physical, n, null);
		VkQueueFamilyProperties.Buffer q = VkQueueFamilyProperties.malloc(n.get(0), stack);
		vkGetPhysicalDeviceQueueFamilyProperties(physical, n, q);
		int g = -1, c = -1, t = -1;
		for (int i = 0; i < q.remaining(); i++) {
			int f = q.get(i).queueFlags();
			boolean gfx = (f & VK_QUEUE_GRAPHICS_BIT) != 0, cmp = (f & VK_QUEUE_COMPUTE_BIT) != 0, xfer = (f & VK_QUEUE_TRANSFER_BIT) != 0;
			boolean video = (f & 0x60) != 0;
			if (g < 0 && gfx && cmp && GLFWVulkan.glfwGetPhysicalDevicePresentationSupport(instance, physical, i)) g = i;
			if (c < 0 && cmp && !gfx) c = i;
			if (t < 0 && xfer && !gfx && !cmp && !video) t = i;
		}
		if (g < 0) throw new IllegalStateException("No graphics queue that can present");
		twoGraphicsQueues = q.get(g).queueCount() > 1;
		if (c < 0) c = g;
		if (t < 0) t = c;
		return new int[]{g, c, t};
	}

	private boolean meshFeature(MemoryStack stack) {
		VkPhysicalDeviceMeshShaderFeaturesEXT m = VkPhysicalDeviceMeshShaderFeaturesEXT.calloc(stack).sType$Default();
		vkGetPhysicalDeviceFeatures2(physical, VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(m.address()));
		return m.meshShader() && m.taskShader();
	}

	private VkDevice createDevice(MemoryStack stack, VkPhysicalDeviceFeatures have) {
		Set<Integer> fams = new HashSet<>();
		fams.add(graphicsFamily);
		fams.add(computeFamily);
		fams.add(transferFamily);
		VkDeviceQueueCreateInfo.Buffer qs = VkDeviceQueueCreateInfo.calloc(fams.size(), stack);
		int i = 0;
		for (int f : fams) {
			boolean two = f == graphicsFamily && twoGraphicsQueues;
			qs.get(i++).sType$Default().queueFamilyIndex(f).pQueuePriorities(two ? stack.floats(1f, 1f) : stack.floats(1f));
		}

		PointerBuffer exts = stack.mallocPointer(8);
		exts.put(stack.UTF8(KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME));
		if (meshShaders) exts.put(stack.UTF8(EXTMeshShader.VK_EXT_MESH_SHADER_EXTENSION_NAME));
		if (memoryBudget) exts.put(stack.UTF8(EXTMemoryBudget.VK_EXT_MEMORY_BUDGET_EXTENSION_NAME));
		if (pushDescriptors) exts.put(stack.UTF8(KHRPushDescriptor.VK_KHR_PUSH_DESCRIPTOR_EXTENSION_NAME));
		exts.flip();

		VkPhysicalDeviceFeatures2 f2 = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default();
		f2.features().multiDrawIndirect(true).drawIndirectFirstInstance(have.drawIndirectFirstInstance())
				.samplerAnisotropy(have.samplerAnisotropy()).fillModeNonSolid(have.fillModeNonSolid())
				.logicOp(have.logicOp()).independentBlend(have.independentBlend()).wideLines(have.wideLines())
				.shaderInt64(have.shaderInt64()).depthClamp(have.depthClamp());
		f2.pNext(VkPhysicalDeviceVulkan11Features.calloc(stack).sType$Default().shaderDrawParameters(true));
		f2.pNext(VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default()
				.timelineSemaphore(true).bufferDeviceAddress(true).drawIndirectCount(true).hostQueryReset(true)
				.descriptorIndexing(true).runtimeDescriptorArray(true).descriptorBindingPartiallyBound(true)
				.shaderSampledImageArrayNonUniformIndexing(true).descriptorBindingSampledImageUpdateAfterBind(true)
				.descriptorBindingUpdateUnusedWhilePending(true).scalarBlockLayout(true));
		f2.pNext(VkPhysicalDeviceVulkan13Features.calloc(stack).sType$Default()
				.dynamicRendering(true).synchronization2(true).maintenance4(true).shaderDemoteToHelperInvocation(true));
		if (meshShaders) f2.pNext(VkPhysicalDeviceMeshShaderFeaturesEXT.calloc(stack).sType$Default().taskShader(true).meshShader(true));

		VkDeviceCreateInfo ci = VkDeviceCreateInfo.calloc(stack).sType$Default().pNext(f2.address()).pQueueCreateInfos(qs).ppEnabledExtensionNames(exts);
		PointerBuffer pp = stack.mallocPointer(1);
		check(vkCreateDevice(physical, ci, null, pp), "vkCreateDevice");
		return new VkDevice(pp.get(0), physical, ci, VK_API_VERSION_1_3);
	}

	private VkQueue queue(MemoryStack stack, int family, int index) {
		PointerBuffer pp = stack.mallocPointer(1);
		vkGetDeviceQueue(device, family, index, pp);
		return new VkQueue(pp.get(0), device);
	}

	public void destroy() {
		vkDestroyDevice(device, null);
		if (messenger != 0) vkDestroyDebugUtilsMessengerEXT(instance, messenger, null);
		vkDestroyInstance(instance, null);
	}
}
