package dev.vesuvian.shaderpack;

import dev.vesuvian.shaderpack.GlslLex.T;
import dev.vesuvian.shaderpack.GlslLex.Tok;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class PackGlsl {
	public enum Stage {
		VERTEX, GEOMETRY, FRAGMENT, COMPUTE
	}

	public static final class TranslateException extends Exception {
		public TranslateException(String m) {
			super(m);
		}
	}

	static final class Decl {
		String type, name, array = "", qualifiers = "", layout = "";
		int location = -1;
	}

	enum StmtKind {
		UNIFORM, ATTRIBUTE, IO, FRAGOUT
	}

	record Stmt(int from, int end, StmtKind kind, List<Decl> decls) {
	}

	static final class Parsed {
		final List<Stmt> stmts = new ArrayList<>();
		Stage stage;
		int version;
		boolean legacy;
		List<Tok> toks;
		final Map<Integer, String> replace = new HashMap<>();
		final Set<Integer> drop = new HashSet<>();
		final LinkedHashMap<String, Decl> uniforms = new LinkedHashMap<>(), samplers = new LinkedHashMap<>(), attributes = new LinkedHashMap<>();
		final LinkedHashMap<String, Decl> outs = new LinkedHashMap<>(), ins = new LinkedHashMap<>(), fragOuts = new LinkedHashMap<>();
		final Set<String> used = new HashSet<>();
		final Set<String> definedFunctions = new HashSet<>();
		String drawBuffers;
		final Map<String, String> consts = new LinkedHashMap<>();
		final Set<Integer> fragDataWritten = new HashSet<>();
		boolean fragDataDynamic, usesImages, usesBuffers;
		int texCoordCount;
		final Map<String, String> localSize = new HashMap<>();
	}

	private static final Pattern INCLUDE = Pattern.compile("^[ \\t]*#[ \\t]*include[ \\t]+[\"<]([^\">]+)[\">].*$", Pattern.MULTILINE);
	private static final Pattern VERSION = Pattern.compile("^[ \\t]*#[ \\t]*version[ \\t]+(\\d+)[ \\t]*(\\w*).*$", Pattern.MULTILINE);
	private static final Pattern EXTENSION = Pattern.compile("^[ \\t]*#[ \\t]*extension\\b.*$", Pattern.MULTILINE);
	private static final Pattern DRAWBUFFERS = Pattern.compile("DRAWBUFFERS\\s*:\\s*(\\d+)");
	private static final Pattern RENDERTARGETS = Pattern.compile("RENDERTARGETS\\s*:\\s*([\\d,\\s]+\\d)");
	private static final Pattern CONST_DIRECTIVE = Pattern.compile("const\\s+(int|bool|float|vec2|vec3|vec4|ivec2|ivec3)\\s+(\\w+)\\s*=\\s*([^;]+);");
	private static final Pattern OLD_DIRECTIVE = Pattern.compile("\\b(SHADOWRES|SHADOWFOV|SHADOWHPL|WETNESSHL|DRYNESSHL|(?:GCOLOR|GDEPTH|GNORMAL|COMPOSITE|GAUX[1-4]|COLORTEX\\d+)FORMAT)\\s*:\\s*([\\w.]+)");

	static final Set<String> QUALIFIERS = Set.of("const", "uniform", "in", "out", "inout", "attribute", "varying", "flat", "smooth", "noperspective",
			"centroid", "invariant", "precise", "highp", "mediump", "lowp", "readonly", "writeonly", "coherent", "volatile", "restrict", "buffer",
			"shared", "patch", "sample");
	private static final Set<String> LEGACY_RESERVED = Set.of("sample", "patch", "buffer", "shared", "filter", "input", "output", "common", "partition",
			"active", "resource", "subroutine", "smooth", "flat", "noperspective", "centroid", "layout", "precise", "double", "half", "fixed", "long",
			"short", "superp", "sampler", "texture1D", "texture2D", "texture3D", "textureCube", "image2D", "image3D", "dvec2", "dvec3", "dvec4");
	private static final Set<String> VK_RESERVED = Set.of("sampler", "samplerShadow", "texture1D", "texture2D", "texture3D", "textureCube",
			"texture2DArray", "subpassInput", "textureBuffer");
	private static final Set<String> BUILTIN_460 = Set.of("round", "trunc", "roundEven", "isnan", "isinf", "sinh", "cosh", "tanh", "asinh", "acosh",
			"atanh", "modf", "floatBitsToInt", "floatBitsToUint", "intBitsToFloat", "uintBitsToFloat", "packUnorm2x16", "packSnorm2x16", "packUnorm4x8",
			"packSnorm4x8", "unpackUnorm2x16", "unpackSnorm2x16", "unpackUnorm4x8", "unpackSnorm4x8", "packHalf2x16", "unpackHalf2x16", "determinant",
			"inverse", "texture", "textureLod", "textureGrad", "texelFetch", "textureSize", "fma", "frexp", "ldexp", "bitfieldExtract", "bitfieldInsert",
			"bitfieldReverse", "bitCount", "findLSB", "findMSB", "textureGather", "textureOffset", "textureProj", "textureQueryLod", "saturate",
			"mod289", "outerProduct", "dFdxFine", "dFdyFine", "fwidthFine", "packDouble2x32", "interpolateAtCentroid", "smoothstep", "clamp", "mix");

	private PackGlsl() {
	}

	public static String inline(PackFiles files, String path, int depth, List<String> missing) {
		String src = files.read(path);
		if (src == null) {
			missing.add(path);
			return "";
		}
		src = src.replace("\r\n", "\n").replace('\r', '\n');
		if (depth > 10) return src;
		String dir = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
		Matcher m = INCLUDE.matcher(src);
		StringBuilder out = new StringBuilder();
		while (m.find()) {
			String inc = m.group(1).trim();
			String target = inc.startsWith("/") ? "shaders" + inc : normalize(dir + "/" + inc);
			m.appendReplacement(out, Matcher.quoteReplacement(inline(files, target, depth + 1, missing)));
		}
		m.appendTail(out);
		return out.toString();
	}

	static String normalize(String p) {
		List<String> parts = new ArrayList<>();
		for (String s : p.split("/")) {
			if (s.isEmpty() || s.equals(".")) continue;
			if (s.equals("..")) {
				if (!parts.isEmpty()) parts.removeLast();
			} else parts.add(s);
		}
		return String.join("/", parts);
	}

	static String markDirectives(String src) {
		StringBuilder out = new StringBuilder(src.length());
		int n = src.length();
		for (int i = 0; i < n; i++) {
			char c = src.charAt(i);
			if (c == '/' && i + 1 < n && (src.charAt(i + 1) == '/' || src.charAt(i + 1) == '*')) {
				boolean block = src.charAt(i + 1) == '*';
				int end = block ? src.indexOf("*/", i + 2) : src.indexOf('\n', i);
				if (end < 0) end = n;
				String body = src.substring(i + 2, Math.min(end, n));
				int lines = 0;
				for (int k = 0; k < body.length(); k++) if (body.charAt(k) == '\n') lines++;
				String marks = directives(body);
				if (!marks.isEmpty()) {
					out.append('\n').append(marks);
					lines = Math.max(0, lines - 1);
				} else out.append(' ');
				out.append("\n".repeat(lines));
				i = block ? Math.min(end + 1, n) : end - 1;
				continue;
			}
			out.append(c);
		}
		return out.toString();
	}

	private static String directives(String body) {
		StringBuilder b = new StringBuilder();
		Matcher m = DRAWBUFFERS.matcher(body);
		if (m.find()) b.append(marker("drawbuffers", String.join(",", m.group(1).chars().mapToObj(c -> String.valueOf((char) c)).toList())));
		m = RENDERTARGETS.matcher(body);
		if (m.find()) b.append(marker("rendertargets", m.group(1).replaceAll("\\s", "")));
		m = CONST_DIRECTIVE.matcher(body);
		while (m.find()) b.append(marker("const", m.group(2) + " " + m.group(3).trim()));
		m = OLD_DIRECTIVE.matcher(body);
		while (m.find()) b.append(marker("old", m.group(1) + " " + m.group(2)));
		return b.toString();
	}

	private static String marker(String kind, String value) {
		return "vsv_dir_" + kind + "_" + java.util.HexFormat.of().formatHex(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)) + ";\n";
	}

	private static void directive(Parsed p, String token) {
		String rest = token.substring("vsv_dir_".length());
		int u = rest.indexOf('_');
		if (u < 0) return;
		String kind = rest.substring(0, u);
		String arg;
		try {
			arg = new String(java.util.HexFormat.of().parseHex(rest.substring(u + 1)), java.nio.charset.StandardCharsets.UTF_8).trim();
		} catch (IllegalArgumentException e) {
			return;
		}
		switch (kind) {
			case "drawbuffers", "rendertargets" -> p.drawBuffers = arg;
			case "const" -> {
				String[] kv = arg.split("\\s+", 2);
				p.consts.putIfAbsent(kv[0], kv.length > 1 ? kv[1] : "");
			}
			case "old" -> {
				String[] kv = arg.split("\\s+", 2);
				p.consts.putIfAbsent("old:" + kv[0], kv.length > 1 ? kv[1] : "");
			}
		}
	}

	public static final class Prepared {
		public String text;
		public int version;
		public String profile;
	}

	public static Prepared prepare(String inlined, PackOptions options, Map<String, String> macros) {
		Prepared p = new Prepared();
		String s = options.apply(inlined);
		Matcher v = VERSION.matcher(s);
		p.version = 110;
		p.profile = "";
		if (v.find()) {
			p.version = Integer.parseInt(v.group(1));
			p.profile = v.group(2);
		}
		s = VERSION.matcher(s).replaceAll("");
		s = EXTENSION.matcher(s).replaceAll("");
		s = markDirectives(s);
		StringBuilder head = new StringBuilder("#version 460 core\n");
		for (Map.Entry<String, String> e : macros.entrySet()) head.append("#define ").append(e.getKey()).append(' ').append(e.getValue()).append('\n');
		head.append("#line 1\n");
		p.text = head + s;
		return p;
	}

	static Parsed parse(String preprocessed, Stage stage, int version) throws TranslateException {
		Parsed p = new Parsed();
		p.stage = stage;
		p.version = version;
		p.legacy = version < 130;
		List<Tok> t = GlslLex.lex(preprocessed);
		p.toks = t;
		for (int i = 0; i < t.size(); i++) {
			Tok k = t.get(i);
			if (k.t() == T.ID && k.s().startsWith("vsv_dir_")) {
				directive(p, k.s());
				p.drop.add(i);
				int semi = GlslLex.next(t, i);
				if (semi < t.size() && t.get(semi).is(";")) p.drop.add(semi);
				continue;
			}
			if (k.t() == T.ID) p.used.add(k.s());
			if (k.t() == T.DIRECTIVE) p.drop.add(i);
		}
		int depth = 0, start = 0;
		for (int i = 0; i < t.size(); i++) {
			Tok k = t.get(i);
			if (k.t() == T.DIRECTIVE) {
				if (depth == 0) start = i + 1;
				continue;
			}
			if (k.t() != T.PUNCT) continue;
			if (k.is("{")) {
				if (depth == 0) {
					int close = GlslLex.match(t, i);
					int first = firstNonWs(t, start, i);
					boolean block = first >= 0 && (t.get(first).is("struct") || isInterfaceBlock(t, start, i));
					if (block) {
						int semi = i;
						while (semi < t.size() && !t.get(semi).is(";")) semi = semi == close ? close + 1 : semi + 1;
						statement(p, t, start, semi, true);
						i = semi;
						start = i + 1;
						continue;
					}
					functionHeader(p, t, start, i);
					i = close;
					start = i + 1;
					continue;
				}
				depth++;
			} else if (k.is("}")) {
				depth--;
			} else if (k.is(";") && depth == 0) {
				statement(p, t, start, i, false);
				start = i + 1;
			}
		}
		for (int i = 0; i < t.size(); i++) {
			Tok k = t.get(i);
			if (k.t() != T.ID) continue;
			if (k.is("gl_FragData")) {
				int a = GlslLex.next(t, i);
				if (a < t.size() && t.get(a).is("[")) {
					int b = GlslLex.next(t, a);
					int c = GlslLex.next(t, b);
					if (b < t.size() && t.get(b).t() == T.NUM && c < t.size() && t.get(c).is("]")) p.fragDataWritten.add(Integer.decode(t.get(b).s().replaceAll("[uU]$", "")));
					else p.fragDataDynamic = true;
				}
			} else if (k.is("gl_FragColor")) p.fragDataWritten.add(0);
			else if (k.is("gl_TexCoord")) {
				int a = GlslLex.next(t, i);
				if (a < t.size() && t.get(a).is("[")) {
					int b = GlslLex.next(t, a);
					int c = GlslLex.next(t, b);
					if (b < t.size() && t.get(b).t() == T.NUM && c < t.size() && t.get(c).is("]")) p.texCoordCount = Math.max(p.texCoordCount, Integer.decode(t.get(b).s()) + 1);
					else p.texCoordCount = 8;
				}
			}
		}
		return p;
	}

	private static int firstNonWs(List<Tok> t, int from, int to) {
		for (int i = from; i < to; i++) if (!t.get(i).ws()) return i;
		return -1;
	}

	private static boolean isInterfaceBlock(List<Tok> t, int from, int to) {
		boolean qual = false;
		int ids = 0;
		for (int i = from; i < to; i++) {
			Tok k = t.get(i);
			if (k.ws()) continue;
			if (k.is("layout")) {
				i = GlslLex.match(t, GlslLex.next(t, i));
				continue;
			}
			if (k.t() == T.PUNCT) return false;
			if (k.is("uniform") || k.is("buffer") || k.is("in") || k.is("out")) qual = true;
			else if (!QUALIFIERS.contains(k.s())) ids++;
		}
		return qual && ids == 1;
	}

	private static void functionHeader(Parsed p, List<Tok> t, int from, int brace) {
		int paren = -1;
		for (int i = from; i < brace; i++) if (t.get(i).is("(")) {
			paren = i;
			break;
		}
		if (paren < 0) return;
		int name = GlslLex.prev(t, paren);
		if (name >= 0 && t.get(name).t() == T.ID) p.definedFunctions.add(t.get(name).s());
	}

	private static void statement(Parsed p, List<Tok> t, int from, int end, boolean block) throws TranslateException {
		List<Integer> idx = new ArrayList<>();
		for (int i = from; i < end; i++) if (!t.get(i).ws() && t.get(i).t() != T.DIRECTIVE) idx.add(i);
		if (idx.isEmpty()) return;
		int k = 0;
		String layout = "";
		List<String> quals = new ArrayList<>();
		while (k < idx.size()) {
			Tok tok = t.get(idx.get(k));
			if (tok.is("layout")) {
				int open = GlslLex.next(t, idx.get(k));
				int close = GlslLex.match(t, open);
				layout = GlslLex.join(t, open + 1, close).trim();
				while (k < idx.size() && idx.get(k) <= close) k++;
				continue;
			}
			if (tok.t() == T.ID && QUALIFIERS.contains(tok.s())) {
				quals.add(tok.s());
				k++;
				continue;
			}
			break;
		}
		boolean uniform = quals.contains("uniform"), attribute = quals.contains("attribute"), varying = quals.contains("varying");
		boolean in = quals.contains("in"), out = quals.contains("out"), buffer = quals.contains("buffer");
		if (block) {
			if (buffer || uniform) {
				if (buffer) p.usesBuffers = true;
				else throw new TranslateException("uniform blocks are not supported");
			}
			return;
		}
		if (quals.contains("const")) {
			if (k + 1 < idx.size()) {
				Matcher m = CONST_DIRECTIVE.matcher(GlslLex.join(t, from, end + 1));
				if (m.find()) p.consts.putIfAbsent(m.group(2), m.group(3).trim());
			}
			return;
		}
		if (!uniform && !attribute && !varying && !in && !out) {
			if (k < idx.size() && t.get(idx.get(k)).is("in") && p.stage == Stage.COMPUTE) return;
			return;
		}
		if (k >= idx.size()) {
			if (in && p.stage == Stage.COMPUTE) p.localSize.put("layout", layout);
			if (in && p.stage == Stage.GEOMETRY || out && p.stage == Stage.GEOMETRY) return;
			if (in && p.stage == Stage.COMPUTE) {
				for (int i = from; i <= end; i++) p.drop.add(i);
				p.localSize.put("decl", layout);
			}
			return;
		}
		String type = t.get(idx.get(k)).s();
		k++;
		String typeArray = "";
		if (k < idx.size() && t.get(idx.get(k)).is("[")) {
			int close = GlslLex.match(t, idx.get(k));
			typeArray = GlslLex.join(t, idx.get(k), close + 1);
			while (k < idx.size() && idx.get(k) <= close) k++;
		}
		List<Decl> decls = new ArrayList<>();
		while (k < idx.size()) {
			Tok nameTok = t.get(idx.get(k));
			if (nameTok.t() != T.ID) break;
			Decl d = new Decl();
			d.type = type;
			d.name = nameTok.s();
			d.layout = layout;
			d.qualifiers = String.join(" ", quals);
			d.array = typeArray;
			k++;
			if (k < idx.size() && t.get(idx.get(k)).is("[")) {
				int close = GlslLex.match(t, idx.get(k));
				d.array = GlslLex.join(t, idx.get(k), close + 1).replaceAll("\\s", "");
				while (k < idx.size() && idx.get(k) <= close) k++;
			}
			if (k < idx.size() && t.get(idx.get(k)).is("=")) {
				int depth = 0;
				while (k < idx.size()) {
					Tok x = t.get(idx.get(k));
					if (x.is("(") || x.is("[") || x.is("{")) depth++;
					if (x.is(")") || x.is("]") || x.is("}")) depth--;
					if (depth == 0 && x.is(",")) break;
					k++;
				}
			}
			Matcher lm = Pattern.compile("location\\s*=\\s*(\\d+)").matcher(layout);
			if (lm.find()) d.location = Integer.parseInt(lm.group(1));
			decls.add(d);
			if (k < idx.size() && t.get(idx.get(k)).is(",")) k++;
			else break;
		}
		if (uniform) {
			boolean opaque = type.contains("sampler") || type.contains("image");
			for (Decl d : decls) {
				if (type.contains("image")) p.usesImages = true;
				(opaque ? p.samplers : p.uniforms).putIfAbsent(d.name, d);
			}
			p.stmts.add(new Stmt(from, end, StmtKind.UNIFORM, decls));
			return;
		}
		boolean vertexIn = p.stage == Stage.VERTEX && (attribute || in);
		if (vertexIn) {
			for (Decl d : decls) p.attributes.putIfAbsent(d.name, d);
			p.stmts.add(new Stmt(from, end, StmtKind.ATTRIBUTE, decls));
			return;
		}
		if (p.stage == Stage.GEOMETRY || p.stage == Stage.COMPUTE) return;
		boolean output = p.stage == Stage.VERTEX ? varying || out : out;
		if (p.stage == Stage.FRAGMENT && out) {
			for (Decl d : decls) p.fragOuts.putIfAbsent(d.name, d);
			p.stmts.add(new Stmt(from, end, StmtKind.FRAGOUT, decls));
			return;
		}
		for (Decl d : decls) {
			d.qualifiers = (output ? "out " : "in ") + String.join(" ", quals.stream().filter(q -> q.equals("flat") || q.equals("noperspective") || q.equals("centroid") || q.equals("smooth")).toList());
			(output ? p.outs : p.ins).putIfAbsent(d.name, d);
		}
		p.stmts.add(new Stmt(from, end, StmtKind.IO, decls));
	}

	static int locations(String type, String array) {
		int base = switch (type) {
			case "mat2", "dmat2", "mat2x2", "mat2x3", "mat2x4" -> 2;
			case "mat3", "dmat3", "mat3x3", "mat3x2", "mat3x4" -> 3;
			case "mat4", "dmat4", "mat4x4", "mat4x2", "mat4x3" -> 4;
			default -> 1;
		};
		int n = arrayLength(array);
		return base * Math.max(1, n);
	}

	static int arrayLength(String array) {
		if (array == null || array.isEmpty()) return 0;
		String inner = array.replaceAll("[\\[\\]\\s]", "");
		try {
			return Integer.decode(inner.replaceAll("[uU]$", ""));
		} catch (NumberFormatException e) {
			try {
				return (int) Expr.parsePreprocessor(inner).eval(n -> null)[0];
			} catch (RuntimeException e2) {
				return 1;
			}
		}
	}

	static int[] std140(String type) {
		return switch (type) {
			case "float", "int", "uint", "bool" -> new int[]{4, 4};
			case "vec2", "ivec2", "uvec2", "bvec2" -> new int[]{8, 8};
			case "vec3", "ivec3", "uvec3", "bvec3" -> new int[]{12, 16};
			case "vec4", "ivec4", "uvec4", "bvec4" -> new int[]{16, 16};
			case "mat2" -> new int[]{32, 16};
			case "mat3" -> new int[]{48, 16};
			case "mat4" -> new int[]{64, 16};
			default -> null;
		};
	}

	static boolean isInteger(String type) {
		return type.startsWith("int") || type.startsWith("uint") || type.startsWith("ivec") || type.startsWith("uvec") || type.equals("bool") || type.startsWith("bvec");
	}

	static Map<String, String> renames(Parsed p, Set<String> userFunctions) {
		Map<String, String> r = new TreeMap<>();
		boolean vs = p.stage == Stage.VERTEX, fs = p.stage == Stage.FRAGMENT;
		r.put("gl_Vertex", "vsv_Vertex");
		r.put("gl_Normal", "vsv_Normal");
		r.put("gl_SecondaryColor", vs ? "vsv_SecondaryColor" : "vsv_SecondaryColorIn");
		for (int i = 0; i < 8; i++) r.put("gl_MultiTexCoord" + i, "vsv_MultiTexCoord" + i);
		r.put("gl_FogCoord", "vsv_FogCoord");
		for (String m : List.of("ModelViewMatrix", "ProjectionMatrix", "ModelViewProjectionMatrix", "TextureMatrix")) {
			for (String suffix : List.of("", "Inverse", "Transpose", "InverseTranspose")) r.put("gl_" + m + suffix, "vsv_" + m + suffix);
		}
		r.put("gl_NormalMatrix", "vsv_NormalMatrix");
		r.put("gl_Color", vs ? "vsv_Color" : "vsv_v_FrontColor");
		r.put("gl_FrontColor", "vsv_v_FrontColor");
		r.put("gl_BackColor", "vsv_BackColor");
		r.put("gl_FrontSecondaryColor", "vsv_FrontSecondaryColor");
		r.put("gl_BackSecondaryColor", "vsv_BackSecondaryColor");
		r.put("gl_TexCoord", "vsv_v_TexCoord");
		r.put("gl_FogFragCoord", "vsv_v_FogFragCoord");
		r.put("gl_FragColor", "vsv_FragData[0]");
		r.put("gl_FragData", "vsv_FragData");
		r.put("gl_Fog", "vsv_Fog");
		r.put("ftransform", "vsv_ftransform");
		r.put("gl_VertexID", "gl_VertexIndex");
		r.put("gl_InstanceID", "gl_InstanceIndex");
		for (String f : List.of("texture2D", "texture2DLod", "texture2DGrad", "texture2DGradARB", "texture2DLodEXT", "texture2DGradEXT", "texture2DProj",
				"texture2DProjLod", "texture3D", "texture3DLod", "textureCube", "textureCubeLod", "texture1D", "texture1DLod", "shadow2D", "shadow2DLod",
				"shadow2DProj", "texelFetch2D", "texelFetch3D", "texture2DRect", "shadow2DGradARB", "texture3DGrad"))
			r.put(f, "vsv_" + f);
		r.put("main", "vsv_main");
		if (!fs) r.remove("gl_FragColor");
		for (String f : userFunctions) if (BUILTIN_460.contains(f) && p.legacy) r.put(f, "vsv_u_" + f);
		return r;
	}

	static String rename(Parsed p, Map<String, String> r, int i) {
		List<Tok> t = p.toks;
		Tok k = t.get(i);
		String s = k.s();
		int prev = GlslLex.prev(t, i);
		if (prev >= 0 && t.get(prev).is(".")) return s;
		String to = r.get(s);
		if (to != null) {
			if (s.startsWith("texture") || s.startsWith("shadow") || s.startsWith("texel") || s.equals("ftransform")) {
				int n = GlslLex.next(t, i);
				if (n >= t.size() || !t.get(n).is("(")) return VK_RESERVED.contains(s) || p.legacy && LEGACY_RESERVED.contains(s) ? "vsv_r_" + s : s;
			}
			if (s.equals("main")) {
				int n = GlslLex.next(t, i);
				if (n >= t.size() || !t.get(n).is("(")) return s;
			}
			return to;
		}
		if (s.equals("texture")) {
			int n = GlslLex.next(t, i);
			if (p.legacy || n >= t.size() || !t.get(n).is("(")) return "vsv_r_texture";
		}
		if (VK_RESERVED.contains(s) || p.legacy && LEGACY_RESERVED.contains(s)) return "vsv_r_" + s;
		return s;
	}

	public static String renamed(Parsed p, String name) {
		if (name.equals("texture")) return "vsv_r_texture";
		if (VK_RESERVED.contains(name) || p.legacy && LEGACY_RESERVED.contains(name)) return "vsv_r_" + name;
		return name;
	}
}
