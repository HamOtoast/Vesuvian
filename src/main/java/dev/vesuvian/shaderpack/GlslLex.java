package dev.vesuvian.shaderpack;

import java.util.ArrayList;
import java.util.List;

final class GlslLex {
	enum T {
		ID, NUM, WS, DIRECTIVE, PUNCT
	}

	record Tok(T t, String s) {
		boolean is(String x) {
			return s.equals(x);
		}

		boolean ws() {
			return t == T.WS;
		}
	}

	private GlslLex() {
	}

	static List<Tok> lex(String src) {
		List<Tok> out = new ArrayList<>(src.length() / 3);
		int n = src.length(), i = 0;
		boolean lineStart = true;
		while (i < n) {
			char c = src.charAt(i);
			if (c == '#' && lineStart) {
				int e = i;
				while (e < n && src.charAt(e) != '\n') {
					if (src.charAt(e) == '\\' && e + 1 < n && src.charAt(e + 1) == '\n') e++;
					e++;
				}
				out.add(new Tok(T.DIRECTIVE, src.substring(i, e)));
				i = e;
				continue;
			}
			if (Character.isWhitespace(c)) {
				int e = i;
				while (e < n && Character.isWhitespace(src.charAt(e))) {
					if (src.charAt(e) == '\n') lineStart = true;
					e++;
				}
				out.add(new Tok(T.WS, src.substring(i, e)));
				i = e;
				continue;
			}
			lineStart = false;
			if (Character.isLetter(c) || c == '_') {
				int e = i + 1;
				while (e < n && (Character.isLetterOrDigit(src.charAt(e)) || src.charAt(e) == '_')) e++;
				out.add(new Tok(T.ID, src.substring(i, e)));
				i = e;
				continue;
			}
			if (Character.isDigit(c) || c == '.' && i + 1 < n && Character.isDigit(src.charAt(i + 1))) {
				int e = i + 1;
				while (e < n) {
					char d = src.charAt(e);
					if (Character.isLetterOrDigit(d) || d == '.' || d == '_') e++;
					else if ((d == '+' || d == '-') && (src.charAt(e - 1) == 'e' || src.charAt(e - 1) == 'E') && !isHex(src, i)) e++;
					else break;
				}
				out.add(new Tok(T.NUM, src.substring(i, e)));
				i = e;
				continue;
			}
			out.add(new Tok(T.PUNCT, String.valueOf(c)));
			i++;
		}
		return out;
	}

	private static boolean isHex(String s, int start) {
		return start + 1 < s.length() && s.charAt(start) == '0' && (s.charAt(start + 1) == 'x' || s.charAt(start + 1) == 'X');
	}

	static String join(List<Tok> toks, int from, int to) {
		StringBuilder b = new StringBuilder();
		for (int i = from; i < to; i++) b.append(toks.get(i).s());
		return b.toString();
	}

	static int next(List<Tok> t, int i) {
		i++;
		while (i < t.size() && t.get(i).ws()) i++;
		return i;
	}

	static int prev(List<Tok> t, int i) {
		i--;
		while (i >= 0 && t.get(i).ws()) i--;
		return i;
	}

	static int match(List<Tok> t, int open) {
		String o = t.get(open).s(), c = o.equals("(") ? ")" : o.equals("[") ? "]" : "}";
		int depth = 0;
		for (int i = open; i < t.size(); i++) {
			if (t.get(i).t() != T.PUNCT) continue;
			if (t.get(i).is(o)) depth++;
			else if (t.get(i).is(c) && --depth == 0) return i;
		}
		return t.size() - 1;
	}
}
