package dev.vesuvian.backend;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.platform.DestFactor;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.SourceFactor;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.vesuvian.Vesuvian;
import dev.vesuvian.shaderpack.IdMaps;
import dev.vesuvian.shaderpack.PackGlsl;
import dev.vesuvian.shaderpack.PackUniforms;
import dev.vesuvian.shaderpack.ProgramGlsl;
import dev.vesuvian.shaderpack.ShaderPack;
import dev.vesuvian.shaderpack.SpirvCache;
import dev.vesuvian.vk.Gfx;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_fragment_shader;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_vertex_shader;
import static org.lwjgl.vulkan.KHRPushDescriptor.vkCmdPushDescriptorSetKHR;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.*;

public final class PackRenderer {
	public enum Phase {
		NONE, SKY, TERRAIN, ENTITIES, TRANSLUCENT, PARTICLES, CLOUDS, WEATHER, DEBUG, HAND, SHADOW
	}

	public record Draw(PackPipeline pipeline, VkTextureView[] colors, @Nullable VkTextureView depth, Program program) {
	}

	public static final Draw SKIP = new Draw(null, null, null, null);
	private static PackRenderer current;

	public static @Nullable PackRenderer get() {
		return current;
	}

	public static boolean on() {
		return current != null;
	}

	final VkGpuDevice device;
	final Gfx gfx;
	final VkEncoder enc;
	public final ShaderPack pack;
	public final IdMaps ids;
	public final PackUniforms uniforms;
	public final boolean separateAo, oldLighting;
	private String dimension = "", dir;
	public Phase phase = Phase.NONE;
	private boolean inLevel;
	private int width, height;
	private final Target[] colortex = new Target[16];
	private final Map<String, String> consts = new HashMap<>();
	private final Map<String, Program> programs = new HashMap<>();
	private final Map<String, Program> byFile = new HashMap<>();
	private final List<Program> deferred = new ArrayList<>(), composite = new ArrayList<>();
	private Program finalPass, shadowProgram;
	private VkTexture depth1, depth2, shadow0, shadow1, shadowColor0, shadowColor1, noise, normals, specular, black;
	private VkTextureView depth1View, depth2View, shadow0View, shadow1View, shadowColor0View, shadowColor1View, noiseView, normalsView, specularView, blackView;
	private final Map<String, VkTextureView> custom = new HashMap<>();
	private final List<VkTexture> owned = new ArrayList<>();
	private long linearClamp, nearestClamp, linearRepeat, nearestRepeat, compareLinear, compareNearest, linearMipClamp;
	public long atlasSampler;
	private boolean waterShadow;
	private long frame;
	public String error;

	public final class Program {
		final String name;
		final ProgramGlsl glsl;
		final boolean shadow, screen;
		final byte[] fragment;
		final Map<Object, PackPipeline> pipelines = new HashMap<>();
		final List<Integer> drawBuffers;
		final List<Integer> mipped = new ArrayList<>(), keep = new ArrayList<>(), extraFlips = new ArrayList<>();
		int alphaFunc = -1;
		float alphaRef;
		int[] blend;
		boolean blendOff;
		final Map<Integer, int[]> bufferBlend = new HashMap<>();
		final Map<Integer, Boolean> bufferBlendOff = new HashMap<>();
		private final long[] ubo = new long[Phase.values().length];
		private final long[] uboFrames = new long[Phase.values().length];

		Program(String name, ProgramGlsl glsl, boolean shadow, boolean screen) throws SpirvCache.CompileException {
			this.name = name;
			this.glsl = glsl;
			this.shadow = shadow;
			this.screen = screen;
			ByteBuffer f = device.spirv.compile(glsl.fragmentSource(), shaderc_glsl_fragment_shader, name + ".fsh");
			fragment = new byte[f.remaining()];
			f.get(fragment);
			MemoryUtil.memFree(f);
			drawBuffers = new ArrayList<>(glsl.drawBuffers);
			if (drawBuffers.size() > 8) drawBuffers.subList(8, drawBuffers.size()).clear();
			for (Map.Entry<String, String> e : glsl.consts.entrySet()) {
				if (!e.getKey().endsWith("MipmapEnabled") || !e.getValue().trim().equals("true")) continue;
				int idx = bufferIndex(e.getKey().substring(0, e.getKey().length() - "MipmapEnabled".length()));
				if (idx >= 0 && !mipped.contains(idx)) mipped.add(idx);
			}
			String prefix = "flip." + name + ".";
			for (Map.Entry<String, String> e : pack.props.entrySet()) {
				if (!e.getKey().startsWith(prefix)) continue;
				int idx = bufferIndex(e.getKey().substring(prefix.length()));
				if (idx < 0) continue;
				String v = e.getValue().trim();
				if (v.equals("false") && drawBuffers.contains(idx)) keep.add(idx);
				else if (v.equals("true") && !drawBuffers.contains(idx)) extraFlips.add(idx);
			}
			java.util.Arrays.fill(uboFrames, -1);
			String a = pack.props.get("alphaTest." + name);
			if (a != null) {
				String[] p = a.trim().split("\\s+");
				if (p[0].equalsIgnoreCase("off") || p[0].equalsIgnoreCase("false")) alphaFunc = 0;
				else if (p.length >= 2) {
					alphaFunc = switch (p[0].toUpperCase().replace("GL_", "")) {
						case "GREATER" -> 1;
						case "GEQUAL" -> 2;
						case "LESS" -> 3;
						case "LEQUAL" -> 4;
						case "EQUAL" -> 5;
						case "NOTEQUAL" -> 6;
						case "NEVER" -> 7;
						default -> 0;
					};
					try {
						alphaRef = Float.parseFloat(p[1]);
					} catch (NumberFormatException e) {
						alphaFunc = -1;
					}
				}
			}
			String b = pack.props.get("blend." + name);
			if (b != null) {
				if (b.trim().equalsIgnoreCase("off")) blendOff = true;
				else blend = blend(b);
			}
			for (Map.Entry<String, String> e : pack.props.entrySet()) {
				if (!e.getKey().startsWith("blend." + name + ".")) continue;
				int idx = bufferIndex(e.getKey().substring(("blend." + name + ".").length()));
				if (idx < 0) continue;
				if (e.getValue().trim().equalsIgnoreCase("off")) bufferBlendOff.put(idx, true);
				else {
					int[] bb = blend(e.getValue());
					if (bb != null) bufferBlend.put(idx, bb);
				}
			}
		}

		ByteBuffer vertex(ProgramGlsl.Wrapper w, List<ProgramGlsl.Attr> attrs) throws SpirvCache.CompileException {
			return vertex(w, attrs, false);
		}

		ByteBuffer vertex(ProgramGlsl.Wrapper w, List<ProgramGlsl.Attr> attrs, boolean instanced) throws SpirvCache.CompileException {
			return device.spirv.compile(glsl.vertexSource(w, attrs, instanced), shaderc_glsl_vertex_shader, name + (instanced ? ".instanced.vsh" : ".vsh"));
		}

		long uniforms(boolean shadowView) {
			int p = phase.ordinal();
			if (uboFrames[p] == frame) return ubo[p];
			int size = glsl.uniformSize;
			long off = gfx.staging.allocate(size, Math.max(256, gfx.ctx.uniformAlignment));
			long addr = gfx.staging.pointer(off);
			MemoryUtil.memSet(addr, 0, size);
			float depthScale = phase == Phase.HAND ? 0.125f : 1f;
			for (ProgramGlsl.Member m : glsl.members) uniforms.write(m, addr + m.offset(), shadowView, depthScale);
			ubo[p] = off;
			uboFrames[p] = frame;
			return off;
		}
	}

	private static final class Target {
		int format = VK_FORMAT_R8G8B8A8_UNORM;
		boolean clear = true, mipmap;
		float[] clearColor;
		final VkTexture[] tex = new VkTexture[2];
		final VkTextureView[] view = new VkTextureView[2];
		VkTexture snap;
		VkTextureView snapView;
		long snapStamp = -1;
		int main;

		VkTextureView main() {
			return view[main];
		}

		VkTextureView alt() {
			return view[main ^ 1];
		}
	}

	private PackRenderer(VkGpuDevice device, ShaderPack pack) {
		this.device = device;
		this.gfx = device.gfx;
		this.enc = device.encoder;
		this.pack = pack;
		this.ids = IdMaps.load(pack);
		this.uniforms = new PackUniforms(pack, ids);
		this.separateAo = "true".equals(pack.props.get("separateAo"));
		this.oldLighting = "true".equals(pack.props.get("oldLighting"));
		createSamplers();
		black = small("pack black", 0xFF000000);
		blackView = new VkTextureView(black, 0, 1);
		normals = small("pack normals", 0xFFFF7F7F);
		normalsView = new VkTextureView(normals, 0, 1);
		specular = small("pack specular", 0);
		specularView = new VkTextureView(specular, 0, 1);
	}

	public static void enable(VkGpuDevice device, Path file, Map<String, String> settings) {
		disable();
		try {
			ShaderPack p = ShaderPack.load(file, settings, ShaderPack.standardMacros(device.getVendor()));
			current = new PackRenderer(device, p);
			Vesuvian.LOG.info("Shader pack {} loaded ({} options, {} block states, {} items, {} entities mapped; oak leaves {}, short grass {})", p.id,
					p.options.options.size(), current.ids.blocks.size(), current.ids.items.size(), current.ids.entities.size(),
					current.ids.blocks.getInt(net.minecraft.world.level.block.Blocks.OAK_LEAVES.defaultBlockState()),
					current.ids.blocks.getInt(net.minecraft.world.level.block.Blocks.SHORT_GRASS.defaultBlockState()));
		} catch (IOException | RuntimeException e) {
			Vesuvian.LOG.error("Could not load shader pack {}", file.getFileName(), e);
		}
	}

