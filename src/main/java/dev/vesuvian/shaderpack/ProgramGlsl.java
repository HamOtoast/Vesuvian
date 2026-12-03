package dev.vesuvian.shaderpack;

import dev.vesuvian.shaderpack.GlslLex.T;
import dev.vesuvian.shaderpack.GlslLex.Tok;
import dev.vesuvian.shaderpack.PackGlsl.Decl;
import dev.vesuvian.shaderpack.PackGlsl.Parsed;
import dev.vesuvian.shaderpack.PackGlsl.Stage;
import dev.vesuvian.shaderpack.PackGlsl.Stmt;
import dev.vesuvian.shaderpack.PackGlsl.StmtKind;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

public final class ProgramGlsl {
	public enum Wrapper {
		VANILLA, VANILLA_SHADOW, TERRAIN, COMPOSITE
	}

	public record Member(String name, String type, int arrayLength, int offset) {
	}

	public record Sampler(String name, String type, int binding) {
	}

	public record Attr(String name, String glslType, boolean integer) {
	}

	public static final int BINDING_UNIFORMS = 0, BINDING_PROJECTION = 1, BINDING_TRANSFORMS = 2, BINDING_OVERLAY = 3, FIRST_SAMPLER = 4;
	static final Set<String> PER_DRAW = Set.of("entityColor", "modelViewMatrix", "modelViewMatrixInverse", "projectionMatrix", "projectionMatrixInverse",
			"normalMatrix", "textureMatrix", "chunkOffset", "modelOffset", "colorModulator", "alphaTestRef");
	private static final List<String[]> INTERNAL = List.of(new String[]{"vsv_view", "mat4"}, new String[]{"vsv_proj", "mat4"},
			new String[]{"vsv_viewInv", "mat4"}, new String[]{"vsv_fogColor", "vec4"}, new String[]{"vsv_fogParams", "vec4"}, new String[]{"vsv_misc", "vec4"}, new String[]{"vsv_bob", "mat4"});

	public final String name;
	public final Parsed vertex, fragment;
	public final List<Member> members = new ArrayList<>();
	public int uniformSize;
	public final LinkedHashMap<String, Sampler> samplers = new LinkedHashMap<>();
	private final Map<String, Integer> varyings = new LinkedHashMap<>();
	private final Map<String, Decl> varyingDecls = new HashMap<>();
	public final List<Integer> drawBuffers = new ArrayList<>();
	public final List<Integer> fragLocations = new ArrayList<>();
	public final Map<String, String> consts = new LinkedHashMap<>();
	private final Map<String, Integer> fragOutLocations = new HashMap<>();
	public boolean usesEntityColor, usesOverlay;
	private final int texCoords;
	private final boolean frontColor, fogFragCoord;

	private static final Map<String, String> AUTO_ATTRIBUTES = Map.of("vaPosition", "vec3", "vaColor", "vec4", "vaUV0", "vec2", "vaUV1", "ivec2",
			"vaUV2", "ivec2", "vaNormal", "vec3");
	private static final Map<String, String> AUTO_UNIFORMS = Map.ofEntries(Map.entry("modelViewMatrix", "mat4"), Map.entry("projectionMatrix", "mat4"),
			Map.entry("modelViewMatrixInverse", "mat4"), Map.entry("projectionMatrixInverse", "mat4"), Map.entry("normalMatrix", "mat3"),
			Map.entry("textureMatrix", "mat4"), Map.entry("chunkOffset", "vec3"), Map.entry("modelOffset", "vec3"), Map.entry("colorModulator", "vec4"),
			Map.entry("alphaTestRef", "float"));
	private final List<Decl> autoAttributes = new ArrayList<>();

	private static Decl decl(String name, String type) {
		Decl d = new Decl();
		d.name = name;
		d.type = type;
		return d;
	}

