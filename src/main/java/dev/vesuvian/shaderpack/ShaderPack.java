package dev.vesuvian.shaderpack;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ShaderPack implements AutoCloseable {
	public static final List<String> GBUFFERS = List.of("basic", "line", "textured", "textured_lit", "skybasic", "skytextured", "clouds", "terrain",
			"terrain_solid", "terrain_cutout", "damagedblock", "block", "block_translucent", "beaconbeam", "item", "entities", "entities_translucent",
			"entities_glowing", "lightning", "particles", "particles_translucent", "armor_glint", "spidereyes", "hand", "hand_water", "weather", "water");
	public static final Map<String, String> FALLBACK = Map.ofEntries(Map.entry("gbuffers_line", "gbuffers_basic"),
			Map.entry("gbuffers_textured", "gbuffers_basic"), Map.entry("gbuffers_textured_lit", "gbuffers_textured"),
			Map.entry("gbuffers_skybasic", "gbuffers_basic"), Map.entry("gbuffers_skytextured", "gbuffers_textured"),
			Map.entry("gbuffers_clouds", "gbuffers_textured"), Map.entry("gbuffers_terrain", "gbuffers_textured_lit"),
			Map.entry("gbuffers_terrain_solid", "gbuffers_terrain"), Map.entry("gbuffers_terrain_cutout", "gbuffers_terrain"),
			Map.entry("gbuffers_damagedblock", "gbuffers_terrain"), Map.entry("gbuffers_block", "gbuffers_terrain"),
			Map.entry("gbuffers_block_translucent", "gbuffers_block"), Map.entry("gbuffers_beaconbeam", "gbuffers_textured"),
			Map.entry("gbuffers_item", "gbuffers_textured_lit"), Map.entry("gbuffers_entities", "gbuffers_textured_lit"),
			Map.entry("gbuffers_entities_translucent", "gbuffers_entities"), Map.entry("gbuffers_entities_glowing", "gbuffers_entities"),
			Map.entry("gbuffers_lightning", "gbuffers_entities"), Map.entry("gbuffers_particles", "gbuffers_textured_lit"),
			Map.entry("gbuffers_particles_translucent", "gbuffers_particles"), Map.entry("gbuffers_armor_glint", "gbuffers_textured"),
			Map.entry("gbuffers_spidereyes", "gbuffers_textured"), Map.entry("gbuffers_hand", "gbuffers_textured_lit"),
			Map.entry("gbuffers_hand_water", "gbuffers_hand"), Map.entry("gbuffers_weather", "gbuffers_textured_lit"),
			Map.entry("gbuffers_water", "gbuffers_terrain"), Map.entry("shadow_solid", "shadow"), Map.entry("shadow_cutout", "shadow"),
			Map.entry("shadow_water", "shadow"), Map.entry("shadow_entities", "shadow"), Map.entry("shadow_block", "shadow"));

	public record Files(String name, String vertex, String fragment, String dir) {
	}

	public final PackFiles files;
	public final String id;
	public final PackOptions options;
	public final Map<String, String> standardMacros;
	public final Map<String, String> macros;
	public final LinkedHashMap<String, String> props;

	private ShaderPack(PackFiles files, String id, PackOptions options, Map<String, String> standardMacros, LinkedHashMap<String, String> props) {
		this.files = files;
		this.id = id;
		this.options = options;
		this.standardMacros = standardMacros;
		this.macros = new LinkedHashMap<>(standardMacros);
		this.macros.putAll(options.macros());
		this.props = props;
	}

	public static ShaderPack load(Path path, Map<String, String> settings, Map<String, String> standardMacros) throws IOException {
		PackFiles f = PackFiles.open(path);
		if (!f.valid()) {
			f.close();
			throw new IOException(path.getFileName() + " has no shaders folder");
		}
		Map<String, String> sources = new HashMap<>();
		for (String p : f.walk("shaders")) {
			if (!p.matches("(?i).*\\.(png|jpe?g|properties|lang|json|dat|bin|mcmeta|txt|md|zip)$")) {
				String s = f.read(p);
				if (s != null) sources.put(p, s);
			}
		}
		PackOptions o = PackOptions.discover(sources);
		o.load(settings);
		Map<String, String> m = new LinkedHashMap<>(standardMacros);
		m.putAll(o.macros());
		String propsText = f.read("shaders/shaders.properties");
		LinkedHashMap<String, String> props = propsText == null ? new LinkedHashMap<>() : Props.parse(propsText, m);
		ShaderPack pack = new ShaderPack(f, path.getFileName().toString(), o, standardMacros, props);
		return pack;
	}

	public String dimensionDir(String dimension) {
		String dimProps = files.read("shaders/dimension.properties");
		if (dimProps != null) {
			for (Map.Entry<String, String> e : Props.parse(dimProps, macros).entrySet()) {
				if (!e.getKey().startsWith("dimension.")) continue;
				String folder = e.getKey().substring("dimension.".length());
				for (String d : e.getValue().split("\\s+")) {
					if (d.equals(dimension) || d.equals("*")) {
						if (files.isDirectory("shaders/" + folder)) return "shaders/" + folder;
					}
				}
			}
		}
		String folder = switch (dimension) {
			case "minecraft:overworld" -> "world0";
			case "minecraft:the_nether" -> "world-1";
			case "minecraft:the_end" -> "world1";
			default -> null;
		};
		if (folder != null && files.isDirectory("shaders/" + folder)) return "shaders/" + folder;
		return "shaders";
	}

	public boolean enabled(String dir, String program) {
		String folder = dir.equals("shaders") ? "" : dir.substring("shaders/".length()) + "/";
		String expr = props.get("program." + folder + program + ".enabled");
		if (expr == null) expr = props.get("program." + program + ".enabled");
		if (expr == null) return true;
		try {
			return Expr.truth(Expr.parse(expr).eval(name -> {
				PackOptions.Option o = options.options.get(name);
				if (o != null) {
					if (o.type == PackOptions.Type.BOOL || o.type == PackOptions.Type.CONST_BOOL) return new double[]{o.value.equals("true") ? 1 : 0};
					try {
						return new double[]{Double.parseDouble(o.value.replaceAll("[fF]$", ""))};
					} catch (NumberFormatException e) {
						return new double[]{0};
					}
				}
				String mv = macros.get(name);
				if (mv != null) {
					try {
						return new double[]{mv.isEmpty() ? 1 : Double.parseDouble(mv.replaceAll("[fF]$", ""))};
					} catch (NumberFormatException e) {
						return new double[]{1};
					}
				}
				return new double[]{0};
			}));
		} catch (RuntimeException e) {
			return true;
		}
	}

	public Files program(String dir, String name) {
		String n = name;
		for (int guard = 0; n != null && guard < 8; guard++) {
			if (enabled(dir, n)) {
				String v = dir + "/" + n + ".vsh", f = dir + "/" + n + ".fsh";
				if (files.exists(v) && files.exists(f)) return new Files(n, v, f, dir);
			}
			n = FALLBACK.get(n);
		}
		return null;
	}

	public Files exact(String dir, String name) {
		if (!enabled(dir, name)) return null;
		String v = dir + "/" + name + ".vsh", f = dir + "/" + name + ".fsh";
		return files.exists(v) && files.exists(f) ? new Files(name, v, f, dir) : null;
	}

	public List<String> passes(String dir, String prefix) {
		List<String> out = new ArrayList<>();
		for (int i = 0; i < 100; i++) {
			String n = i == 0 ? prefix : prefix + i;
			if (exact(dir, n) != null) out.add(n);
		}
		return out;
	}

	public ProgramGlsl translate(Files p, SpirvCache spirv) throws PackGlsl.TranslateException, SpirvCache.CompileException {
		List<String> missing = new ArrayList<>();
		PackGlsl.Prepared vs = PackGlsl.prepare(PackGlsl.inline(files, p.vertex(), 0, missing), options, standardMacros);
		PackGlsl.Prepared fs = PackGlsl.prepare(PackGlsl.inline(files, p.fragment(), 0, missing), options, standardMacros);
		String vp = spirv.preprocess(vs.text, true, p.vertex());
		String fp = spirv.preprocess(fs.text, false, p.fragment());
		PackGlsl.Parsed v = PackGlsl.parse(vp, PackGlsl.Stage.VERTEX, vs.version);
		PackGlsl.Parsed f = PackGlsl.parse(fp, PackGlsl.Stage.FRAGMENT, fs.version);
		return new ProgramGlsl(p.name(), v, f);
	}

	public ProgramGlsl translateSource(String name, String vertex, String fragment, SpirvCache spirv) throws PackGlsl.TranslateException, SpirvCache.CompileException {
		PackGlsl.Prepared vs = PackGlsl.prepare(vertex, options, standardMacros);
		PackGlsl.Prepared fs = PackGlsl.prepare(fragment, options, standardMacros);
		PackGlsl.Parsed v = PackGlsl.parse(spirv.preprocess(vs.text, true, name + ".vsh"), PackGlsl.Stage.VERTEX, vs.version);
		PackGlsl.Parsed f = PackGlsl.parse(spirv.preprocess(fs.text, false, name + ".fsh"), PackGlsl.Stage.FRAGMENT, fs.version);
		return new ProgramGlsl(name, v, f);
	}

	public static Map<String, String> standardMacros(String vendor) {
		Map<String, String> m = new LinkedHashMap<>();
		m.put("MC_VERSION", "12111");
		m.put("MC_GL_VERSION", "460");
		m.put("MC_GLSL_VERSION", "460");
		String os = System.getProperty("os.name", "").toLowerCase();
		m.put(os.contains("win") ? "MC_OS_WINDOWS" : os.contains("mac") ? "MC_OS_MAC" : os.contains("linux") ? "MC_OS_LINUX" : "MC_OS_OTHER", "");
		switch (vendor) {
			case "AMD" -> {
				m.put("MC_GL_VENDOR_AMD", "");
				m.put("MC_GL_RENDERER_RADEON", "");
			}
			case "NVIDIA" -> {
				m.put("MC_GL_VENDOR_NVIDIA", "");
				m.put("MC_GL_RENDERER_GEFORCE", "");
			}
			case "Intel" -> {
				m.put("MC_GL_VENDOR_INTEL", "");
				m.put("MC_GL_RENDERER_INTEL", "");
			}
			default -> {
				m.put("MC_GL_VENDOR_OTHER", "");
				m.put("MC_GL_RENDERER_OTHER", "");
			}
		}
		m.put("MC_RENDER_QUALITY", "1.0");
		m.put("MC_SHADOW_QUALITY", "1.0");
		m.put("MC_HAND_DEPTH", "0.125");
		m.put("MC_NORMAL_MAP", "");
		m.put("MC_SPECULAR_MAP", "");
		m.put("IS_IRIS", "");
		m.put("IRIS_VERSION", "11008");
		m.put("IRIS_FEATURE_BLOCK_EMISSION_ATTRIBUTE", "");
		m.put("IRIS_FEATURE_ENTITY_TRANSLUCENT", "");
		m.put("IRIS_FEATURE_PER_BUFFER_BLENDING", "");
		for (String e : List.of("ARB_shader_texture_lod", "EXT_gpu_shader4", "ARB_gpu_shader5", "ARB_texture_gather", "ARB_shading_language_packing",
				"EXT_texture_array", "ARB_texture_rectangle", "ARB_explicit_attrib_location"))
			m.put("MC_GL_" + e, "");
		String[] stages = {"NONE", "SKY", "SUNSET", "CUSTOM_SKY", "SUN", "MOON", "STARS", "VOID", "TERRAIN_SOLID", "TERRAIN_CUTOUT_MIPPED", "TERRAIN_CUTOUT",
				"ENTITIES", "BLOCK_ENTITIES", "DESTROY", "OUTLINE", "DEBUG", "HAND_SOLID", "TERRAIN_TRANSLUCENT", "TRIPWIRE", "PARTICLES", "CLOUDS",
				"RAIN_SNOW", "WORLD_BORDER", "HAND_TRANSLUCENT"};
		for (int i = 0; i < stages.length; i++) m.put("MC_RENDER_STAGE_" + stages[i], String.valueOf(i));
		return m;
	}

	@Override
	public void close() {
		files.close();
	}
}
