package dev.vesuvian.backend;

import com.mojang.blaze3d.vertex.VertexFormat;
import dev.vesuvian.shaderpack.SpirvCache;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class GlslTranslator {
	enum Kind {
		UBO, SAMPLER, TEXEL
	}

	record Binding(String name, Kind kind, int index) {
	}

	private static final Pattern RESERVED = Pattern.compile("\\b(sampler|samplerShadow|buffer|shared|sample|patch|subroutine|texture2D|textureCube|image2D)\\b(?!\\s*\\()");
	private static final Pattern VERSION = Pattern.compile("(?m)^\\s*#version.*$");
	private static final Pattern LINE = Pattern.compile("(?m)^\\s*#line.*$");
	private static final Pattern BLOCK = Pattern.compile("(?:layout\\s*\\([^)]*\\)\\s*)?\\buniform\\s+(\\w+)\\s*\\{");
	private static final Pattern SAMPLER = Pattern.compile("(?:layout\\s*\\([^)]*\\)\\s*)?\\buniform\\s+(?:(?:lowp|mediump|highp)\\s+)?([iu]?sampler\\w+)\\s+(\\w+)\\s*;");
	private static final Pattern INOUT = Pattern.compile(
			"(?m)^[ \\t]*(?:layout\\s*\\([^)]*\\)\\s*)?((?:(?:flat|smooth|noperspective|centroid)\\s+)*)(in|out)\\s+(?:(?:lowp|mediump|highp)\\s+)?(\\w+)\\s+(\\w+)\\s*((?:\\[\\s*\\d+\\s*])?)\\s*;");

	private static final String INSTANCE_HEADER = """
			#extension GL_EXT_buffer_reference : require
			#extension GL_EXT_scalar_block_layout : require
			layout(buffer_reference, scalar, buffer_reference_align = 4) readonly buffer VesuvianWords { uint v[]; };
			layout(push_constant) uniform VesuvianPush { VesuvianWords vesuvian_models; VesuvianWords vesuvian_parts; VesuvianWords vesuvian_cubes; VesuvianWords vesuvian_meshes; };
			#define VU(n) vesuvian_models.v[v_model + n]
			#define VM(n) uintBitsToFloat(vesuvian_models.v[v_model + n])
			#define VP(n) uintBitsToFloat(vesuvian_parts.v[v_part + n])
			#define VC(n) uintBitsToFloat(vesuvian_meshes.v[v_mesh + n])
			""";
	private static final String INSTANCE_FETCH = """
			uint v_cube = uint(gl_VertexIndex / 24) * 3u;
			uint v_mesh = vesuvian_cubes.v[v_cube] * 192u + uint(gl_VertexIndex % 24) * 8u;
			uint v_next = vesuvian_cubes.v[v_cube + 1u];
			uint v_model = vesuvian_cubes.v[v_cube + 2u] * 30u;
			uint v_first = VU(29u);
			precise vec3 v_pos = vec3(VC(0u), VC(1u), VC(2u));
			vec3 v_normal = vec3(VC(5u), VC(6u), VC(7u));
			bool v_unit = VU(28u) != 0u;
			for (int v_i = 0; v_i < 32 && v_next != 0xFFFFFFFFu; ++v_i) {
				uint v_part = (v_first + v_next) * 10u;
				vec3 v_scale = vec3(VP(6u), VP(7u), VP(8u));
				if (v_scale != vec3(1.0)) {
					v_pos = v_scale * v_pos;
					v_normal /= v_scale + vec3(equal(v_scale, vec3(0.0)));
					v_unit = false;
				}
				vec3 v_angle = vec3(VP(3u), VP(4u), VP(5u));
				if (v_angle.x != 0.0) {
					precise float c = cos(v_angle.x), s = sin(v_angle.x);
					v_pos = vec3(v_pos.x, c * v_pos.y - s * v_pos.z, s * v_pos.y + c * v_pos.z);
					v_normal = vec3(v_normal.x, c * v_normal.y - s * v_normal.z, s * v_normal.y + c * v_normal.z);
				}
				if (v_angle.y != 0.0) {
					precise float c = cos(v_angle.y), s = sin(v_angle.y);
					v_pos = vec3(c * v_pos.x + s * v_pos.z, v_pos.y, c * v_pos.z - s * v_pos.x);
					v_normal = vec3(c * v_normal.x + s * v_normal.z, v_normal.y, c * v_normal.z - s * v_normal.x);
				}
				if (v_angle.z != 0.0) {
					precise float c = cos(v_angle.z), s = sin(v_angle.z);
					v_pos = vec3(c * v_pos.x - s * v_pos.y, s * v_pos.x + c * v_pos.y, v_pos.z);
					v_normal = vec3(c * v_normal.x - s * v_normal.y, s * v_normal.x + c * v_normal.y, v_normal.z);
				}
				v_pos = v_pos + vec3(VP(0u), VP(1u), VP(2u));
				v_next = vesuvian_parts.v[v_part + 9u];
			}
			""";

	private static String fetch(String attribute) {
		return switch (attribute) {
			case "Position" -> """
					precise vec3 v_root = vec3(VM(9u), VM(10u), VM(11u));
					v_root = vec3(VM(6u), VM(7u), VM(8u)) * v_pos.z + v_root;
					v_root = vec3(VM(3u), VM(4u), VM(5u)) * v_pos.y + v_root;
					v_root = vec3(VM(0u), VM(1u), VM(2u)) * v_pos.x + v_root;
					Position = v_root;
					""";
			case "Color" -> "Color = unpackUnorm4x8(VU(25u));\n";
			case "UV0" -> "UV0 = vec2(VM(21u), VM(22u)) + vec2(VM(23u), VM(24u)) * vec2(VC(3u), VC(4u));\n";
			case "UV1" -> "UV1 = ivec2(VU(27u) & 0xFFFFu, VU(27u) >> 16);\n";
			case "UV2" -> "UV2 = ivec2(VU(26u) & 0xFFFFu, VU(26u) >> 16);\n";
			case "Normal" -> """
					vec3 v_n = mat3(VM(12u), VM(13u), VM(14u), VM(15u), VM(16u), VM(17u), VM(18u), VM(19u), VM(20u)) * v_normal;
					if (!v_unit) v_n = normalize(v_n);
					Normal = trunc(clamp(v_n, -1.0, 1.0) * 127.0) / 127.0;
					""";
			default -> "";
		};
	}

	private final SpirvCache cache;
	final Map<String, Binding> bindings = new LinkedHashMap<>();
	private final Map<String, Integer> varyings = new LinkedHashMap<>();
	private int nextVarying;

	GlslTranslator(SpirvCache cache) {
		this.cache = cache;
	}

	String vertex(String source, VertexFormat format, String name, boolean instanced, boolean farPlane) throws SpirvCache.CompileException {
		String s = common(source, true, name);
		List<String> attributes = format.getElementAttributeNames();
		StringBuilder out = new StringBuilder(), fetch = new StringBuilder();
		Matcher m = INOUT.matcher(s);
		while (m.find()) {
			String type = m.group(3), id = m.group(4);
			String decl;
			if (instanced && m.group(2).equals("in")) {
				decl = type + " " + id + ";";
				fetch.append(fetch(id));
			} else if (m.group(2).equals("in")) {
				int loc = attributes.indexOf(id);
				if (loc >= 0 && type.equals("vec2") && integer(format.getElements().get(loc))) {
					decl = "layout(location = " + loc + ") in ivec2 vesuvian_" + id + "; vec2 " + id + ";";
					fetch.append(id).append(" = vec2(vesuvian_").append(id).append(");\n");
				} else decl = loc >= 0 ? "layout(location = " + loc + ") in " + type + " " + id + ";" : "const " + type + " " + id + " = " + type + "(0);";
			} else {
				decl = "layout(location = " + varying(id, type, m.group(5)) + ") " + m.group(1) + "out " + type + " " + id + m.group(5) + ";";
			}
			m.appendReplacement(out, Matcher.quoteReplacement(decl));
		}
		m.appendTail(out);
		String t = out.toString().replaceAll("\\bgl_VertexID\\b", "gl_VertexIndex").replaceAll("\\bgl_InstanceID\\b", "gl_InstanceIndex")
				.replaceAll("\\bvoid\\s+main\\s*\\(\\s*(void)?\\s*\\)", "void vesuvian_main()");
		String head = "#version 450\n", prologue = "", invariant = "invariant gl_Position;\n";
		if (instanced) {
			head += INSTANCE_HEADER;
			prologue = INSTANCE_FETCH;
		}
		prologue += fetch;
		return head + invariant + t + "\nvoid main() {\n" + prologue + "\tvesuvian_main();\n\t" + (farPlane ? "gl_Position.z = gl_Position.w;" : "gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;") + "\n}\n";
	}

	String fragment(String source, String name) throws SpirvCache.CompileException {
		String s = common(source, false, name);
		StringBuilder out = new StringBuilder();
		Matcher m = INOUT.matcher(s);
		int target = 0;
		while (m.find()) {
			String type = m.group(3), id = m.group(4);
			String decl;
			if (m.group(2).equals("in")) {
				decl = varyings.containsKey(id)
						? "layout(location = " + varyings.get(id) + ") " + m.group(1) + "in " + type + " " + id + m.group(5) + ";"
						: "const " + type + " " + id + " = " + type + "(0);";
			} else {
				decl = "layout(location = " + target++ + ") out " + type + " " + id + ";";
			}
			m.appendReplacement(out, Matcher.quoteReplacement(decl));
		}
		m.appendTail(out);
		return "#version 450\n" + out;
	}

	private String common(String source, boolean vertex, String name) throws SpirvCache.CompileException {
		String s = VERSION.matcher(source).replaceAll("");
		s = cache.preprocess("#version 450\n" + LINE.matcher(s).replaceAll(""), vertex, name);
		s = LINE.matcher(VERSION.matcher(s).replaceAll("")).replaceAll("");
		s = RESERVED.matcher(s).replaceAll("vesuvian_$1");
		s = replace(SAMPLER, s, m -> {
			boolean texel = m.group(1).endsWith("samplerBuffer");
			return "layout(set = 0, binding = " + binding(m.group(2), texel ? Kind.TEXEL : Kind.SAMPLER) + ") uniform " + m.group(1) + " " + m.group(2) + ";";
		});
		return replace(BLOCK, s, m -> "layout(std140, set = 0, binding = " + binding(m.group(1), Kind.UBO) + ") uniform " + m.group(1) + " {");
	}

	private static boolean integer(com.mojang.blaze3d.vertex.VertexFormatElement e) {
		return e.usage() == com.mojang.blaze3d.vertex.VertexFormatElement.Usage.UV && e.type() != com.mojang.blaze3d.vertex.VertexFormatElement.Type.FLOAT;
	}

	private static String replace(Pattern p, String s, java.util.function.Function<Matcher, String> f) {
		StringBuilder out = new StringBuilder();
		Matcher m = p.matcher(s);
		while (m.find()) m.appendReplacement(out, Matcher.quoteReplacement(f.apply(m)));
		m.appendTail(out);
		return out.toString();
	}

	private int binding(String name, Kind kind) {
		return bindings.computeIfAbsent(name, n -> new Binding(n, kind, bindings.size())).index();
	}

	private int varying(String id, String type, String array) {
		Integer have = varyings.get(id);
		if (have != null) return have;
		int size = switch (type) {
			case "mat4" -> 4;
			case "mat3" -> 3;
			case "mat2" -> 2;
			default -> 1;
		};
		String digits = array.replaceAll("\\D", "");
		if (!digits.isEmpty()) size *= Integer.parseInt(digits);
		int at = nextVarying;
		varyings.put(id, at);
		nextVarying += size;
		return at;
	}
}