	public ProgramGlsl(String name, Parsed vertex, Parsed fragment) throws PackGlsl.TranslateException {
		this.name = name;
		this.vertex = vertex;
		this.fragment = fragment;
		for (Map.Entry<String, String> e : AUTO_ATTRIBUTES.entrySet()) {
			if (vertex.used.contains(e.getKey()) && !vertex.attributes.containsKey(e.getKey()) && !vertex.uniforms.containsKey(e.getKey())) {
				Decl d = decl(e.getKey(), e.getValue());
				vertex.attributes.put(d.name, d);
				autoAttributes.add(d);
			}
		}
		for (Parsed p : List.of(vertex, fragment)) {
			for (Map.Entry<String, String> e : AUTO_UNIFORMS.entrySet()) {
				if (p.used.contains(e.getKey()) && !p.uniforms.containsKey(e.getKey()) && !p.definedFunctions.contains(e.getKey())) p.uniforms.put(e.getKey(), decl(e.getKey(), e.getValue()));
			}
		}
		if (vertex.usesImages || fragment.usesImages || vertex.usesBuffers || fragment.usesBuffers) throw new PackGlsl.TranslateException("needs images or storage buffers");
		consts.putAll(vertex.consts);
		consts.putAll(fragment.consts);
		TreeMap<String, Decl> all = new TreeMap<>();
		for (Parsed p : List.of(vertex, fragment)) for (Decl d : p.uniforms.values()) if (!PER_DRAW.contains(d.name)) all.putIfAbsent(d.name, d);
		usesEntityColor = vertex.uniforms.containsKey("entityColor") || fragment.uniforms.containsKey("entityColor");
		int offset = 0;
		for (String[] in : INTERNAL) offset = add(in[0], in[1], 0, offset);
		for (Decl d : all.values()) {
			if (PackGlsl.std140(d.type) == null) throw new PackGlsl.TranslateException("uniform " + d.name + " has unsupported type " + d.type);
			offset = add(d.name, d.type, PackGlsl.arrayLength(d.array), offset);
		}
		uniformSize = Math.max(16, (offset + 15) & ~15);
		int binding = FIRST_SAMPLER;
		for (Parsed p : List.of(vertex, fragment)) {
			for (Decl d : p.samplers.values()) {
				if (!samplers.containsKey(d.name)) samplers.put(d.name, new Sampler(d.name, d.type, binding++));
			}
		}
		frontColor = vertex.used.contains("gl_FrontColor") || fragment.used.contains("gl_Color");
		fogFragCoord = vertex.used.contains("gl_FogFragCoord") || fragment.used.contains("gl_FogFragCoord");
		texCoords = Math.max(vertex.texCoordCount, fragment.texCoordCount);
		TreeMap<String, Decl> io = new TreeMap<>();
		for (Decl d : vertex.outs.values()) io.put(d.name, d);
		for (Decl d : fragment.ins.values()) {
			Decl have = io.get(d.name);
			if (have == null) io.put(d.name, d);
			else if (!d.qualifiers.equals(have.qualifiers)) have.qualifiers = merge(have.qualifiers, d.qualifiers);
		}
		int loc = 0;
		if (frontColor) {
			varyings.put("vsv_v_FrontColor", loc);
			loc++;
		}
		if (texCoords > 0) {
			varyings.put("vsv_v_TexCoord", loc);
			loc += texCoords;
		}
		if (fogFragCoord) varyings.put("vsv_v_FogFragCoord", loc++);
		if (usesEntityColor) varyings.put("vsv_v_entityColor", loc++);
		for (Decl d : io.values()) {
			varyings.put(d.name, loc);
			varyingDecls.put(d.name, d);
			loc += PackGlsl.locations(d.type, d.array);
		}
		if (loc > 32) throw new PackGlsl.TranslateException("too many varyings (" + loc + " locations)");
		if (fragment.drawBuffers != null) {
			for (String s : fragment.drawBuffers.split(",")) if (!s.isBlank()) drawBuffers.add(Integer.parseInt(s.trim()));
		}
		if (!fragment.fragOuts.isEmpty()) {
			int next = 0;
			List<Decl> outs = new ArrayList<>(fragment.fragOuts.values());
			for (Decl d : outs) {
				int l = d.location;
				if (l < 0 && d.name.matches("outColor\\d+")) l = Integer.parseInt(d.name.substring(8));
				if (l < 0) {
					while (fragOutLocations.containsValue(next)) next++;
					l = next;
				}
				fragOutLocations.put(d.name, l);
				if (referenced(fragment, d.name)) fragLocations.add(l);
			}
		} else {
			if (fragment.fragDataDynamic) for (int i = 0; i < 8; i++) fragLocations.add(i);
			else fragLocations.addAll(new java.util.TreeSet<>(fragment.fragDataWritten));
		}
		if (drawBuffers.isEmpty()) {
			int max = -1;
			for (int l : fragLocations) max = Math.max(max, l);
			for (int i = 0; i <= max; i++) drawBuffers.add(i);
		}
	}

	private static String merge(String a, String b) {
		StringBuilder s = new StringBuilder(a.startsWith("out") ? "out" : "in");
		for (String q : List.of("flat", "noperspective", "centroid")) if (a.contains(q) || b.contains(q)) s.append(' ').append(q);
		return s.toString();
	}

	private int add(String name, String type, int array, int offset) {
		int[] sa = PackGlsl.std140(type);
		int size = sa[0], align = sa[1];
		if (array > 0) {
			align = 16;
			size = ((size + 15) & ~15) * array;
		}
		offset = (offset + align - 1) / align * align;
		members.add(new Member(name, type, array, offset));
		return offset + size;
	}

	private static boolean referenced(Parsed p, String name) {
		java.util.BitSet skip = new java.util.BitSet();
		for (Stmt s : p.stmts) if (s.kind() == StmtKind.FRAGOUT) skip.set(s.from(), s.end() + 1);
		for (int i = 0; i < p.toks.size(); i++) {
			if (skip.get(i) || p.drop.contains(i)) continue;
			Tok t = p.toks.get(i);
			if (t.t() == T.ID && t.s().equals(name)) return true;
		}
		return false;
	}

	public boolean writes(int location) {
		return fragLocations.contains(location);
	}

	public String vertexSource(Wrapper w, List<Attr> format) {
		return vertexSource(w, format, false);
	}

	public String vertexSource(Wrapper w, List<Attr> format, boolean instanced) {
		usesOverlay = false;
		StringBuilder b = header(vertex, w);
		if (w == Wrapper.VANILLA || w == Wrapper.VANILLA_SHADOW) {
			b.append("layout(std140, set = 0, binding = 1) uniform Projection { mat4 ProjMat; };\n");
			b.append("layout(std140, set = 0, binding = 2) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; vec3 ModelOffset; mat4 TextureMat; };\n");
			if (usesEntityColor) b.append("layout(set = 0, binding = 3) uniform sampler2D Sampler1;\n");
			if (instanced) {
				b.append(INSTANCE_DECLS);
				for (Attr a : format) b.append(a.glslType()).append(" vsv_a_").append(a.name()).append(";\n");
				b.append(instanceFetch(format));
			} else {
				for (int i = 0; i < format.size(); i++) b.append("layout(location = ").append(i).append(") in ").append(format.get(i).glslType()).append(" vsv_a_").append(format.get(i).name()).append(";\n");
			}
		}
		if (w == Wrapper.TERRAIN) b.append("invariant gl_Position;\n");
		b.append(VERTEX_COMPAT);
		for (Decl d : autoAttributes) b.append(d.type).append(' ').append(d.name).append(";\n");
		varyingDecls(b, vertex, true);
		perDrawGlobals(b, vertex);
		b.append(helpers(vertex));
		b.append(body(vertex));
		b.append("\nvoid main() {\n");
		if (instanced) b.append("\tvsv_fetch();\n");
		switch (w) {
			case VANILLA, VANILLA_SHADOW -> vanillaMain(b, format, w == Wrapper.VANILLA_SHADOW);
			case TERRAIN -> b.append(terrainMain());
			case COMPOSITE -> b.append(COMPOSITE_MAIN);
		}
		b.append("\tvsv_ModelViewProjectionMatrix = vsv_ProjectionMatrix * vsv_ModelViewMatrix;\n");
		b.append("\tvsv_NormalMatrix = mat3(vsv_ModelViewMatrix);\n");
		for (String m : List.of("ModelViewMatrix", "ProjectionMatrix", "ModelViewProjectionMatrix")) {
			if (vertex.used.contains("gl_" + m + "Inverse")) b.append("\tvsv_").append(m).append("Inverse = inverse(vsv_").append(m).append(");\n");
			if (vertex.used.contains("gl_" + m + "Transpose")) b.append("\tvsv_").append(m).append("Transpose = transpose(vsv_").append(m).append(");\n");
			if (vertex.used.contains("gl_" + m + "InverseTranspose")) b.append("\tvsv_").append(m).append("InverseTranspose = transpose(inverse(vsv_").append(m).append("));\n");
		}
		if (frontColor) b.append("\tvsv_v_FrontColor = vsv_Color;\n");
		assignAttributes(b, w);
		assignPerDraw(b, vertex, w);
		for (Decl d : fragment.ins.values()) {
			if (!vertex.outs.containsKey(d.name) && PackGlsl.arrayLength(d.array) == 0) b.append("\t").append(PackGlsl.renamed(vertex, d.name)).append(" = ").append(d.type).append("(0);\n");
		}
		b.append("\tvsv_main();\n");
		b.append("\tgl_Position.z *= vsv_misc.x;\n");
		b.append("\tgl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;\n}\n");
		return b.toString();
	}