	private static String synced = "";

	public static void reload() {
		synced = null;
	}

	public static void sync(VkGpuDevice device) {
		String want = dev.vesuvian.config.VesuvianConfig.get().shaderPack;
		if (want == null) want = "";
		if (want.equals(synced)) return;
		synced = want;
		if (want.isEmpty()) disable();
		else {
			Path dir = net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve("shaderpacks");
			enable(device, dir.resolve(want), settings(dir.resolve(want + ".txt")));
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.levelRenderer != null && mc.level != null) mc.levelRenderer.allChanged();
	}

	public static Map<String, String> settings(Path file) {
		Map<String, String> m = new HashMap<>();
		try {
			if (java.nio.file.Files.isRegularFile(file)) {
				for (String l : java.nio.file.Files.readAllLines(file)) {
					int eq = l.indexOf('=');
					if (eq > 0 && !l.startsWith("#")) m.put(l.substring(0, eq).trim(), l.substring(eq + 1).trim());
				}
			}
		} catch (IOException ignored) {
		}
		return m;
	}

	public static void disable() {
		if (current == null) return;
		current.destroy();
		current = null;
	}

	private VkTexture small(String label, int abgr) {
		VkTexture t = new VkTexture(gfx, label, VK_FORMAT_R8G8B8A8_UNORM, false, 1, 1, 1, 1);
		owned.add(t);
		ByteBuffer px = MemoryUtil.memAlloc(4).putInt(0, abgr);
		enc.writeToTexture(t, px, NativeImage.Format.RGBA, 0, 0, 0, 0, 1, 1);
		MemoryUtil.memFree(px);
		return t;
	}

	private void createNoise() {
		String path = pack.props.get("texture.noise");
		VkTextureView v = path == null ? null : loadTexture(path.trim());
		if (v != null) {
			noiseView = v;
			return;
		}
		int size = 256;
		try {
			String r = consts.get("noiseTextureResolution");
			if (r != null) size = (int) Double.parseDouble(r.replaceAll("[fF]$", ""));
		} catch (NumberFormatException ignored) {
		}
		noise = new VkTexture(gfx, "pack noise", VK_FORMAT_R8G8B8A8_UNORM, false, size, size, 1, 1);
		owned.add(noise);
		ByteBuffer px = MemoryUtil.memAlloc(size * size * 4);
		Random rnd = new Random(0);
		for (int i = 0; i < size * size; i++) px.putInt(i * 4, rnd.nextInt() | 0xFF000000);
		enc.writeToTexture(noise, px, NativeImage.Format.RGBA, 0, 0, 0, 0, size, size);
		MemoryUtil.memFree(px);
		noiseView = new VkTextureView(noise, 0, 1);
	}

	private @Nullable VkTextureView loadTexture(String path) {
		VkTextureView have = custom.get(path);
		if (have != null) return have;
		try {
			byte[] data;
			if (path.startsWith("minecraft:") || path.contains(":") && !path.startsWith("/")) {
				var res = Minecraft.getInstance().getResourceManager().getResource(Identifier.parse(path));
				if (res.isEmpty()) return null;
				try (var in = res.get().open()) {
					data = in.readAllBytes();
				}
			} else {
				String p = path.startsWith("/") ? "shaders" + path : "shaders/" + path;
				data = pack.files.bytes(p);
				if (data == null) data = pack.files.bytes(dir + "/" + path);
			}
			if (data == null) return null;
			NativeImage img = NativeImage.read(new ByteArrayInputStream(data));
			VkTexture t = new VkTexture(gfx, "pack " + path, VK_FORMAT_R8G8B8A8_UNORM, false, img.getWidth(), img.getHeight(), 1, 1);
			owned.add(t);
			enc.writeToTexture(t, img);
			img.close();
			VkTextureView v = new VkTextureView(t, 0, 1);
			custom.put(path, v);
			return v;
		} catch (IOException | RuntimeException e) {
			Vesuvian.LOG.warn("Shader pack texture {} could not be loaded: {}", path, e.toString());
			return null;
		}
	}

