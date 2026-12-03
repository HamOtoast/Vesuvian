package dev.vesuvian.shaderpack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class PackOptions {
	public enum Type {
		BOOL, VALUE, CONST_VALUE, CONST_BOOL
	}

	public static final class Option {
		public final String name;
		public final Type type;
		public final String defaultValue;
		public final List<String> values;
		public String value;

		Option(String name, Type type, String def, List<String> values) {
			this.name = name;
			this.type = type;
			this.defaultValue = def;
			this.values = values;
			this.value = def;
		}

		public boolean bool() {
			return value.equals("true");
		}
	}

	private static final Pattern DEFINE = Pattern.compile("^([ \\t]*)(//+[ \\t]*)?#define[ \\t]+(\\w+)(?:[ \\t]+([^/\\n]*?))?[ \\t]*(//.*)?$");
	private static final Pattern CONST = Pattern.compile("^([ \\t]*)const[ \\t]+(int|float|bool)[ \\t]+(\\w+)[ \\t]*=[ \\t]*([^;]+?)[ \\t]*;[ \\t]*(//.*)?$");
	private static final Pattern COND = Pattern.compile("#\\s*if(?:n?def)?\\b[^\\n]*|\\bdefined\\s*\\(?\\s*\\w+");
	private static final Pattern WORD = Pattern.compile("\\w+");
	private static final Pattern LIST = Pattern.compile("\\[([^\\]]*)]");
	public static final Set<String> CONST_NAMES = Set.of("shadowMapResolution", "shadowDistance", "shadowDistanceRenderMul", "shadowIntervalSize",
			"generateShadowMipmap", "generateShadowColorMipmap", "shadowHardwareFiltering", "shadowHardwareFiltering0", "shadowHardwareFiltering1",
			"shadowtex0Mipmap", "shadowtexMipmap", "shadowtex1Mipmap", "shadowcolor0Mipmap", "shadowColor0Mipmap", "shadowcolor1Mipmap", "shadowColor1Mipmap",
			"shadowtex0Nearest", "shadowtexNearest", "shadow0MinMagNearest", "shadowtex1Nearest", "shadow1MinMagNearest", "shadowcolor0Nearest",
			"shadowColor0Nearest", "shadowColor0MinMagNearest", "shadowcolor1Nearest", "shadowColor1Nearest", "shadowColor1MinMagNearest", "wetnessHalflife",
			"drynessHalflife", "eyeBrightnessHalflife", "centerDepthHalflife", "sunPathRotation", "ambientOcclusionLevel", "superSamplingLevel",
			"noiseTextureResolution", "shadowMapFov", "voxelDistance", "entityShadowDistanceMul");

	public final LinkedHashMap<String, Option> options = new LinkedHashMap<>();

	public static PackOptions discover(Map<String, String> files) {
		Set<String> conditional = new HashSet<>();
		for (String src : files.values()) {
			Matcher m = COND.matcher(src);
			while (m.find()) {
				Matcher w = WORD.matcher(m.group());
				while (w.find()) conditional.add(w.group());
			}
		}
		PackOptions o = new PackOptions();
		Set<String> conflicts = new HashSet<>();
		for (String src : files.values()) {
			for (String line : src.split("\n")) {
				String l = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
				Matcher m = DEFINE.matcher(l);
				if (m.matches()) {
					String name = m.group(3), value = m.group(4) == null ? "" : m.group(4).trim(), comment = m.group(5);
					boolean commented = m.group(2) != null;
					Option opt = null;
					if (value.isEmpty()) {
						if (conditional.contains(name)) opt = new Option(name, Type.BOOL, commented ? "false" : "true", List.of("true", "false"));
					} else if (!commented && comment != null) {
						Matcher lm = LIST.matcher(comment);
						if (lm.find()) {
							List<String> values = new ArrayList<>(Arrays.asList(lm.group(1).trim().split("\\s+")));
							if (!values.contains(value)) values.addFirst(value);
							opt = new Option(name, Type.VALUE, value, values);
						}
					}
					if (opt != null) o.add(opt, conflicts);
					continue;
				}
				Matcher c = CONST.matcher(l);
				if (c.matches()) {
					String type = c.group(2), name = c.group(3), value = c.group(4).trim(), comment = c.group(5);
					Option opt = null;
					Matcher lm = comment == null ? null : LIST.matcher(comment);
					if (lm != null && lm.find()) {
						List<String> values = new ArrayList<>(Arrays.asList(lm.group(1).trim().split("\\s+")));
						if (!values.contains(value)) values.addFirst(value);
						opt = new Option(name, Type.CONST_VALUE, value, values);
					} else if (type.equals("bool") && CONST_NAMES.contains(name)) {
						opt = new Option(name, Type.CONST_BOOL, value, List.of("true", "false"));
					}
					if (opt != null) o.add(opt, conflicts);
				}
			}
		}
		for (String c : conflicts) o.options.remove(c);
		return o;
	}

	private void add(Option opt, Set<String> conflicts) {
		Option have = options.get(opt.name);
		if (have == null) options.put(opt.name, opt);
		else if (!have.defaultValue.equals(opt.defaultValue) && have.type == opt.type) conflicts.add(opt.name);
	}

	public void load(Map<String, String> settings) {
		for (Option o : options.values()) {
			String v = settings.get(o.name);
			if (v != null) o.value = v.trim();
		}
	}

	public Map<String, String> changed() {
		Map<String, String> out = new LinkedHashMap<>();
		for (Option o : options.values()) if (!o.value.equals(o.defaultValue)) out.put(o.name, o.value);
		return out;
	}

	public String apply(String src) {
		if (options.isEmpty()) return src;
		StringBuilder out = new StringBuilder(src.length() + 64);
		for (String line : src.split("\n", -1)) {
			out.append(applyLine(line)).append('\n');
		}
		out.setLength(out.length() - 1);
		return out.toString();
	}

	private String applyLine(String line) {
		String l = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
		if (!l.contains("#define") && !l.contains("const")) return l;
		Matcher m = DEFINE.matcher(l);
		if (m.matches()) {
			Option o = options.get(m.group(3));
			if (o == null || o.value.equals(o.defaultValue)) return l;
			String indent = m.group(1), comment = m.group(5) == null ? "" : " " + m.group(5);
			if (o.type == Type.BOOL) return (o.bool() ? indent : indent + "//") + "#define " + o.name + comment;
			if (o.type == Type.VALUE && m.group(2) == null) return indent + "#define " + o.name + " " + o.value + comment;
			return l;
		}
		Matcher c = CONST.matcher(l);
		if (c.matches()) {
			Option o = options.get(c.group(3));
			if (o == null || o.value.equals(o.defaultValue) || o.type != Type.CONST_VALUE && o.type != Type.CONST_BOOL) return l;
			return c.group(1) + "const " + c.group(2) + " " + o.name + " = " + o.value + ";" + (c.group(5) == null ? "" : " " + c.group(5));
		}
		return l;
	}

	public Map<String, String> macros() {
		Map<String, String> m = new LinkedHashMap<>();
		for (Option o : options.values()) {
			switch (o.type) {
				case BOOL -> {
					if (o.bool()) m.put(o.name, "");
				}
				case VALUE -> m.put(o.name, o.value);
				default -> {
				}
			}
		}
		return m;
	}
}