	public String fragmentSource() {
		StringBuilder b = header(fragment, null);
		b.append(FRAGMENT_COMPAT);
		varyingDecls(b, fragment, false);
		perDrawGlobals(b, fragment);
		boolean legacyOut = fragment.fragOuts.isEmpty();
		if (legacyOut) for (int l : fragLocations) b.append("layout(location = ").append(l).append(") out vec4 vsv_out").append(l).append(";\n");
		b.append(helpers(fragment));
		b.append(body(fragment));
		b.append("\nvoid main() {\n");
		b.append("\tvsv_Fog = vsv_FogParameters(vsv_fogColor, vsv_fogParams.x, vsv_fogParams.y, vsv_fogParams.z, vsv_fogParams.w);\n");
		b.append("\tvsv_ModelViewMatrix = vsv_view;\n\tvsv_ProjectionMatrix = vsv_proj;\n\tvsv_ModelViewProjectionMatrix = vsv_proj * vsv_view;\n");
		b.append("\tvsv_NormalMatrix = mat3(vsv_view);\n");
		assignPerDraw(b, fragment, null);
		b.append("\tvsv_main();\n");
		String first = null;
		if (legacyOut) {
			if (!fragLocations.isEmpty()) first = "vsv_FragData[" + fragLocations.getFirst() + "]";
		} else {
			for (Map.Entry<String, Integer> e : fragOutLocations.entrySet()) if (e.getValue() == 0) first = PackGlsl.renamed(fragment, e.getKey());
		}
		if (first != null) {
			Decl d = null;
			for (Decl x : fragment.fragOuts.values()) if (PackGlsl.renamed(fragment, x.name).equals(first)) d = x;
			if (d == null || d.type.equals("vec4")) b.append("\tif (!vsv_alpha(").append(first).append(".a)) discard;\n");
		}
		if (legacyOut) for (int l : fragLocations) b.append("\tvsv_out").append(l).append(" = vsv_FragData[").append(l).append("];\n");
		b.append("}\n");
		return b.toString();
	}

	private static final String INSTANCE_DECLS = """
			layout(buffer_reference, scalar, buffer_reference_align = 4) readonly buffer VsvInstWords { uint v[]; };
			layout(push_constant) uniform VsvInstPush { VsvInstWords models; VsvInstWords parts; VsvInstWords cubes; VsvInstWords meshes; } vsv_ip;
			""";

	private static String instanceFetch(List<Attr> format) {
		StringBuilder b = new StringBuilder("#define M(n) uintBitsToFloat(vsv_ip.models.v[model + n])\n");
		b.append("""
				void vsv_fetch() {
					uint c = uint(gl_VertexIndex / 24) * 3u;
					uint mesh = vsv_ip.cubes.v[c] * 192u + uint(gl_VertexIndex % 24) * 8u;
					uint next = vsv_ip.cubes.v[c + 1u];
					uint model = vsv_ip.cubes.v[c + 2u] * 30u;
					uint first = vsv_ip.models.v[model + 29u];
					precise vec3 pos = vec3(uintBitsToFloat(vsv_ip.meshes.v[mesh]), uintBitsToFloat(vsv_ip.meshes.v[mesh + 1u]), uintBitsToFloat(vsv_ip.meshes.v[mesh + 2u]));
					vec3 normal = vec3(uintBitsToFloat(vsv_ip.meshes.v[mesh + 5u]), uintBitsToFloat(vsv_ip.meshes.v[mesh + 6u]), uintBitsToFloat(vsv_ip.meshes.v[mesh + 7u]));
					bool unit = vsv_ip.models.v[model + 28u] != 0u;
					for (int i = 0; i < 32 && next != 0xFFFFFFFFu; ++i) {
						uint part = (first + next) * 10u;
						vec3 scale = vec3(uintBitsToFloat(vsv_ip.parts.v[part + 6u]), uintBitsToFloat(vsv_ip.parts.v[part + 7u]), uintBitsToFloat(vsv_ip.parts.v[part + 8u]));
						if (scale != vec3(1.0)) {
							pos = scale * pos;
							normal /= scale + vec3(equal(scale, vec3(0.0)));
							unit = false;
						}
						vec3 angle = vec3(uintBitsToFloat(vsv_ip.parts.v[part + 3u]), uintBitsToFloat(vsv_ip.parts.v[part + 4u]), uintBitsToFloat(vsv_ip.parts.v[part + 5u]));
						if (angle.x != 0.0) {
							precise float co = cos(angle.x), si = sin(angle.x);
							pos = vec3(pos.x, co * pos.y - si * pos.z, si * pos.y + co * pos.z);
							normal = vec3(normal.x, co * normal.y - si * normal.z, si * normal.y + co * normal.z);
						}
						if (angle.y != 0.0) {
							precise float co = cos(angle.y), si = sin(angle.y);
							pos = vec3(co * pos.x + si * pos.z, pos.y, co * pos.z - si * pos.x);
							normal = vec3(co * normal.x + si * normal.z, normal.y, co * normal.z - si * normal.x);
						}
						if (angle.z != 0.0) {
							precise float co = cos(angle.z), si = sin(angle.z);
							pos = vec3(co * pos.x - si * pos.y, si * pos.x + co * pos.y, pos.z);
							normal = vec3(co * normal.x - si * normal.y, si * normal.x + co * normal.y, normal.z);
						}
						pos = pos + vec3(uintBitsToFloat(vsv_ip.parts.v[part]), uintBitsToFloat(vsv_ip.parts.v[part + 1u]), uintBitsToFloat(vsv_ip.parts.v[part + 2u]));
						next = vsv_ip.parts.v[part + 9u];
					}
				""");
		for (Attr a : format) {
			switch (a.name()) {
				case "Position" -> b.append("""
							precise vec3 root = vec3(M(9u), M(10u), M(11u));
							root = vec3(M(6u), M(7u), M(8u)) * pos.z + root;
							root = vec3(M(3u), M(4u), M(5u)) * pos.y + root;
							root = vec3(M(0u), M(1u), M(2u)) * pos.x + root;
							vsv_a_Position = root;
						""");
				case "Color" -> b.append("\tvsv_a_Color = unpackUnorm4x8(vsv_ip.models.v[model + 25u]);\n");
				case "UV0" -> b.append("\tvsv_a_UV0 = vec2(M(21u), M(22u)) + vec2(M(23u), M(24u)) * vec2(uintBitsToFloat(vsv_ip.meshes.v[mesh + 3u]), uintBitsToFloat(vsv_ip.meshes.v[mesh + 4u]));\n");
				case "UV1" -> b.append("\tvsv_a_UV1 = ").append(a.glslType()).append("(ivec2(vsv_ip.models.v[model + 27u] & 0xFFFFu, vsv_ip.models.v[model + 27u] >> 16));\n");
				case "UV2" -> b.append("\tvsv_a_UV2 = ").append(a.glslType()).append("(ivec2(vsv_ip.models.v[model + 26u] & 0xFFFFu, vsv_ip.models.v[model + 26u] >> 16));\n");
				case "Normal" -> b.append("""
							vec3 n = mat3(M(12u), M(13u), M(14u), M(15u), M(16u), M(17u), M(18u), M(19u), M(20u)) * normal;
							if (!unit) n = normalize(n);
							vsv_a_Normal = trunc(clamp(n, -1.0, 1.0) * 127.0) / 127.0;
						""");
				default -> b.append("\tvsv_a_").append(a.name()).append(" = ").append(a.glslType()).append("(0);\n");
			}
		}
		return b.append("}\n#undef M\n").toString();
	}

