package dev.vesuvian.shaderpack;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Props {
	private static final Pattern DIRECTIVE = Pattern.compile("^\\s*#\\s*(define|undef|ifdef|ifndef|if|elif|else|endif)\\b(.*)$");
	private static final Pattern IDENT = Pattern.compile("\\b[A-Za-z_]\\w*\\b");

	private Props() {
	}

	public static String preprocess(String text, Map<String, String> macros) {
		Map<String, String> defs = new HashMap<>(macros);
		StringBuilder out = new StringBuilder();
		Deque<boolean[]> stack = new ArrayDeque<>();
		String[] lines = text.replace("\r", "").split("\n");
		for (String line : lines) {
			boolean active = stack.isEmpty() || stack.peek()[0];
			Matcher m = DIRECTIVE.matcher(line);
			if (m.matches()) {
				String d = m.group(1), rest = stripComment(m.group(2)).trim();
				switch (d) {
					case "ifdef", "ifndef" -> {
						boolean v = defs.containsKey(rest.split("\\s+")[0]) == d.equals("ifdef");
						stack.push(new boolean[]{active && v, v, active});
					}
					case "if" -> {
						boolean v = active && eval(rest, defs);
						stack.push(new boolean[]{v, v, active});
					}
					case "elif" -> {
						if (stack.isEmpty()) break;
						boolean[] top = stack.peek();
						boolean v = !top[1] && top[2] && eval(rest, defs);
						top[0] = v;
						top[1] |= v;
					}
					case "else" -> {
						if (stack.isEmpty()) break;
						boolean[] top = stack.peek();
						top[0] = !top[1] && top[2];
						top[1] = true;
					}
					case "endif" -> {
						if (!stack.isEmpty()) stack.pop();
					}
					case "define" -> {
						if (active && !rest.isEmpty()) {
							String[] kv = rest.split("\\s+", 2);
							defs.put(kv[0], kv.length > 1 ? kv[1].trim() : "");
						}
					}
					case "undef" -> {
						if (active) defs.remove(rest.split("\\s+")[0]);
					}
				}
				continue;
			}
			if (active) out.append(line).append('\n');
		}
		return out.toString().replaceAll("\\\\[ \\t]*\n", " ");
	}

	private static String stripComment(String s) {
		int i = s.indexOf("//");
		return i >= 0 ? s.substring(0, i) : s;
	}

	static boolean eval(String expr, Map<String, String> defs) {
		try {
			return Expr.truth(Expr.parsePreprocessor(expr).eval(new Expr.Scope() {
				@Override
				public double[] get(String name) {
					String v = defs.get(name);
					if (v == null) return null;
					return new double[]{number(v, defs, 0)};
				}

				@Override
				public boolean defined(String name) {
					return defs.containsKey(name);
				}
			}));
		} catch (RuntimeException e) {
			return false;
		}
	}

	private static double number(String v, Map<String, String> defs, int depth) {
		String t = v.trim();
		if (t.isEmpty()) return 1;
		try {
			return Double.parseDouble(t.replaceAll("[fFuU]$", ""));
		} catch (NumberFormatException e) {
			if (depth < 8 && defs.containsKey(t)) return number(defs.get(t), defs, depth + 1);
			try {
				return Expr.parsePreprocessor(t).eval(n -> defs.containsKey(n) ? new double[]{number(defs.get(n), defs, depth + 1)} : null)[0];
			} catch (RuntimeException e2) {
				return 0;
			}
		}
	}

	public static LinkedHashMap<String, String> parse(String text, Map<String, String> macros) {
		LinkedHashMap<String, String> map = new LinkedHashMap<>();
		for (String line : preprocess(text, macros).split("\n")) {
			String l = line.trim();
			if (l.isEmpty() || l.startsWith("#") || l.startsWith("!")) continue;
			int eq = l.indexOf('=');
			if (eq < 0) continue;
			String key = l.substring(0, eq).trim(), value = l.substring(eq + 1).trim();
			map.put(key, value);
		}
		return map;
	}

	public static String expand(String value, Map<String, String> macros) {
		String v = value;
		for (int k = 0; k < 4; k++) {
			Matcher m = IDENT.matcher(v);
			StringBuilder b = new StringBuilder();
			boolean changed = false;
			while (m.find()) {
				String r = macros.get(m.group());
				if (r != null && !r.isEmpty()) {
					m.appendReplacement(b, Matcher.quoteReplacement(r));
					changed = true;
				} else m.appendReplacement(b, Matcher.quoteReplacement(m.group()));
			}
			m.appendTail(b);
			v = b.toString();
			if (!changed) break;
		}
		return v;
	}
}