	private long sampler(int filter, int mode, boolean compare, boolean mips) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkSamplerCreateInfo ci = VkSamplerCreateInfo.calloc(stack).sType$Default().minFilter(filter).magFilter(filter)
					.mipmapMode(filter == VK_FILTER_LINEAR ? VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST)
					.addressModeU(mode).addressModeV(mode).addressModeW(mode).minLod(0).maxLod(mips ? VK_LOD_CLAMP_NONE : 0);
			if (compare) ci.compareEnable(true).compareOp(VK_COMPARE_OP_LESS_OR_EQUAL);
			var lp = stack.mallocLong(1);
			check(vkCreateSampler(gfx.ctx.device, ci, null, lp), "vkCreateSampler");
			return lp.get(0);
		}
	}

	private void createSamplers() {
		linearClamp = sampler(VK_FILTER_LINEAR, VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, false, false);
		linearMipClamp = sampler(VK_FILTER_LINEAR, VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, false, true);
		nearestClamp = sampler(VK_FILTER_NEAREST, VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, false, false);
		linearRepeat = sampler(VK_FILTER_LINEAR, VK_SAMPLER_ADDRESS_MODE_REPEAT, false, true);
		nearestRepeat = sampler(VK_FILTER_NEAREST, VK_SAMPLER_ADDRESS_MODE_REPEAT, false, false);
		compareLinear = sampler(VK_FILTER_LINEAR, VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, true, false);
		compareNearest = sampler(VK_FILTER_NEAREST, VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, true, false);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkSamplerCreateInfo ci = VkSamplerCreateInfo.calloc(stack).sType$Default().minFilter(VK_FILTER_NEAREST).magFilter(VK_FILTER_NEAREST)
					.mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR).addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
					.addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).minLod(0).maxLod(VK_LOD_CLAMP_NONE);
			var lp = stack.mallocLong(1);
			check(vkCreateSampler(gfx.ctx.device, ci, null, lp), "vkCreateSampler");
			atlasSampler = lp.get(0);
		}
	}

	private static int[] blend(String s) {
		String[] p = s.trim().split("\\s+");
		if (p.length < 4) return null;
		int[] r = new int[4];
		for (int i = 0; i < 4; i++) {
			r[i] = switch (p[i].toUpperCase().replace("GL_", "")) {
				case "ZERO" -> VK_BLEND_FACTOR_ZERO;
				case "ONE" -> VK_BLEND_FACTOR_ONE;
				case "SRC_COLOR" -> VK_BLEND_FACTOR_SRC_COLOR;
				case "ONE_MINUS_SRC_COLOR" -> VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
				case "DST_COLOR" -> VK_BLEND_FACTOR_DST_COLOR;
				case "ONE_MINUS_DST_COLOR" -> VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR;
				case "SRC_ALPHA" -> VK_BLEND_FACTOR_SRC_ALPHA;
				case "ONE_MINUS_SRC_ALPHA" -> VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
				case "DST_ALPHA" -> VK_BLEND_FACTOR_DST_ALPHA;
				case "ONE_MINUS_DST_ALPHA" -> VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
				case "SRC_ALPHA_SATURATE" -> VK_BLEND_FACTOR_SRC_ALPHA_SATURATE;
				default -> -1;
			};
			if (r[i] < 0) return null;
		}
		return r;
	}

	static int bufferIndex(String n) {
		return switch (n) {
			case "gcolor" -> 0;
			case "gdepth" -> 1;
			case "gnormal" -> 2;
			case "composite" -> 3;
			case "gaux1" -> 4;
			case "gaux2" -> 5;
			case "gaux3" -> 6;
			case "gaux4" -> 7;
			default -> {
				if (n.startsWith("colortex")) {
					try {
						yield Integer.parseInt(n.substring(8));
					} catch (NumberFormatException e) {
						yield -1;
					}
				}
				yield -1;
			}
		};
	}

	private void load(String dim) {
		dimension = dim;
		dir = pack.dimensionDir(dim);
		for (Program p : byFile.values()) for (PackPipeline pp : p.pipelines.values()) pp.destroy();
		programs.clear();
		byFile.clear();
		deferred.clear();
		composite.clear();
		finalPass = shadowProgram = null;
		consts.clear();
		error = null;
		long t0 = System.nanoTime();
		int failed = 0;
		for (String g : ShaderPack.GBUFFERS) if (gbuffer("gbuffers_" + g) == null && pack.program(dir, "gbuffers_" + g) != null) failed++;
		shadowProgram = compile(pack.program(dir, "shadow"), true, false);
		for (String n : pack.passes(dir, "deferred")) add(deferred, compile(pack.exact(dir, n), false, true));
		for (String n : pack.passes(dir, "composite")) add(composite, compile(pack.exact(dir, n), false, true));
		finalPass = compile(pack.exact(dir, "final"), false, true);
		if (finalPass == null) finalPass = builtinFinal();
		for (Program p : byFile.values()) consts.putAll(p.glsl.consts);
		waterShadow = false;
		for (Program p : byFile.values()) if (p.glsl.samplers.containsKey("watershadow")) waterShadow = true;
		applyConsts();
		if (noiseView != null) {
			if (noise != null) {
				noiseView.close();
				noise.close();
				owned.remove(noise);
				noise = null;
			}
			noiseView = null;
		}
		createNoise();
		for (Program p : byFile.values()) {
			if (p == null) continue;
			for (ProgramGlsl.Sampler sm : p.glsl.samplers.values()) {
				String c = canonical(sm.name(), sm.type(), p);
				if (c.startsWith("custom:")) loadTexture(c.substring(7).replace("|cmp", ""));
			}
		}
		Vesuvian.LOG.info("Shader pack {} [{}]: {} programs in {} ms{}", pack.id, dir, byFile.size(), (System.nanoTime() - t0) / 1_000_000,
				error == null ? "" : ", errors: " + error);
		releaseTargets();
	}

	private static void add(List<Program> list, Program p) {
		if (p != null) list.add(p);
	}

	private Program builtinFinal() {
		try {
			ProgramGlsl g = pack.translateSource("vsv_final", "#version 120\nvarying vec2 tc;\nvoid main() { gl_Position = ftransform(); tc = gl_MultiTexCoord0.xy; }\n",
					"#version 120\nuniform sampler2D colortex0;\nvarying vec2 tc;\nvoid main() { gl_FragData[0] = texture2D(colortex0, tc); }\n", device.spirv);
			return new Program("vsv_final", g, false, true);
		} catch (Exception e) {
			Vesuvian.LOG.error("Built-in final pass failed", e);
			return null;
		}
	}

	private @Nullable Program compile(ShaderPack.Files f, boolean shadow, boolean screen) {
		if (f == null) return null;
		String key = f.vertex() + "|" + f.fragment() + "|" + shadow + screen;
		if (byFile.containsKey(key)) return byFile.get(key);
		try {
			ProgramGlsl g = pack.translate(f, device.spirv);
			Program p = new Program(f.name(), g, shadow, screen);
			byFile.put(key, p);
			return p;
		} catch (PackGlsl.TranslateException | SpirvCache.CompileException | RuntimeException e) {
			String msg = e.getMessage() == null ? e.toString() : e.getMessage().split("\n")[0];
			Vesuvian.LOG.error("Shader pack program {} failed: {}", f.name(), msg);
			error = (error == null ? "" : error + "; ") + f.name();
			byFile.put(key, null);
			return null;
		}
	}

	private @Nullable Program gbuffer(String name) {
		if (programs.containsKey(name)) return programs.get(name);
		Program p = compile(pack.program(dir, name), false, false);
		programs.put(name, p);
		return p;
	}

	private void applyConsts() {
		uniforms.shadowDistance = (float) num("shadowDistance", 160);
		uniforms.sunPathRotation = (float) num("sunPathRotation", 0);
		uniforms.shadowInterval = (float) num("shadowIntervalSize", 2);
		uniforms.shadowResolution = (int) num("shadowMapResolution", 1024);
		uniforms.wetnessHalflife = (float) num("wetnessHalflife", num("wetnessHalfLife", 600));
		uniforms.drynessHalflife = (float) num("drynessHalflife", num("drynessHalfLife", 200));
		uniforms.eyeHalflife = (float) num("eyeBrightnessHalflife", 10);
		uniforms.centerHalflife = (float) num("centerDepthHalflife", num("centerDepthSmoothHalflife", 1));
	}

	private double num(String k, double def) {
		String v = consts.get(k);
		if (v == null) return def;
		try {
			return Double.parseDouble(v.trim().replaceAll("[fF]$", ""));
		} catch (NumberFormatException e) {
			return def;
		}
	}

	private Target target(int i) {
		Target t = colortex[i];
		if (t != null && t.tex[0] != null) return t;
		if (t == null) t = colortex[i] = new Target();
		String[] names = i < 8 ? new String[]{"colortex" + i, new String[]{"gcolor", "gdepth", "gnormal", "composite", "gaux1", "gaux2", "gaux3", "gaux4"}[i]} : new String[]{"colortex" + i};
		for (String n : names) {
			String f = consts.get(n + "Format");
			if (f != null) t.format = format(f.trim());
			String c = consts.get(n + "Clear");
			if (c != null) t.clear = !c.trim().equals("false");
			String cc = consts.get(n + "ClearColor");
			if (cc != null) t.clearColor = vec4(cc);
			String m = consts.get(n + "MipmapEnabled");
			if (m != null) t.mipmap = m.trim().equals("true");
		}
		String old = consts.get("old:" + (i < 4 ? new String[]{"GCOLOR", "GDEPTH", "GNORMAL", "COMPOSITE"}[i] : i < 8 ? "GAUX" + (i - 3) : "COLORTEX" + i) + "FORMAT");
		if (old != null) t.format = format(old);
		if (t.clearColor == null) t.clearColor = i == 1 ? new float[]{1, 1, 1, 1} : new float[]{0, 0, 0, 0};
		for (int k = 0; k < 2; k++) {
			t.tex[k] = new VkTexture(gfx, "colortex" + i + (k == 0 ? "a" : "b"), t.format, false, width, height, t.mipmap ? 32 : 1, 1);
			t.view[k] = new VkTextureView(t.tex[k], 0, t.tex[k].realMips);
			float[] cc = t.clearColor;
			t.tex[k].deferClear(cc[0], cc[1], cc[2], cc[3]);
		}
		t.main = 0;
		return t;
	}

	private static float[] vec4(String s) {
		String[] p = s.replaceAll("[^0-9.eE+\\-,]", " ").trim().split("[\\s,]+");
		float[] r = new float[4];
		for (int i = 0; i < 4; i++) {
			try {
				r[i] = p.length == 0 || p[0].isEmpty() ? 0 : Float.parseFloat(p[Math.min(i, p.length - 1)]);
			} catch (NumberFormatException e) {
				r[i] = 0;
			}
		}
		return r;
	}

	static int format(String f) {
		return switch (f.toUpperCase()) {
			case "R8" -> VK_FORMAT_R8_UNORM;
			case "RG8" -> VK_FORMAT_R8G8_UNORM;
			case "RGB8", "RGBA8", "R3_G3_B2", "RGB5_A1", "RGBA4" -> VK_FORMAT_R8G8B8A8_UNORM;
			case "R8_SNORM" -> VK_FORMAT_R8_SNORM;
			case "RG8_SNORM" -> VK_FORMAT_R8G8_SNORM;
			case "RGB8_SNORM", "RGBA8_SNORM" -> VK_FORMAT_R8G8B8A8_SNORM;
			case "R16" -> VK_FORMAT_R16_UNORM;
			case "RG16" -> VK_FORMAT_R16G16_UNORM;
			case "RGB16", "RGBA16" -> VK_FORMAT_R16G16B16A16_UNORM;
			case "R16_SNORM" -> VK_FORMAT_R16_SNORM;
			case "RG16_SNORM" -> VK_FORMAT_R16G16_SNORM;
			case "RGB16_SNORM", "RGBA16_SNORM" -> VK_FORMAT_R16G16B16A16_SNORM;
			case "R16F" -> VK_FORMAT_R16_SFLOAT;
			case "RG16F" -> VK_FORMAT_R16G16_SFLOAT;
			case "RGB16F", "RGBA16F", "RGB9_E5" -> VK_FORMAT_R16G16B16A16_SFLOAT;
			case "R32F" -> VK_FORMAT_R32_SFLOAT;
			case "RG32F" -> VK_FORMAT_R32G32_SFLOAT;
			case "RGB32F", "RGBA32F" -> VK_FORMAT_R32G32B32A32_SFLOAT;
			case "R11F_G11F_B10F" -> VK_FORMAT_B10G11R11_UFLOAT_PACK32;
			case "RGB10_A2" -> VK_FORMAT_A2B10G10R10_UNORM_PACK32;
			case "R8I" -> VK_FORMAT_R8_SINT;
			case "RG8I" -> VK_FORMAT_R8G8_SINT;
			case "RGB8I", "RGBA8I" -> VK_FORMAT_R8G8B8A8_SINT;
			case "R8UI" -> VK_FORMAT_R8_UINT;
			case "RG8UI" -> VK_FORMAT_R8G8_UINT;
			case "RGB8UI", "RGBA8UI" -> VK_FORMAT_R8G8B8A8_UINT;
			case "R16I" -> VK_FORMAT_R16_SINT;
			case "RG16I" -> VK_FORMAT_R16G16_SINT;
			case "RGB16I", "RGBA16I" -> VK_FORMAT_R16G16B16A16_SINT;
			case "R16UI" -> VK_FORMAT_R16_UINT;
			case "RG16UI" -> VK_FORMAT_R16G16_UINT;
			case "RGB16UI", "RGBA16UI" -> VK_FORMAT_R16G16B16A16_UINT;
			case "R32I" -> VK_FORMAT_R32_SINT;
			case "RG32I" -> VK_FORMAT_R32G32_SINT;
			case "RGB32I", "RGBA32I" -> VK_FORMAT_R32G32B32A32_SINT;
			case "R32UI" -> VK_FORMAT_R32_UINT;
			case "RG32UI" -> VK_FORMAT_R32G32_UINT;
			case "RGB32UI", "RGBA32UI" -> VK_FORMAT_R32G32B32A32_UINT;
			default -> VK_FORMAT_R8G8B8A8_UNORM;
		};
	}

	private void releaseTargets() {
		for (Target t : colortex) {
			if (t == null) continue;
			if (t.snapView != null) t.snapView.close();
			if (t.snap != null) t.snap.close();
			t.snap = null;
			t.snapView = null;
			for (int k = 0; k < 2; k++) {
				if (t.view[k] != null) t.view[k].close();
				if (t.tex[k] != null) t.tex[k].close();
				t.view[k] = null;
				t.tex[k] = null;
			}
		}
		java.util.Arrays.fill(colortex, null);
		for (VkTextureView v : new VkTextureView[]{depth1View, depth2View, shadow0View, shadow1View, shadowColor0View, shadowColor1View}) if (v != null) v.close();
		for (VkTexture t : new VkTexture[]{depth1, depth2, shadow0, shadow1, shadowColor0, shadowColor1}) if (t != null) t.close();
		depth1 = depth2 = shadow0 = shadow1 = shadowColor0 = shadowColor1 = null;
		depth1View = depth2View = shadow0View = shadow1View = shadowColor0View = shadowColor1View = null;
	}

	private void ensureSize(int w, int h) {
		if (w == width && h == height && depth1 != null) return;
		releaseTargets();
		width = w;
		height = h;
		depth1 = new VkTexture(gfx, "depthtex1", VK_FORMAT_D32_SFLOAT, true, w, h, 1, 1);
		depth1View = new VkTextureView(depth1, 0, 1);
		depth2 = new VkTexture(gfx, "depthtex2", VK_FORMAT_D32_SFLOAT, true, w, h, 1, 1);
		depth2View = new VkTextureView(depth2, 0, 1);
		int s = Math.clamp(uniforms.shadowResolution, 16, 8192);
		shadow0 = new VkTexture(gfx, "shadowtex0", VK_FORMAT_D32_SFLOAT, true, s, s, 1, 1);
		shadow0View = new VkTextureView(shadow0, 0, 1);
		shadow1 = new VkTexture(gfx, "shadowtex1", VK_FORMAT_D32_SFLOAT, true, s, s, 1, 1);
		shadow1View = new VkTextureView(shadow1, 0, 1);
		int f0 = format(consts.getOrDefault("shadowcolor0Format", consts.getOrDefault("shadowcolorFormat", "RGBA8")));
		int f1 = format(consts.getOrDefault("shadowcolor1Format", "RGBA8"));
		shadowColor0 = new VkTexture(gfx, "shadowcolor0", f0, false, s, s, 1, 1);
		shadowColor0View = new VkTextureView(shadowColor0, 0, 1);
		shadowColor1 = new VkTexture(gfx, "shadowcolor1", f1, false, s, s, 1, 1);
		shadowColor1View = new VkTextureView(shadowColor1, 0, 1);
		shadow0.deferClear(0, 1.0);
		shadow1.deferClear(0, 1.0);
		shadowColor0.deferClear(1, 1, 1, 1);
		shadowColor1.deferClear(1, 1, 1, 1);
		depth1.deferClear(0, 1.0);
		depth2.deferClear(0, 1.0);
	}

	public void beginLevel(Camera camera, Matrix4fc view, Matrix4fc proj, Vector4f fogColor, GpuBufferSlice worldFog, float partial) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) return;
		String dim = mc.level.dimension().identifier().toString();
		if (!dim.equals(dimension)) load(dim);
		var main = mc.getMainRenderTarget();
		ensureSize(main.width, main.height);
		frame++;
		GpuBufferSlice fog = worldFog;
		if (fog != null && ((VkGpuBuffer) fog.buffer()).mapped() != 0) {
			long a = ((VkGpuBuffer) fog.buffer()).mapped() + fog.offset();
			uniforms.fogParams.set(1f, MemoryUtil.memGetFloat(a + 16), MemoryUtil.memGetFloat(a + 20), 0);
		}
		uniforms.renderStage = 0;
		uniforms.update(camera, view, proj, fogColor, partial, width, height);
		for (int i = 0; i < 16; i++) {
			Target t = colortex[i];
			if (t == null || t.tex[0] == null) continue;
			if (t.clear) {
				float[] c = i == 0 ? new float[]{fogColor.x, fogColor.y, fogColor.z, 1} : t.clearColor;
				if (i == 0 && consts.containsKey("colortex0ClearColor")) c = t.clearColor;
				if (i == 0 && consts.containsKey("gcolorClearColor")) c = t.clearColor;
				t.tex[t.main].deferClear(c[0], c[1], c[2], c[3]);
			}
		}
		inLevel = true;
		deferredDone = false;
		phase = Phase.SKY;
		dumping = PackDump.request;
		PackDump.request = null;
		dumpStep = 0;
	}

	public boolean inLevel() {
		return inLevel;
	}

	public void setPhase(Phase p) {
		phase = p;
		uniforms.renderStage = switch (p) {
			case SKY -> 1;
			case TERRAIN -> 8;
			case ENTITIES -> 11;
			case TRANSLUCENT -> 17;
			case PARTICLES -> 19;
			case CLOUDS -> 20;
			case WEATHER -> 21;
			case DEBUG -> 15;
			case HAND -> 16;
			default -> 0;
		};
	}

	private String programFor(RenderPipeline rp, @Nullable VkTextureView tex0) {
		String id = rp.getLocation().getPath();
		if (id.startsWith("pipeline/")) id = id.substring(9);
		boolean translucent = rp.getBlendFunction().isPresent();
		return switch (phase) {
			case SKY -> switch (id) {
				case "celestial", "end_sky" -> "gbuffers_skytextured";
				default -> "gbuffers_skybasic";
			};
			case PARTICLES -> translucent ? "gbuffers_particles_translucent" : "gbuffers_particles";
			case CLOUDS -> "gbuffers_clouds";
			case WEATHER -> id.startsWith("weather") ? "gbuffers_weather" : "gbuffers_textured_lit";
			case HAND -> id.equals("glint") ? "gbuffers_armor_glint" : translucent ? "gbuffers_hand_water" : "gbuffers_hand";
			default -> switch (id) {
				case "glint" -> "gbuffers_armor_glint";
				case "eyes" -> "gbuffers_spidereyes";
				case "beacon_beam_opaque", "beacon_beam_translucent" -> "gbuffers_beaconbeam";
				case "lightning", "dragon_rays", "dragon_rays_depth" -> "gbuffers_lightning";
				case "crumbling" -> "gbuffers_damagedblock";
				case "end_portal", "end_gateway" -> "gbuffers_block";
				case "lines", "lines_translucent", "secondary_block_outline" -> "gbuffers_line";
				case "leash", "debug_points", "debug_filled_box", "debug_quads", "debug_triangle_fan" -> "gbuffers_basic";
				case "world_border" -> "gbuffers_textured_lit";
				case "opaque_particle", "translucent_particle" -> translucent ? "gbuffers_particles_translucent" : "gbuffers_particles";
				case "weather_depth_write", "weather_no_depth_write" -> "gbuffers_weather";
				case "clouds", "flat_clouds" -> "gbuffers_clouds";
				case "sky", "stars", "sunrise_sunset" -> "gbuffers_skybasic";
				case "celestial", "end_sky" -> "gbuffers_skytextured";
				case "solid_block", "cutout_block", "translucent_moving_block", "tripwire_block" -> translucent ? "gbuffers_block_translucent" : "gbuffers_block";
				default -> {
					if (id.startsWith("entity") || id.startsWith("armor") || id.startsWith("item_entity") || id.startsWith("text") || id.equals("breeze_wind")
							|| id.equals("energy_swirl") || id.equals("dragon_explosion_alpha")) {
						boolean blockSheet = tex0 != null && blockEntitySheet(tex0);
						yield blockSheet ? (translucent ? "gbuffers_block_translucent" : "gbuffers_block") : translucent ? "gbuffers_entities_translucent" : "gbuffers_entities";
					}
					yield "gbuffers_textured_lit";
				}
			};
		};
	}

	private final IdentityHashMap<VkTexture, Boolean> sheets = new IdentityHashMap<>();

	private boolean blockEntitySheet(VkTextureView v) {
		Boolean b = sheets.get(v.tex);
		if (b != null) return b;
		String l = v.tex.getLabel();
		boolean r = l != null && (l.contains("chest") || l.contains("bed") || l.contains("sign") || l.contains("shulker") || l.contains("banner")
				|| l.contains("decorated_pot") || l.contains("shield"));
		sheets.put(v.tex, r);
		return r;
	}

	public @Nullable Draw resolve(RenderPipeline rp, @Nullable VkTextureView tex0, VkTextureView depth) {
		return resolve(rp, tex0, depth, false);
	}

	public @Nullable Draw resolve(RenderPipeline rp, @Nullable VkTextureView tex0, VkTextureView depth, boolean instanced) {
		if (!inLevel || rp == null) return null;
		String id = rp.getLocation().getPath();
		if (id.endsWith("water_mask") || id.endsWith("entity_outline_blit") || id.endsWith("outline_cull") || id.endsWith("outline_no_cull")) return SKIP;
		if (phase == Phase.SHADOW) return shadowDraw(rp, tex0, instanced);
		Program p = gbuffer(programFor(rp, tex0));
		if (p == null) return SKIP;
		Object key = instanced ? List.of("instanced", rp) : rp;
		PackPipeline pipeline = p.pipelines.get(key);
		if (pipeline == null && !p.pipelines.containsKey(key)) {
			pipeline = vanillaPipeline(p, rp, false, instanced);
			p.pipelines.put(key, pipeline);
		}
		if (pipeline == null) return SKIP;
		return new Draw(pipeline, attachments(p), depth, p);
	}

	private Draw shadowDraw(RenderPipeline rp, @Nullable VkTextureView tex0, boolean instanced) {
		String id = rp.getLocation().getPath();
		if (id.contains("glint") || id.contains("eyes") || id.contains("shadow") || id.contains("text") || id.contains("lines") || id.contains("outline")) return SKIP;
		String name = tex0 != null && blockEntitySheet(tex0) ? "shadow_block" : "shadow_entities";
		Program p = programs.containsKey(name) ? programs.get(name) : compile(pack.program(dir, name), true, false);
		programs.put(name, p);
		if (p == null) return SKIP;
		Object key = List.of(instanced ? "shadow instanced" : "shadow", rp);
		PackPipeline pipeline = p.pipelines.get(key);
		if (pipeline == null && !p.pipelines.containsKey(key)) {
			pipeline = vanillaPipeline(p, rp, true, instanced);
			p.pipelines.put(key, pipeline);
		}
		if (pipeline == null) return SKIP;
		VkTextureView[] colors = new VkTextureView[p.drawBuffers.size()];
		for (int i = 0; i < colors.length; i++) colors[i] = p.drawBuffers.get(i) == 1 ? shadowColor1View : shadowColor0View;
		return new Draw(pipeline, colors, shadow0View, p);
	}

	private boolean replayBlocks;

	public void renderShadowEntities() {
		boolean entities = !"false".equals(pack.props.get("shadowEntities")), blocks = !"false".equals(pack.props.get("shadowBlockEntities"));
		if (!entities && !blocks) return;
		Phase prev = phase;
		setPhase(Phase.SHADOW);
		boolean replay = entities && dev.vesuvian.config.VesuvianConfig.get().packEntityReplay, ok = false;
		replayBlocks = blocks;
		if (replay) VkPass.startRecording();
		try {
			dev.vesuvian.mixin.LevelRendererAccessor a = (dev.vesuvian.mixin.LevelRendererAccessor) Minecraft.getInstance().levelRenderer;
			com.mojang.blaze3d.vertex.PoseStack ps = new com.mojang.blaze3d.vertex.PoseStack();
			if (entities) a.vesuvian$submitEntities(ps, a.vesuvian$state(), a.vesuvian$storage());
			if (blocks) a.vesuvian$submitBlockEntities(ps, a.vesuvian$state(), a.vesuvian$storage());
			a.vesuvian$features().renderAllFeatures();
			Minecraft.getInstance().renderBuffers().bufferSource().endBatch();
			ok = true;
		} catch (RuntimeException e) {
			Vesuvian.LOG.warn("Entity shadows failed", e);
		} finally {
			if (replay) VkPass.stopRecording(gfx, ok);
			setPhase(prev);
		}
	}

	public static boolean replayingEntities() {
		PackRenderer p = current;
		return p != null && p.inLevel && p.phase != Phase.SHADOW && VkPass.hasRecording(p.gfx);
	}

	public static boolean replayingBlockEntities() {
		PackRenderer p = current;
		return p != null && p.replayBlocks && replayingEntities();
	}

	public static void replayEntities() {
		PackRenderer p = current;
		if (p != null) VkPass.replay(p.enc);
	}

	private VkTextureView[] attachments(Program p) {
		VkTextureView[] colors = new VkTextureView[p.drawBuffers.size()];
		for (int i = 0; i < colors.length; i++) colors[i] = target(Math.clamp(p.drawBuffers.get(i), 0, 15)).main();
		return colors;
	}

	private int[] formats(Program p) {
		int[] f = new int[p.drawBuffers.size()];
		for (int i = 0; i < f.length; i++) f[i] = target(Math.clamp(p.drawBuffers.get(i), 0, 15)).format;
		return f;
	}

	private @Nullable PackPipeline vanillaPipeline(Program p, RenderPipeline rp, boolean shadow, boolean instanced) {
		VertexFormat format = rp.getVertexFormat();
		List<ProgramGlsl.Attr> attrs = new ArrayList<>();
		for (int i = 0; i < format.getElements().size(); i++) {
			VertexFormatElement e = format.getElements().get(i);
			String name = format.getElementName(e);
			boolean integer = e.usage() == VertexFormatElement.Usage.UV && e.type() != VertexFormatElement.Type.FLOAT;
			String type = switch (name) {
				case "Position", "Normal" -> "vec3";
				case "Color" -> "vec4";
				case "UV0" -> "vec2";
				case "UV1", "UV2" -> integer ? "ivec2" : "vec2";
				default -> e.count() == 1 ? (e.type() == VertexFormatElement.Type.FLOAT ? "float" : "int") : "vec" + e.count();
			};
			attrs.add(new ProgramGlsl.Attr(name.equals("Position") || name.equals("Color") || name.equals("UV0") || name.equals("UV1") || name.equals("UV2")
					|| name.equals("Normal") ? name : "X" + i, type, integer));
		}
		ByteBuffer v = null, f = null;
		try {
			v = p.vertex(shadow ? ProgramGlsl.Wrapper.VANILLA_SHADOW : ProgramGlsl.Wrapper.VANILLA, attrs, instanced);
			f = MemoryUtil.memAlloc(p.fragment.length).put(p.fragment).flip();
			PackPipeline.Spec s = new PackPipeline.Spec();
			s.label = p.name + " " + rp.getLocation() + (instanced ? " instanced" : "");
			s.bindings = bindings(p, true);
			s.format = instanced ? null : format;
			s.pushConstants = instanced ? 32 : 0;
			s.topology = switch (rp.getVertexFormatMode()) {
				case DEBUG_LINES -> VK_PRIMITIVE_TOPOLOGY_LINE_LIST;
				case DEBUG_LINE_STRIP -> VK_PRIMITIVE_TOPOLOGY_LINE_STRIP;
				case POINTS -> VK_PRIMITIVE_TOPOLOGY_POINT_LIST;
				case TRIANGLE_STRIP -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP;
				case TRIANGLE_FAN -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_FAN;
				default -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
			};
			if (shadow) {
				s.colorFormats = new int[p.drawBuffers.size()];
				for (int i = 0; i < s.colorFormats.length; i++) s.colorFormats[i] = (p.drawBuffers.get(i) == 1 ? shadowColor1 : shadowColor0).vkFormat;
			} else s.colorFormats = formats(p);
			s.writeMasks = new int[s.colorFormats.length];
			s.blends = new int[s.colorFormats.length][];
			int mask = (rp.isWriteColor() ? 7 : 0) | (rp.isWriteAlpha() ? 8 : 0);
			int[] vb = null;
			if (rp.getBlendFunction().isPresent()) {
				BlendFunction b = rp.getBlendFunction().get();
				vb = new int[]{factor(b.sourceColor()), factor(b.destColor()), factor(b.sourceAlpha()), factor(b.destAlpha())};
			}
			for (int i = 0; i < s.colorFormats.length; i++) {
				s.writeMasks[i] = p.glsl.writes(i) ? mask : 0;
				int buffer = p.drawBuffers.get(i);
				int[] b = p.blendOff ? null : p.blend != null ? p.blend : vb;
				if (p.bufferBlendOff.getOrDefault(buffer, false)) b = null;
				else if (p.bufferBlend.containsKey(buffer)) b = p.bufferBlend.get(buffer);
				s.blends[i] = b;
			}
			s.depthFormat = VK_FORMAT_D32_SFLOAT;
			DepthTestFunction df = rp.getDepthTestFunction();
			s.depthTest = df != DepthTestFunction.NO_DEPTH_TEST;
			s.depthWrite = rp.isWriteDepth();
			s.depthCompare = switch (df) {
				case EQUAL_DEPTH_TEST -> VK_COMPARE_OP_EQUAL;
				case LESS_DEPTH_TEST -> VK_COMPARE_OP_LESS;
				case GREATER_DEPTH_TEST -> VK_COMPARE_OP_GREATER;
				default -> VK_COMPARE_OP_LESS_OR_EQUAL;
			};
			s.cullMode = rp.isCull() && !shadow ? VK_CULL_MODE_BACK_BIT : VK_CULL_MODE_NONE;
			if (shadow) java.util.Arrays.fill(s.blends, null);
			s.biasConstant = rp.getDepthBiasConstant();
			s.biasSlope = rp.getDepthBiasScaleFactor();
			if (p.alphaFunc >= 0) {
				s.alphaFunc = p.alphaFunc;
				s.alphaRef = p.alphaRef;
			} else {
				String cut = rp.getShaderDefines().values().get("ALPHA_CUTOUT");
				if (cut != null) {
					s.alphaFunc = 2;
					s.alphaRef = Float.parseFloat(cut.replaceAll("[fF]$", ""));
				} else {
					s.alphaFunc = 1;
					s.alphaRef = 0.1f;
				}
			}
			PackPipeline pp = PackPipeline.make(gfx, rp, s, v, f);
			pp.pack = p;
			return pp;
		} catch (SpirvCache.CompileException | RuntimeException e) {
			Vesuvian.LOG.error("Shader pack program {} for {} failed: {}", p.name, rp.getLocation(), e.getMessage() == null ? e : e.getMessage().split("\n")[0]);
			return null;
		} finally {
			if (v != null) MemoryUtil.memFree(v);
			if (f != null) MemoryUtil.memFree(f);
		}
	}

	private static int factor(SourceFactor f) {
		return switch (f) {
			case CONSTANT_ALPHA -> VK_BLEND_FACTOR_CONSTANT_ALPHA;
			case CONSTANT_COLOR -> VK_BLEND_FACTOR_CONSTANT_COLOR;
			case DST_ALPHA -> VK_BLEND_FACTOR_DST_ALPHA;
			case DST_COLOR -> VK_BLEND_FACTOR_DST_COLOR;
			case ONE -> VK_BLEND_FACTOR_ONE;
			case ONE_MINUS_CONSTANT_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_ALPHA;
			case ONE_MINUS_CONSTANT_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_COLOR;
			case ONE_MINUS_DST_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
			case ONE_MINUS_DST_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR;
			case ONE_MINUS_SRC_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
			case ONE_MINUS_SRC_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
			case SRC_ALPHA -> VK_BLEND_FACTOR_SRC_ALPHA;
			case SRC_ALPHA_SATURATE -> VK_BLEND_FACTOR_SRC_ALPHA_SATURATE;
			case SRC_COLOR -> VK_BLEND_FACTOR_SRC_COLOR;
			case ZERO -> VK_BLEND_FACTOR_ZERO;
		};
	}

	private static int factor(DestFactor f) {
		return factor(SourceFactor.valueOf(f.name()));
	}

	private List<GlslTranslator.Binding> bindings(Program p, boolean vanilla) {
		List<GlslTranslator.Binding> b = new ArrayList<>();
		b.add(new GlslTranslator.Binding("VsvU", GlslTranslator.Kind.UBO, ProgramGlsl.BINDING_UNIFORMS));
		if (vanilla) {
			b.add(new GlslTranslator.Binding("Projection", GlslTranslator.Kind.UBO, ProgramGlsl.BINDING_PROJECTION));
			b.add(new GlslTranslator.Binding("DynamicTransforms", GlslTranslator.Kind.UBO, ProgramGlsl.BINDING_TRANSFORMS));
			if (p.glsl.usesEntityColor) b.add(new GlslTranslator.Binding("Sampler1", GlslTranslator.Kind.SAMPLER, ProgramGlsl.BINDING_OVERLAY));
		}
		for (ProgramGlsl.Sampler s : p.glsl.samplers.values()) {
			b.add(new GlslTranslator.Binding(canonical(s.name(), s.type(), p), GlslTranslator.Kind.SAMPLER, s.binding()));
		}
		return b;
	}

	private String canonical(String name, String type, Program p) {
		String stage = p.screen ? (p.name.startsWith("deferred") ? "deferred" : "composite") : "gbuffers";
		String tex = pack.props.get("texture." + stage + "." + name);
		if (tex == null && p.screen && p.name.equals("final")) tex = pack.props.get("texture.composite." + name);
		String base;
		if (tex != null) base = "custom:" + tex.trim().split("\\s+")[0];
		else {
			base = switch (name) {
				case "gtexture", "texture", "tex" -> p.screen ? "black" : "Sampler0";
				case "lightmap" -> p.screen ? "black" : "Sampler2";
				case "normals" -> "normals";
				case "specular" -> "specular";
				case "gdepthtex" -> "depthtex0";
				case "depthtex0", "depthtex1", "depthtex2" -> name;
				case "shadow" -> waterShadow ? "shadowtex1" : "shadowtex0";
				case "watershadow", "shadowtex0" -> "shadowtex0";
				case "shadowtex1" -> "shadowtex1";
				case "shadowcolor", "shadowcolor0" -> "shadowcolor0";
				case "shadowcolor1" -> "shadowcolor1";
				case "noisetex" -> "noisetex";
				default -> {
					int idx = bufferIndex(name);
					if (idx >= 0 && idx < 4 && !p.screen) yield "Sampler0";
					if (idx >= 0) yield "colortex" + idx;
					String ct = pack.props.get("customTexture." + name);
					yield ct != null ? "custom:" + ct.trim() : "black";
				}
			};
		}
		if (type.contains("Shadow")) base += "|cmp";
		return base;
	}

	private record Tex(VkTextureView view, long sampler) {
	}

	private boolean copying;

	private VkTextureView snapshot(Target t, boolean copy) {
		if (t.snap == null || t.snap.getWidth(0) != width || t.snap.getHeight(0) != height) {
			if (t.snapView != null) t.snapView.close();
			if (t.snap != null) t.snap.close();
			t.snap = new VkTexture(gfx, "colortex snapshot", t.format, false, width, height, 1, 1);
			t.snapView = new VkTextureView(t.snap, 0, 1);
			t.snap.deferClear(0, 0, 0, 0);
			t.snapStamp = -1;
		}
		long stamp = frame * 64 + phase.ordinal() * 2 + t.main;
		if (copy && t.snapStamp != stamp) {
			t.snapStamp = stamp;
			enc.endRendering();
			copy(t.tex[t.main], t.snap);
		}
		return t.snapView;
	}

	private Tex resolveTexture(String name, Program p, java.util.function.Function<String, Object[]> vanilla, VkTextureView[] attachments) {
		boolean cmp = name.endsWith("|cmp");
		String n = cmp ? name.substring(0, name.length() - 4) : name;
		switch (n) {
			case "Sampler0", "Sampler1", "Sampler2" -> {
				Object[] t = vanilla.apply(n);
				if (t == null) return new Tex(blackView, nearestRepeat);
				return new Tex((VkTextureView) t[0], t[1] instanceof VkSampler s ? s.handle : (Long) t[1]);
			}
			case "depthtex0" -> {
				if (p.screen) return new Tex((VkTextureView) Minecraft.getInstance().getMainRenderTarget().getDepthTextureView(), nearestClamp);
				return new Tex(depth1View, nearestClamp);
			}
			case "depthtex1" -> {
				return new Tex(depth1View, nearestClamp);
			}
			case "depthtex2" -> {
				return new Tex(depth2View, nearestClamp);
			}
			case "shadowtex0" -> {
				return new Tex(shadow0View, cmp ? compareLinear : linearClamp);
			}
			case "shadowtex1" -> {
				return new Tex(shadow1View, cmp ? compareLinear : linearClamp);
			}
			case "shadowcolor0" -> {
				return new Tex(shadowColor0View, linearClamp);
			}
			case "shadowcolor1" -> {
				return new Tex(shadowColor1View, linearClamp);
			}
			case "noisetex" -> {
				return new Tex(noiseView, linearRepeat);
			}
			case "normals" -> {
				return new Tex(normalsView, nearestRepeat);
			}
			case "specular" -> {
				return new Tex(specularView, nearestRepeat);
			}
			case "black" -> {
				return new Tex(blackView, nearestRepeat);
			}
		}
		if (n.startsWith("colortex")) {
			Target t = target(Integer.parseInt(n.substring(8)));
			VkTextureView v = t.main();
			for (VkTextureView a : attachments) if (a == v) return new Tex(snapshot(t, copying), linearClamp);
			boolean integer = PackPipeline.integerFormat(t.format);
			return new Tex(v, integer ? nearestClamp : t.mipmap && p != null && p.mipped.contains(Integer.parseInt(n.substring(8))) ? linearMipClamp : linearClamp);
		}
		if (n.startsWith("custom:")) {
			VkTextureView v = loadTexture(n.substring(7));
			return new Tex(v == null ? blackView : v, linearRepeat);
		}
		return new Tex(blackView, nearestRepeat);
	}

	public void prepareTextures(PackPipeline pp, java.util.function.Function<String, Object[]> vanilla, VkTextureView[] attachments, @Nullable VkTextureView depth) {
		Program p = (Program) pp.pack;
		for (GlslTranslator.Binding b : pp.bindings) {
			if (b.kind() != GlslTranslator.Kind.SAMPLER) continue;
			copying = true;
			Tex t;
			try {
				t = resolveTexture(b.name(), p, vanilla, attachments);
			} finally {
				copying = false;
			}
			if (depth != null && t.view.tex == depth.tex) continue;
			t.view.tex.transition(VkTexture.State.SAMPLED);
		}
	}

	public boolean writeDescriptors(VkCommandBuffer cmd, PackPipeline pp, java.util.function.Function<String, Object[]> vanilla,
			java.util.function.Function<String, GpuBufferSlice> vanillaUbo, VkTextureView[] attachments, MemoryStack stack) {
		Program p = (Program) pp.pack;
		int n = pp.bindings.length;
		long set = gfx.ctx.pushDescriptors ? 0 : device.allocateSet(pp.setLayout);
		VkWriteDescriptorSet.Buffer w = VkWriteDescriptorSet.calloc(n, stack);
		for (int i = 0; i < n; i++) {
			GlslTranslator.Binding b = pp.bindings[i];
			VkWriteDescriptorSet d = w.get(i).sType$Default().dstSet(set).dstBinding(b.index()).descriptorCount(1).descriptorType(VkPipelineObject.type(b.kind()));
			if (b.kind() == GlslTranslator.Kind.UBO) {
				VkDescriptorBufferInfo.Buffer bi = VkDescriptorBufferInfo.calloc(1, stack);
				if (b.name().equals("VsvU")) {
					long off = p.uniforms(p.shadow);
					bi.get(0).set(gfx.staging.handle(), off, p.glsl.uniformSize);
				} else {
					GpuBufferSlice s = vanillaUbo.apply(b.name());
					if (s == null) return false;
					VkGpuBuffer g = (VkGpuBuffer) s.buffer();
					bi.get(0).set(g.handle, g.base + s.offset(), s.length());
				}
				d.pBufferInfo(bi);
			} else {
				Tex t = resolveTexture(b.name(), p, vanilla, attachments);
				VkDescriptorImageInfo.Buffer ii = VkDescriptorImageInfo.calloc(1, stack);
				int layout = t.view.tex.aspect == VK_IMAGE_ASPECT_DEPTH_BIT ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
				ii.get(0).set(t.sampler, t.view.sampled, layout);
				d.pImageInfo(ii);
			}
		}
		if (set == 0) vkCmdPushDescriptorSetKHR(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pp.layout, 0, w);
		else {
			vkUpdateDescriptorSets(gfx.ctx.device, w, null);
			vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pp.layout, 0, stack.longs(set), null);
		}
		return true;
	}

	public @Nullable Draw terrain(int layer) {
		if (!inLevel) return null;
		String name = switch (layer) {
			case 0 -> "gbuffers_terrain_solid";
			case 1 -> "gbuffers_terrain_cutout";
			default -> "gbuffers_water";
		};
		Program p = gbuffer(name);
		if (p == null) return SKIP;
		Object key = "terrain" + layer;
		PackPipeline pipeline = p.pipelines.get(key);
		if (pipeline == null && !p.pipelines.containsKey(key)) {
			pipeline = terrainPipeline(p, layer, false);
			p.pipelines.put(key, pipeline);
		}
		if (pipeline == null) return SKIP;
		return new Draw(pipeline, attachments(p), (VkTextureView) Minecraft.getInstance().getMainRenderTarget().getDepthTextureView(), p);
	}

	public static final int TERRAIN_PUSH = 32;
	private com.mojang.blaze3d.buffers.GpuBuffer horizon;
	private static final int SEGMENTS = 16;

	public void drawHorizon() {
		if (!inLevel) return;
		if (horizon == null) {
			int verts = SEGMENTS * 8 + SEGMENTS + 2;
			ByteBuffer b = MemoryUtil.memAlloc(verts * 12);
			float r = 64, top = 4, bottom = -16;
			for (int i = 0; i < SEGMENTS; i++) {
				double a0 = Math.PI * 2 * i / SEGMENTS, a1 = Math.PI * 2 * (i + 1) / SEGMENTS;
				float x0 = (float) Math.cos(a0) * r, z0 = (float) Math.sin(a0) * r, x1 = (float) Math.cos(a1) * r, z1 = (float) Math.sin(a1) * r;
				float[][] q = {{x0, bottom, z0}, {x1, bottom, z1}, {x1, top, z1}, {x0, top, z0}};
				for (int k = 0; k < 4; k++) b.putFloat(q[k][0]).putFloat(q[k][1]).putFloat(q[k][2]);
				for (int k = 3; k >= 0; k--) b.putFloat(q[k][0]).putFloat(q[k][1]).putFloat(q[k][2]);
			}
			b.putFloat(0).putFloat(bottom).putFloat(0);
			for (int i = 0; i <= SEGMENTS; i++) {
				double a = -Math.PI * 2 * i / SEGMENTS;
				b.putFloat((float) Math.cos(a) * r).putFloat(bottom).putFloat((float) Math.sin(a) * r);
			}
			b.flip();
			horizon = RenderSystem.getDevice().createBuffer(() -> "Pack horizon", com.mojang.blaze3d.buffers.GpuBuffer.USAGE_VERTEX, b);
			MemoryUtil.memFree(b);
		}
		GpuBufferSlice t = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrix(),
				new Vector4f(uniforms.sky.x, uniforms.sky.y, uniforms.sky.z, 1), new org.joml.Vector3f(), new org.joml.Matrix4f());
		var main = Minecraft.getInstance().getMainRenderTarget();
		try (com.mojang.blaze3d.systems.RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Pack horizon",
				main.getColorTextureView(), java.util.OptionalInt.empty(), main.getDepthTextureView(), java.util.OptionalDouble.empty())) {
			pass.setPipeline(net.minecraft.client.renderer.RenderPipelines.SKY);
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("DynamicTransforms", t);
			pass.setVertexBuffer(0, horizon);
			for (int q = 0; q < SEGMENTS * 2; q++) pass.draw(q * 4, 4);
			pass.draw(SEGMENTS * 8, SEGMENTS + 2);
		}
	}

	public boolean shadowEnabled() {
		return inLevel && shadowProgram != null && !"false".equals(pack.props.get("shadowTerrain"));
	}

	public void beginShadowPass() {
		shadow0.deferClear(0, 1.0);
		shadow1.deferClear(0, 1.0);
		for (int i = 0; i < 2; i++) {
			VkTexture t = i == 0 ? shadowColor0 : shadowColor1;
			String n = "shadowcolor" + i;
			if ("false".equals(consts.getOrDefault(n + "Clear", consts.getOrDefault("shadowColor" + i + "Clear", "true")).trim())) continue;
			String cc = consts.getOrDefault(n + "ClearColor", consts.get("shadowColor" + i + "ClearColor"));
			float[] c = cc == null ? new float[]{1, 1, 1, 1} : vec4(cc);
			t.deferClear(c[0], c[1], c[2], c[3]);
		}
	}

	public void shadowCopy() {
		enc.endRendering();
		copy(shadow0, shadow1);
	}

	public @Nullable Draw shadowTerrain(int layer) {
		String name = switch (layer) {
			case 0 -> "shadow_solid";
			case 1 -> "shadow_cutout";
			default -> "shadow_water";
		};
		Program p = programs.containsKey(name) ? programs.get(name) : compile(pack.program(dir, name), true, false);
		programs.put(name, p);
		if (p == null) return SKIP;
		Object key = "shadow" + layer;
		PackPipeline pipeline = p.pipelines.get(key);
		if (pipeline == null && !p.pipelines.containsKey(key)) {
			pipeline = terrainPipeline(p, layer, true);
			p.pipelines.put(key, pipeline);
		}
		if (pipeline == null) return SKIP;
		VkTextureView[] colors = new VkTextureView[p.drawBuffers.size()];
		for (int i = 0; i < colors.length; i++) colors[i] = p.drawBuffers.get(i) == 1 ? shadowColor1View : shadowColor0View;
		return new Draw(pipeline, colors, shadow0View, p);
	}

	public @Nullable Draw terrainDepth(int layer) {
		Draw d = terrain(layer);
		if (d == null || d == SKIP) return null;
		Program p = d.program();
		Object key = "terrainDepth" + layer;
		if (!p.pipelines.containsKey(key)) p.pipelines.put(key, prepassable(p, d.pipeline()) ? terrainPipeline(p, layer, false, DEPTH_ONLY) : null);
		PackPipeline pp = p.pipelines.get(key);
		return pp == null ? null : new Draw(pp, new VkTextureView[0], d.depth(), p);
	}

	public @Nullable Draw terrainAfterDepth(int layer) {
		Draw d = terrain(layer);
		if (d == null || d == SKIP) return d;
		Program p = d.program();
		Object key = "terrainEqual" + layer;
		if (!p.pipelines.containsKey(key)) p.pipelines.put(key, terrainPipeline(p, layer, false, DEPTH_EQUAL));
		PackPipeline pp = p.pipelines.get(key);
		return pp == null ? d : new Draw(pp, d.colors(), d.depth(), p);
	}

	private boolean prepassable(Program p, PackPipeline normal) {
		if (normal.spec.blends != null) for (int[] b : normal.spec.blends) if (b != null) return false;
		return !p.glsl.fragmentSource().contains("gl_FragDepth");
	}

	private static final int DEPTH_ONLY = 1, DEPTH_EQUAL = 2;

	private @Nullable PackPipeline terrainPipeline(Program p, int layer, boolean shadow) {
		return terrainPipeline(p, layer, shadow, 0);
	}

	private @Nullable PackPipeline terrainPipeline(Program p, int layer, boolean shadow, int depthMode) {
		ByteBuffer v = null, f = null;
		try {
			v = p.vertex(ProgramGlsl.Wrapper.TERRAIN, List.of());
			if (depthMode == DEPTH_ONLY) {
				String src = p.glsl.fragmentSource().replaceAll("layout\\(location = \\d+\\) out ", "");
				f = device.spirv.compile(src, shaderc_glsl_fragment_shader, p.name + ".depth.fsh");
			} else f = MemoryUtil.memAlloc(p.fragment.length).put(p.fragment).flip();
			PackPipeline.Spec s = new PackPipeline.Spec();
			s.label = p.name + " terrain " + layer + (depthMode == DEPTH_ONLY ? " depth" : depthMode == DEPTH_EQUAL ? " equal" : "");
			s.bindings = bindings(p, false);
			s.pushConstants = TERRAIN_PUSH;
			if (depthMode == DEPTH_ONLY) {
				s.colorFormats = new int[0];
			} else if (shadow) {
				s.colorFormats = new int[p.drawBuffers.size()];
				for (int i = 0; i < s.colorFormats.length; i++) s.colorFormats[i] = (p.drawBuffers.get(i) == 1 ? shadowColor1 : shadowColor0).vkFormat;
			} else s.colorFormats = formats(p);
			s.writeMasks = new int[s.colorFormats.length];
			s.blends = new int[s.colorFormats.length][];
			int[] vb = layer >= 2 && !shadow ? new int[]{VK_BLEND_FACTOR_SRC_ALPHA, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA, VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA} : null;
			for (int i = 0; i < s.colorFormats.length; i++) {
				s.writeMasks[i] = p.glsl.writes(i) ? 0xF : 0;
				int buffer = p.drawBuffers.get(i);
				int[] b = p.blendOff ? null : p.blend != null ? p.blend : vb;
				if (p.bufferBlendOff.getOrDefault(buffer, false)) b = null;
				else if (p.bufferBlend.containsKey(buffer)) b = p.bufferBlend.get(buffer);
				s.blends[i] = b;
			}
			s.depthFormat = VK_FORMAT_D32_SFLOAT;
			s.depthTest = true;
			s.depthWrite = depthMode != DEPTH_EQUAL;
			if (depthMode == DEPTH_EQUAL) s.depthCompare = VK_COMPARE_OP_EQUAL;
			s.cullMode = shadow || "true".equals(pack.props.get(layer >= 2 ? "backFace.translucent" : layer == 1 ? "backFace.cutout" : "backFace.solid")) ? VK_CULL_MODE_NONE : VK_CULL_MODE_BACK_BIT;
			if (p.alphaFunc >= 0) {
				s.alphaFunc = p.alphaFunc;
				s.alphaRef = p.alphaRef;
			} else if (layer == 1) {
				s.alphaFunc = 2;
				s.alphaRef = 0.5f;
			} else if (layer == 3) {
				s.alphaFunc = 2;
				s.alphaRef = 0.1f;
			}
			PackPipeline pp = PackPipeline.make(gfx, null, s, v, f);
			pp.pack = p;
			return pp;
		} catch (SpirvCache.CompileException | RuntimeException e) {
			Vesuvian.LOG.error("Shader pack terrain program {} failed: {}", p.name, e.getMessage() == null ? e : e.getMessage().split("\n")[0]);
			return null;
		} finally {
			if (v != null) MemoryUtil.memFree(v);
			if (f != null) MemoryUtil.memFree(f);
		}
	}

	public VkCommandBuffer beginTerrain(Draw d, VkTextureView atlas, long atlasSampler, VkTextureView light, long lightSampler, ByteBuffer push) {
		java.util.function.Function<String, Object[]> vanilla = n -> switch (n) {
			case "Sampler0" -> new Object[]{atlas, atlasSampler};
			case "Sampler2" -> new Object[]{light, lightSampler};
			default -> null;
		};
		prepareTextures(d.pipeline(), vanilla, d.colors(), d.depth());
		VkCommandBuffer cmd = enc.ensureRendering(d.colors(), d.depth());
		gfx.epoch++;
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, d.pipeline().handle());
		try (MemoryStack stack = MemoryStack.stackPush()) {
			writeDescriptors(cmd, d.pipeline(), vanilla, n -> null, d.colors(), stack);
			vkCmdPushConstants(cmd, d.pipeline().layout, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, push);
		}
		return cmd;
	}

	public void copyDepth(boolean both) {
		VkTexture main = ((VkTextureView) Minecraft.getInstance().getMainRenderTarget().getDepthTextureView()).tex;
		copy(main, depth1);
		if (both) copy(main, depth2);
	}

	public void copyDepth2() {
		VkTexture main = ((VkTextureView) Minecraft.getInstance().getMainRenderTarget().getDepthTextureView()).tex;
		copy(main, depth2);
	}

	private void copy(VkTexture from, VkTexture to) {
		if (from.getWidth(0) != to.getWidth(0) || from.getHeight(0) != to.getHeight(0)) return;
		from.transition(VkTexture.State.COPY_SRC);
		to.transition(VkTexture.State.COPY_DST);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageCopy.Buffer c = VkImageCopy.calloc(1, stack);
			c.get(0).srcSubresource().aspectMask(from.aspect).layerCount(1);
			c.get(0).dstSubresource().aspectMask(to.aspect).layerCount(1);
			c.get(0).extent().set(from.getWidth(0), from.getHeight(0), 1);
			vkCmdCopyImage(gfx.outside(), from.handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, to.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, c);
		}
		enc.markWork();
	}

	private boolean deferredDone;

	public void beforeTranslucent() {
		if (!inLevel || deferredDone) return;
		deferredDone = true;
		dev.vesuvian.vk.Prof.mark("shader deferred passes");
		copyDepth(true);
		dumpStage("gbuffers", null);
		runPasses(deferred);
		setPhase(Phase.TRANSLUCENT);
	}

	public void runDeferred() {
		if (!inLevel || deferredDone) return;
		beforeTranslucent();
		dev.vesuvian.terrain.TerrainRenderer t = dev.vesuvian.VulkanBootstrap.terrain();
		dev.vesuvian.vk.Prof.mark("shader translucent terrain");
		if (t != null) t.flushTranslucent();
	}

	public void endLevel() {
		if (!inLevel) return;
		runDeferred();
		dumpStage("translucent", null);
		dev.vesuvian.vk.Prof.mark("shader composite passes");
		runPasses(composite);
		if (finalPass != null) {
			VkTextureView out = (VkTextureView) Minecraft.getInstance().getMainRenderTarget().getColorTextureView();
			runScreen(finalPass, new VkTextureView[]{out}, true);
		}
		inLevel = false;
		phase = Phase.NONE;
		enc.endRendering();
		dumping = null;
	}

	private void runPasses(List<Program> passes) {
		for (Program p : passes) {
			VkTextureView[] colors = new VkTextureView[p.drawBuffers.size()];
			for (int i = 0; i < colors.length; i++) colors[i] = target(Math.clamp(p.drawBuffers.get(i), 0, 15)).alt();
			for (int b : p.mipped) {
				Target t = target(b);
				if (t.mipmap) mips(t.tex[t.main]);
			}
			runScreen(p, colors, false);
			for (int b : p.drawBuffers) if (!p.keep.contains(b)) target(b).main ^= 1;
			for (int b : p.extraFlips) target(b).main ^= 1;
			dumpStage(p.name, p.drawBuffers);
		}
	}

	public static void requestDump(Path dir) {
		PackDump.request = dir;
	}

	private @Nullable Path dumping;
	private int dumpStep;

	private void dumpStage(String stage, @Nullable List<Integer> buffers) {
		if (dumping == null) return;
		List<PackDump.Item> items = new ArrayList<>();
		String prefix = String.format(java.util.Locale.ROOT, "%02d_%s_", dumpStep++, stage);
		for (int i = 0; i < 16; i++) {
			if (buffers != null && !buffers.contains(i)) continue;
			Target t = colortex[i];
			if (t == null || t.tex[0] == null) continue;
			items.add(new PackDump.Item(prefix + "colortex" + i, t.tex[t.main]));
		}
		if (buffers == null) {
			items.add(new PackDump.Item(prefix + "depth0", ((VkTextureView) Minecraft.getInstance().getMainRenderTarget().getDepthTextureView()).tex));
			items.add(new PackDump.Item(prefix + "depth1", depth1));
			if (shadow0 != null) items.add(new PackDump.Item(prefix + "shadowtex0", shadow0));
			if (shadowColor0 != null) items.add(new PackDump.Item(prefix + "shadowcolor0", shadowColor0));
		}
		PackDump.dump(gfx, dumping, items);
	}

	private void runScreen(Program p, VkTextureView[] colors, boolean isFinal) {
		if (colors.length == 0) return;
		Object key = isFinal ? "final" : "screen";
		PackPipeline pp = p.pipelines.get(key);
		if (pp == null && !p.pipelines.containsKey(key)) {
			pp = screenPipeline(p, colors);
			p.pipelines.put(key, pp);
		}
		if (pp == null) return;
		java.util.function.Function<String, Object[]> none = n -> null;
		prepareTextures(pp, none, colors, null);
		VkCommandBuffer cmd = enc.ensureRendering(colors, null);
		vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pp.handle());
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (!writeDescriptors(cmd, pp, none, n -> null, colors, stack)) return;
		}
		vkCmdDraw(cmd, 6, 1, 0, 0);
		enc.draws++;
		enc.endRendering();
		gfx.epoch++;
	}

	private @Nullable PackPipeline screenPipeline(Program p, VkTextureView[] colors) {
		ByteBuffer v = null, f = null;
		try {
			v = p.vertex(ProgramGlsl.Wrapper.COMPOSITE, List.of());
			f = MemoryUtil.memAlloc(p.fragment.length).put(p.fragment).flip();
			PackPipeline.Spec s = new PackPipeline.Spec();
			s.label = p.name;
			s.bindings = bindings(p, false);
			s.colorFormats = new int[colors.length];
			s.writeMasks = new int[colors.length];
			s.blends = new int[colors.length][];
			for (int i = 0; i < colors.length; i++) {
				s.colorFormats[i] = colors[i].tex.vkFormat;
				s.writeMasks[i] = p.glsl.writes(i) ? 0xF : 0;
				int buffer = i < p.drawBuffers.size() ? p.drawBuffers.get(i) : i;
				int[] b = p.blend;
				if (p.bufferBlendOff.getOrDefault(buffer, false)) b = null;
				else if (p.bufferBlend.containsKey(buffer)) b = p.bufferBlend.get(buffer);
				s.blends[i] = b;
			}
			PackPipeline pp = PackPipeline.make(gfx, null, s, v, f);
			pp.pack = p;
			return pp;
		} catch (SpirvCache.CompileException | RuntimeException e) {
			Vesuvian.LOG.error("Shader pack pass {} failed: {}", p.name, e.getMessage() == null ? e : e.getMessage().split("\n")[0]);
			return null;
		} finally {
			if (v != null) MemoryUtil.memFree(v);
			if (f != null) MemoryUtil.memFree(f);
		}
	}

	private void mips(VkTexture t) {
		if (t.realMips <= 1) return;
		VkCommandBuffer cmd = gfx.outside();
		t.transition(VkTexture.State.COPY_DST);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int w = t.getWidth(0), h = t.getHeight(0);
			for (int m = 1; m < t.realMips; m++) {
				VkImageMemoryBarrier.Buffer b = VkImageMemoryBarrier.calloc(1, stack);
				b.get(0).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
						.oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL).image(t.handle())
						.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED);
				b.get(0).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(m - 1).levelCount(1).layerCount(1);
				vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, b);
				VkImageBlit.Buffer blit = VkImageBlit.calloc(1, stack);
				blit.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(m - 1).layerCount(1);
				blit.get(0).srcOffsets(1).set(Math.max(1, w >> (m - 1)), Math.max(1, h >> (m - 1)), 1);
				blit.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(m).layerCount(1);
				blit.get(0).dstOffsets(1).set(Math.max(1, w >> m), Math.max(1, h >> m), 1);
				vkCmdBlitImage(cmd, t.handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, t.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, blit, VK_FILTER_LINEAR);
			}
			VkImageMemoryBarrier.Buffer b = VkImageMemoryBarrier.calloc(1, stack);
			b.get(0).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT).dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
					.oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).image(t.handle())
					.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED);
			b.get(0).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(0).levelCount(t.realMips - 1).layerCount(1);
			vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, b);
		}
		enc.markWork();
	}

	public void destroy() {
		for (Program p : byFile.values()) if (p != null) for (PackPipeline pp : p.pipelines.values()) if (pp != null) pp.destroy();
		releaseTargets();
		for (VkTextureView v : custom.values()) v.close();
		for (VkTextureView v : new VkTextureView[]{blackView, normalsView, specularView}) if (v != null) v.close();
		if (noise != null && noiseView != null) noiseView.close();
		for (VkTexture t : owned) t.close();
		long[] s = {linearClamp, nearestClamp, linearRepeat, nearestRepeat, compareLinear, compareNearest, linearMipClamp, atlasSampler};
		gfx.defer(() -> {
			for (long x : s) vkDestroySampler(gfx.ctx.device, x, null);
		});
		pack.close();
	}
}