	private StringBuilder header(Parsed p, Wrapper w) {
		StringBuilder b = new StringBuilder("#version 460 core\n");
		if (w == Wrapper.TERRAIN || w == Wrapper.VANILLA || w == Wrapper.VANILLA_SHADOW) b.append("#extension GL_EXT_buffer_reference : require\n#extension GL_EXT_scalar_block_layout : require\n");
		b.append("layout(constant_id = 0) const int VSV_ALPHA_FUNC = 0;\nlayout(constant_id = 1) const float VSV_ALPHA_REF = 0.1;\n");
		b.append("layout(std140, set = 0, binding = 0) uniform VsvU {\n");
		for (Member m : members) {
			boolean internal = m.name.startsWith("vsv_");
			if (!internal && !p.uniforms.containsKey(m.name)) continue;
			b.append("\tlayout(offset = ").append(m.offset).append(") ").append(m.type).append(' ').append(PackGlsl.renamed(p, m.name));
			if (m.arrayLength > 0) b.append('[').append(m.arrayLength).append(']');
			b.append(";\n");
		}
		b.append("};\n");
		if (w == Wrapper.TERRAIN) b.append(TERRAIN_DECLS);
		return b;
	}

	private void varyingDecls(StringBuilder b, Parsed p, boolean vs) {
		String dir = vs ? "out" : "in";
		if (frontColor) b.append("layout(location = ").append(varyings.get("vsv_v_FrontColor")).append(") ").append(dir).append(" vec4 vsv_v_FrontColor;\n");
		if (texCoords > 0) b.append("layout(location = ").append(varyings.get("vsv_v_TexCoord")).append(") ").append(dir).append(" vec4 vsv_v_TexCoord[").append(texCoords).append("];\n");
		if (fogFragCoord) b.append("layout(location = ").append(varyings.get("vsv_v_FogFragCoord")).append(") ").append(dir).append(" float vsv_v_FogFragCoord;\n");
		if (usesEntityColor) b.append("layout(location = ").append(varyings.get("vsv_v_entityColor")).append(") flat ").append(dir).append(" vec4 vsv_v_entityColor;\n");
		if (vs) {
			for (Decl d : fragment.ins.values()) {
				if (vertex.outs.containsKey(d.name)) continue;
				b.append("layout(location = ").append(varyings.get(d.name)).append(") ").append(quals(d.name, true)).append(' ').append(d.type).append(' ')
						.append(PackGlsl.renamed(p, d.name)).append(d.array).append(";\n");
			}
		}
	}

	private String quals(String name, boolean out) {
		Decl d = varyingDecls.get(name);
		String q = d == null ? "" : d.qualifiers.replaceFirst("^(in|out)\\s*", "");
		if (d != null && PackGlsl.isInteger(d.type) && !q.contains("flat")) q = (q + " flat").trim();
		return (q.isEmpty() ? "" : q + " ") + (out ? "out" : "in");
	}

	private void perDrawGlobals(StringBuilder b, Parsed p) {
		for (Decl d : p.uniforms.values()) {
			if (!PER_DRAW.contains(d.name)) continue;
			b.append(d.type).append(' ').append(d.name).append(d.array).append(";\n");
		}
	}

	private void assignPerDraw(StringBuilder b, Parsed p, Wrapper w) {
		for (Decl d : p.uniforms.values()) {
			String v = switch (d.name) {
				case "entityColor" -> p.stage == Stage.VERTEX ? (w != Wrapper.TERRAIN && w != Wrapper.COMPOSITE && usesOverlay ? "vsv_overlayColor" : "vec4(0.0)") : "vsv_v_entityColor";
				case "modelViewMatrix" -> "vsv_ModelViewMatrix";
				case "modelViewMatrixInverse" -> "inverse(vsv_ModelViewMatrix)";
				case "projectionMatrix" -> "vsv_ProjectionMatrix";
				case "projectionMatrixInverse" -> "inverse(vsv_ProjectionMatrix)";
				case "normalMatrix" -> "mat3(transpose(inverse(vsv_ModelViewMatrix)))";
				case "textureMatrix" -> "vsv_TextureMatrix[0]";
				case "chunkOffset", "modelOffset" -> p.stage == Stage.VERTEX ? "vsv_chunkOffset" : "vec3(0.0)";
				case "colorModulator" -> "vec4(1.0)";
				case "alphaTestRef" -> "VSV_ALPHA_REF";
				default -> null;
			};
			if (v != null) b.append('\t').append(d.name).append(" = ").append(d.type).append('(').append(v).append(");\n");
		}
		if (p.stage == Stage.VERTEX && usesEntityColor) {
			b.append("\tvsv_v_entityColor = ").append(w != Wrapper.TERRAIN && w != Wrapper.COMPOSITE && usesOverlay ? "vsv_overlayColor" : "vec4(0.0)").append(";\n");
		}
	}

	private void assignAttributes(StringBuilder b, Wrapper w) {
		for (Decl d : vertex.attributes.values()) {
			String canon = switch (d.name) {
				case "vaPosition" -> "vec4(vsv_local, 1.0)";
				case "vaColor" -> "vsv_Color";
				case "vaUV0" -> "vsv_MultiTexCoord0";
				case "vaUV1" -> "vsv_overlay";
				case "vaUV2" -> "vsv_MultiTexCoord2";
				case "vaNormal" -> "vec4(vsv_Normal, 0.0)";
				case "mc_Entity" -> "vsv_entity";
				case "mc_midTexCoord" -> "vsv_midTexCoord";
				case "at_tangent" -> "vsv_tangent";
				case "at_midBlock" -> "vsv_midBlock";
				default -> "vec4(0.0)";
			};
			String target = PackGlsl.renamed(vertex, d.name);
			String type = d.type;
			boolean scalar = !type.contains("vec") && !type.contains("mat");
			b.append('\t').append(target).append(" = ").append(type).append('(').append(canon).append(scalar ? ".x" : "").append(");\n");
		}
	}

	private void vanillaMain(StringBuilder b, List<Attr> format, boolean shadow) {
		Map<String, Attr> f = new HashMap<>();
		for (Attr a : format) f.put(a.name(), a);
		b.append("\tvec3 vsv_local = ").append(f.containsKey("Position") ? "vsv_a_Position" : "vec3(0.0)").append(";\n");
		b.append("\tvsv_chunkOffset = vec3(0.0);\n");
		b.append("\tvsv_Vertex = vec4(vsv_local, 1.0);\n");
		b.append("\tvsv_Color = ").append(f.containsKey("Color") ? "vsv_a_Color * ColorModulator" : "ColorModulator").append(";\n");
		b.append("\tvsv_MultiTexCoord0 = ").append(f.containsKey("UV0") ? "vec4(vsv_a_UV0, 0.0, 1.0)" : "vec4(0.0, 0.0, 0.0, 1.0)").append(";\n");
		b.append("\tvsv_overlay = ").append(f.containsKey("UV1") ? "vec4(vec2(vsv_a_UV1), 0.0, 1.0)" : "vec4(0.0, 10.0, 0.0, 1.0)").append(";\n");
		b.append("\tvsv_MultiTexCoord2 = ").append(f.containsKey("UV2") ? "vec4(vec2(vsv_a_UV2), 0.0, 1.0)" : "vec4(240.0, 240.0, 0.0, 1.0)").append(";\n");
		b.append("\tvsv_MultiTexCoord1 = vsv_MultiTexCoord2;\n");
		b.append("\tvsv_Normal = ").append(f.containsKey("Normal") ? "vsv_a_Normal" : "vec3(0.0, 0.0, 1.0)").append(";\n");
		b.append(shadow ? "\tvsv_ModelViewMatrix = vsv_view * vsv_viewInv * ModelViewMat;\n\tvsv_ProjectionMatrix = vsv_proj;\n"
				: "\tif (vsv_misc.y > 0.5) {\n\t\tvsv_ModelViewMatrix = ModelViewMat;\n\t\tvsv_ProjectionMatrix = ProjMat;\n\t} else {\n\t\tvsv_ModelViewMatrix = vsv_bob * ModelViewMat;\n\t\tvsv_ProjectionMatrix = vsv_proj;\n\t}\n");
		b.append("\tvsv_TextureMatrix[0] = TextureMat;\n");
		b.append("\tvsv_TextureMatrix[1] = VSV_LIGHTMAP_MATRIX;\n");
		b.append("\tvsv_entity = vec4(-1.0, -1.0, 0.0, 0.0);\n\tvsv_midTexCoord = vsv_MultiTexCoord0;\n");
		b.append("\tvsv_tangent = vec4(1.0, 0.0, 0.0, 1.0);\n\tvsv_midBlock = vec4(0.0);\n");
		usesOverlay = f.containsKey("UV1");
		if (usesEntityColor) {
			if (usesOverlay) {
				b.append("\tvec4 vsv_ov = texelFetch(Sampler1, vsv_a_UV1, 0);\n");
				b.append("\tvec4 vsv_overlayColor = vec4(vsv_ov.rgb, 1.0 - vsv_ov.a);\n");
			}
		}
	}

	private String helpers(Parsed p) {
		StringBuilder b = new StringBuilder();
		for (String[] h : HELPERS) {
			String original = h[0];
			if (p.definedFunctions.contains(original)) continue;
			if (!p.used.contains(original)) continue;
			for (String line : h[1].split("\n")) {
				if (p.stage != Stage.FRAGMENT && line.contains("float b)")) continue;
				b.append(line).append('\n');
			}
		}
		return b.toString();
	}

	private String body(Parsed p) {
		Map<String, String> r = PackGlsl.renames(p, p.definedFunctions);
		List<Tok> t = p.toks;
		Map<Integer, Stmt> starts = new HashMap<>();
		for (Stmt s : p.stmts) starts.put(s.from(), s);
		StringBuilder b = new StringBuilder(t.size() * 4);
		for (int i = 0; i < t.size(); i++) {
			Stmt s = starts.get(i);
			if (s != null) {
				b.append(statement(p, s));
				i = s.end();
				continue;
			}
			Tok k = t.get(i);
			if (p.drop.contains(i)) {
				b.append('\n');
				continue;
			}
			if (k.t() == T.ID) b.append(PackGlsl.rename(p, r, i));
			else b.append(k.s());
		}
		return b.toString();
	}

	private String statement(Parsed p, Stmt s) {
		StringBuilder b = new StringBuilder();
		for (Decl d : s.decls()) {
			String n = PackGlsl.renamed(p, d.name);
			switch (s.kind()) {
				case UNIFORM -> {
					Sampler sm = samplers.get(d.name);
					if (sm != null && p.samplers.containsKey(d.name)) {
						String layout = d.layout.isEmpty() || !d.type.contains("image") ? "" : d.layout.replaceAll("binding\\s*=\\s*\\d+", "").replaceAll(",\\s*$", "") + ", ";
						b.append("layout(").append(layout).append("set = 0, binding = ").append(sm.binding()).append(") uniform ").append(d.type).append(' ').append(n).append(d.array).append(";\n");
					}
				}
				case ATTRIBUTE -> b.append(d.type).append(' ').append(n).append(d.array).append(";\n");
				case IO -> {
					Integer loc = varyings.get(d.name);
					if (loc == null) continue;
					b.append("layout(location = ").append(loc).append(") ").append(quals(d.name, p.stage == Stage.VERTEX)).append(' ').append(d.type).append(' ').append(n).append(d.array).append(";\n");
				}
				case FRAGOUT -> b.append("layout(location = ").append(fragOutLocations.get(d.name)).append(") out ").append(d.type).append(' ').append(n).append(d.array).append(";\n");
			}
		}
		return b.toString();
	}

	private static final String VERTEX_COMPAT = """
			const mat4 VSV_LIGHTMAP_MATRIX = mat4(vec4(0.00390625, 0.0, 0.0, 0.0), vec4(0.0, 0.00390625, 0.0, 0.0), vec4(0.0, 0.0, 0.00390625, 0.0), vec4(0.03125, 0.03125, 0.03125, 1.0));
			vec4 vsv_Vertex = vec4(0.0, 0.0, 0.0, 1.0);
			vec4 vsv_Color = vec4(1.0);
			vec4 vsv_SecondaryColor = vec4(0.0);
			vec3 vsv_Normal = vec3(0.0, 0.0, 1.0);
			vec4 vsv_MultiTexCoord0 = vec4(0.0, 0.0, 0.0, 1.0);
			vec4 vsv_MultiTexCoord1 = vec4(0.0, 0.0, 0.0, 1.0);
			vec4 vsv_overlay = vec4(0.0, 10.0, 0.0, 1.0);
			vec4 vsv_MultiTexCoord2 = vec4(0.0, 0.0, 0.0, 1.0);
			vec4 vsv_MultiTexCoord3 = vec4(0.0, 0.0, 0.0, 1.0);
			vec4 vsv_MultiTexCoord4 = vec4(0.0, 0.0, 0.0, 1.0);
			vec4 vsv_MultiTexCoord5 = vec4(0.0, 0.0, 0.0, 1.0);
			vec4 vsv_MultiTexCoord6 = vec4(0.0, 0.0, 0.0, 1.0);
			vec4 vsv_MultiTexCoord7 = vec4(0.0, 0.0, 0.0, 1.0);
			float vsv_FogCoord = 0.0;
			vec4 vsv_BackColor, vsv_FrontSecondaryColor, vsv_BackSecondaryColor;
			mat4 vsv_ModelViewMatrix = mat4(1.0), vsv_ProjectionMatrix = mat4(1.0), vsv_ModelViewProjectionMatrix = mat4(1.0);
			mat4 vsv_ModelViewMatrixInverse, vsv_ProjectionMatrixInverse, vsv_ModelViewProjectionMatrixInverse;
			mat4 vsv_ModelViewMatrixTranspose, vsv_ProjectionMatrixTranspose, vsv_ModelViewProjectionMatrixTranspose;
			mat4 vsv_ModelViewMatrixInverseTranspose, vsv_ProjectionMatrixInverseTranspose, vsv_ModelViewProjectionMatrixInverseTranspose;
			mat4 vsv_TextureMatrix[8] = mat4[8](mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0));
			mat3 vsv_NormalMatrix = mat3(1.0);
			vec3 vsv_chunkOffset = vec3(0.0);
			vec4 vsv_entity = vec4(-1.0, -1.0, 0.0, 0.0), vsv_midTexCoord = vec4(0.0), vsv_tangent = vec4(1.0, 0.0, 0.0, 1.0), vsv_midBlock = vec4(0.0);
			struct vsv_FogParameters { vec4 color; float density; float start; float end; float scale; };
			vsv_FogParameters vsv_Fog;
			vec4 vsv_ftransform() { return vsv_ModelViewProjectionMatrix * vsv_Vertex; }
			vec3 vsv_safeNormalize(vec3 v, vec3 f) { float l = dot(v, v); return l > 1e-20 ? v * inversesqrt(l) : f; }
			""";

	private static final String FRAGMENT_COMPAT = """
			vec4 vsv_FragData[8];
			vec4 vsv_SecondaryColorIn = vec4(0.0);
			mat4 vsv_ModelViewMatrix, vsv_ProjectionMatrix, vsv_ModelViewProjectionMatrix;
			mat4 vsv_ModelViewMatrixInverse, vsv_ProjectionMatrixInverse;
			mat4 vsv_TextureMatrix[8] = mat4[8](mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0));
			mat3 vsv_NormalMatrix;
			struct vsv_FogParameters { vec4 color; float density; float start; float end; float scale; };
			vsv_FogParameters vsv_Fog;
			bool vsv_alpha(float a) {
				switch (VSV_ALPHA_FUNC) {
					case 1: return a > VSV_ALPHA_REF;
					case 2: return a >= VSV_ALPHA_REF;
					case 3: return a < VSV_ALPHA_REF;
					case 4: return a <= VSV_ALPHA_REF;
					case 5: return a == VSV_ALPHA_REF;
					case 6: return a != VSV_ALPHA_REF;
					case 7: return false;
				}
				return true;
			}
			""";

	private static final String[][] HELPERS = {
			{"texture2D", "vec4 vsv_texture2D(sampler2D s, vec2 c) { return texture(s, c); }\nvec4 vsv_texture2D(sampler2D s, vec2 c, float b) { return texture(s, c, b); }\nuvec4 vsv_texture2D(usampler2D s, vec2 c) { return texture(s, c); }\nivec4 vsv_texture2D(isampler2D s, vec2 c) { return texture(s, c); }"},
			{"texture2DLod", "vec4 vsv_texture2DLod(sampler2D s, vec2 c, float l) { return textureLod(s, c, l); }"},
			{"texture2DLodEXT", "vec4 vsv_texture2DLodEXT(sampler2D s, vec2 c, float l) { return textureLod(s, c, l); }"},
			{"texture2DGrad", "vec4 vsv_texture2DGrad(sampler2D s, vec2 c, vec2 x, vec2 y) { return textureGrad(s, c, x, y); }"},
			{"texture2DGradARB", "vec4 vsv_texture2DGradARB(sampler2D s, vec2 c, vec2 x, vec2 y) { return textureGrad(s, c, x, y); }"},
			{"texture2DGradEXT", "vec4 vsv_texture2DGradEXT(sampler2D s, vec2 c, vec2 x, vec2 y) { return textureGrad(s, c, x, y); }"},
			{"texture2DProj", "vec4 vsv_texture2DProj(sampler2D s, vec3 c) { return textureProj(s, c); }\nvec4 vsv_texture2DProj(sampler2D s, vec4 c) { return textureProj(s, c); }"},
			{"texture2DProjLod", "vec4 vsv_texture2DProjLod(sampler2D s, vec3 c, float l) { return textureProjLod(s, c, l); }\nvec4 vsv_texture2DProjLod(sampler2D s, vec4 c, float l) { return textureProjLod(s, c, l); }"},
			{"texture3D", "vec4 vsv_texture3D(sampler3D s, vec3 c) { return texture(s, c); }\nvec4 vsv_texture3D(sampler3D s, vec3 c, float b) { return texture(s, c, b); }"},
			{"texture3DLod", "vec4 vsv_texture3DLod(sampler3D s, vec3 c, float l) { return textureLod(s, c, l); }"},
			{"texture3DGrad", "vec4 vsv_texture3DGrad(sampler3D s, vec3 c, vec3 x, vec3 y) { return textureGrad(s, c, x, y); }"},
			{"textureCube", "vec4 vsv_textureCube(samplerCube s, vec3 c) { return texture(s, c); }"},
			{"textureCubeLod", "vec4 vsv_textureCubeLod(samplerCube s, vec3 c, float l) { return textureLod(s, c, l); }"},
			{"texture1D", "vec4 vsv_texture1D(sampler1D s, float c) { return texture(s, c); }"},
			{"texture1DLod", "vec4 vsv_texture1DLod(sampler1D s, float c, float l) { return textureLod(s, c, l); }"},
			{"shadow2D", "vec4 vsv_shadow2D(sampler2DShadow s, vec3 c) { return vec4(texture(s, c)); }\nvec4 vsv_shadow2D(sampler2DShadow s, vec3 c, float b) { return vec4(texture(s, c, b)); }"},
			{"shadow2DLod", "vec4 vsv_shadow2DLod(sampler2DShadow s, vec3 c, float l) { return vec4(textureLod(s, c, l)); }"},
			{"shadow2DProj", "vec4 vsv_shadow2DProj(sampler2DShadow s, vec4 c) { return vec4(textureProj(s, c)); }"},
			{"shadow2DGradARB", "vec4 vsv_shadow2DGradARB(sampler2DShadow s, vec3 c, vec2 x, vec2 y) { return vec4(textureGrad(s, c, x, y)); }"},
			{"texelFetch2D", "vec4 vsv_texelFetch2D(sampler2D s, ivec2 c, int l) { return texelFetch(s, c, l); }"},
			{"texelFetch3D", "vec4 vsv_texelFetch3D(sampler3D s, ivec3 c, int l) { return texelFetch(s, c, l); }"},
			{"texture2DRect", "vec4 vsv_texture2DRect(sampler2D s, vec2 c) { return texelFetch(s, ivec2(c), 0); }"},
	};

	private static final String TERRAIN_DECLS = """
			struct VsvSection {
			    ivec3 origin; uint flags; vec3 boundsMin; uint fadeStart; vec3 boundsMax; float fadeDuration;
			    uint firstVertex; uint quads[14]; uint translucentQuads; uint translucentFirstIndex; uint tripwireQuads; uint pad0; uint pad1;
			};
			layout(buffer_reference, scalar, buffer_reference_align = 16) readonly buffer VsvSections { VsvSection s[]; };
			layout(buffer_reference, scalar, buffer_reference_align = 4) readonly buffer VsvWords { uint w[]; };
			layout(buffer_reference, std140, buffer_reference_align = 16) readonly buffer VsvGlobals { ivec3 CameraBlockPos; vec3 CameraOffset; };
			layout(push_constant) uniform VsvPush { VsvSections sections; VsvWords vertices; VsvGlobals globals; uint flags; } vsv_pc;
			""";

	private String terrainMain() {
		boolean quad = vertex.attributes.containsKey("at_tangent") || vertex.attributes.containsKey("mc_midTexCoord");
		boolean entity = vertex.attributes.containsKey("mc_Entity"), midBlock = vertex.attributes.containsKey("at_midBlock");
		StringBuilder b = new StringBuilder();
		b.append("""
					uint vsv_vi = uint(gl_VertexIndex), vsv_q = vsv_vi & ~3u;
					VsvSection vsv_s = vsv_pc.sections.s[gl_InstanceIndex];
					uint vsv_at = vsv_vi * 5u;
					uint w0 = vsv_pc.vertices.w[vsv_at], w1 = vsv_pc.vertices.w[vsv_at + 1u], w2 = vsv_pc.vertices.w[vsv_at + 2u], w3 = vsv_pc.vertices.w[vsv_at + 3u], w4 = vsv_pc.vertices.w[vsv_at + 4u];
					vec3 vsv_local = vec3(w0 & 0xFFFFu, w0 >> 16, w1 & 0xFFFFu) / 2048.0 - 8.0;
					vec2 vsv_uv = vec2(w2 & 0xFFFFu, w2 >> 16) / 65536.0;
					vsv_chunkOffset = vec3(vsv_s.origin - vsv_pc.globals.CameraBlockPos) + vsv_pc.globals.CameraOffset;
					vsv_Vertex = vec4(vsv_local + vsv_chunkOffset, 1.0);
					vsv_Color = unpackUnorm4x8(w3);
					vsv_MultiTexCoord0 = vec4(vsv_uv, 0.0, 1.0);
					vsv_MultiTexCoord2 = vec4(float(w4 & 0xFFu), float((w4 >> 8) & 0xFFu), 0.0, 1.0);
					vsv_MultiTexCoord1 = vsv_MultiTexCoord2;
					uint vsv_face = (w1 >> 16) & 0xFFu;
					vec3 vsv_n = vsv_face == 0u ? vec3(0, -1, 0) : vsv_face == 1u ? vec3(0, 1, 0) : vsv_face == 2u ? vec3(0, 0, -1) : vsv_face == 3u ? vec3(0, 0, 1)
							: vsv_face == 4u ? vec3(-1, 0, 0) : vec3(1, 0, 0);
				""");
		if (quad) {
			b.append("""
						vec3 vsv_p[4]; vec2 vsv_t[4];
						for (uint i = 0u; i < 4u; i++) {
							uint a = (vsv_q + i) * 5u;
							uint x0 = vsv_pc.vertices.w[a], x1 = vsv_pc.vertices.w[a + 1u], x2 = vsv_pc.vertices.w[a + 2u];
							vsv_p[i] = vec3(x0 & 0xFFFFu, x0 >> 16, x1 & 0xFFFFu) / 2048.0 - 8.0;
							vsv_t[i] = vec2(x2 & 0xFFFFu, x2 >> 16) / 65536.0;
						}
						if (vsv_face >= 6u) vsv_n = vsv_safeNormalize(cross(vsv_p[2] - vsv_p[0], vsv_p[3] - vsv_p[1]), vec3(0.0, 1.0, 0.0));
						vec3 vsv_e1 = vsv_p[1] - vsv_p[0], vsv_e2 = vsv_p[2] - vsv_p[0];
						vec2 vsv_d1 = vsv_t[1] - vsv_t[0], vsv_d2 = vsv_t[2] - vsv_t[0];
						float vsv_det = vsv_d1.x * vsv_d2.y - vsv_d2.x * vsv_d1.y;
						vec3 vsv_tg = abs(vsv_det) < 1e-12 ? vec3(1.0, 0.0, 0.0) : vsv_safeNormalize((vsv_e1 * vsv_d2.y - vsv_e2 * vsv_d1.y) / vsv_det, vec3(1.0, 0.0, 0.0));
						vec3 vsv_bt = abs(vsv_det) < 1e-12 ? vec3(0.0, 1.0, 0.0) : (vsv_e2 * vsv_d1.x - vsv_e1 * vsv_d2.x) / vsv_det;
						vsv_tangent = vec4(vsv_tg, dot(cross(vsv_n, vsv_tg), vsv_bt) < 0.0 ? -1.0 : 1.0);
						vsv_midTexCoord = vec4((vsv_t[0] + vsv_t[1] + vsv_t[2] + vsv_t[3]) * 0.25, 0.0, 1.0);
					""");
		} else {
			b.append("""
						if (vsv_face >= 6u) {
							vec3 vsv_p[4];
							for (uint i = 0u; i < 4u; i++) {
								uint a = (vsv_q + i) * 5u;
								uint x0 = vsv_pc.vertices.w[a], x1 = vsv_pc.vertices.w[a + 1u];
								vsv_p[i] = vec3(x0 & 0xFFFFu, x0 >> 16, x1 & 0xFFFFu) / 2048.0 - 8.0;
							}
							vsv_n = vsv_safeNormalize(cross(vsv_p[2] - vsv_p[0], vsv_p[3] - vsv_p[1]), vec3(0.0, 1.0, 0.0));
						}
					""");
		}
		if (entity) {
			b.append("""
						uint vsv_id = vsv_pc.vertices.w[vsv_q * 5u + 4u] >> 16;
						uint vsv_fl = vsv_pc.vertices.w[vsv_q * 5u + 14u] >> 16;
						vsv_entity = vec4(vsv_id == 0xFFFFu ? -1.0 : float(vsv_id), (vsv_fl & 1u) != 0u ? 1.0 : -1.0, 0.0, 0.0);
					""");
		}
		if (midBlock) {
			b.append("""
						uint vsv_bp = vsv_pc.vertices.w[vsv_q * 5u + 9u] >> 16;
						vec3 vsv_block = vec3(vsv_bp & 15u, (vsv_bp >> 4) & 15u, (vsv_bp >> 8) & 15u) + 0.5;
						vsv_midBlock = vec4((vsv_block - vsv_local) * 64.0, float((vsv_bp >> 12) & 15u));
					""");
		}
		b.append("""
					vsv_Normal = vsv_n;
					vsv_ModelViewMatrix = vsv_view;
					vsv_ProjectionMatrix = vsv_proj;
					vsv_TextureMatrix[1] = VSV_LIGHTMAP_MATRIX;
				""");
		return b.toString();
	}

	private static final String COMPOSITE_MAIN = """
				vec2 vsv_c = vec2[6](vec2(0.0, 0.0), vec2(1.0, 0.0), vec2(1.0, 1.0), vec2(0.0, 0.0), vec2(1.0, 1.0), vec2(0.0, 1.0))[gl_VertexIndex % 6];
				vec3 vsv_local = vec3(vsv_c, 0.0);
				vsv_Vertex = vec4(vsv_c, 0.0, 1.0);
				vsv_MultiTexCoord0 = vec4(vsv_c, 0.0, 1.0);
				vsv_Color = vec4(1.0);
				vsv_ModelViewMatrix = mat4(1.0);
				vsv_ProjectionMatrix = mat4(vec4(2.0, 0.0, 0.0, 0.0), vec4(0.0, 2.0, 0.0, 0.0), vec4(0.0, 0.0, -1.0, 0.0), vec4(-1.0, -1.0, 0.0, 1.0));
			""";
}
