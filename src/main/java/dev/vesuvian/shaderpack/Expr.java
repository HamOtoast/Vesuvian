package dev.vesuvian.shaderpack;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public final class Expr {
	public interface Scope {
		double[] get(String name);

		default boolean defined(String name) {
			return get(name) != null;
		}

		default double seconds() {
			return System.nanoTime() / 1e9;
		}
	}

	@FunctionalInterface
	public interface Node {
		double[] eval(Scope s);
	}

	public static final class ParseException extends RuntimeException {
		public ParseException(String m) {
			super(m);
		}
	}

	private static final double[] ZERO = {0};
	private static final double[] ONE = {1};
	private static final Random RANDOM = new Random();

	private final String src;
	private int pos;
	private final boolean preprocessor;

	private Expr(String src, boolean preprocessor) {
		this.src = src;
		this.preprocessor = preprocessor;
	}

	public static Node parse(String s) {
		Expr e = new Expr(s, false);
		Node n = e.ternary();
		e.skip();
		if (e.pos < e.src.length()) throw new ParseException("Unexpected '" + e.src.substring(e.pos) + "' in " + s);
		return n;
	}

	public static Node parsePreprocessor(String s) {
		Expr e = new Expr(s, true);
		Node n = e.ternary();
		e.skip();
		if (e.pos < e.src.length()) throw new ParseException("Unexpected '" + e.src.substring(e.pos) + "' in " + s);
		return n;
	}

	public static boolean truth(double[] v) {
		return v != null && v.length > 0 && v[0] != 0;
	}

	private void skip() {
		while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) pos++;
	}

	private boolean eat(String t) {
		skip();
		if (src.startsWith(t, pos)) {
			pos += t.length();
			return true;
		}
		return false;
	}

	private boolean peek(String t) {
		skip();
		return src.startsWith(t, pos);
	}

	private Node ternary() {
		Node c = or();
		if (preprocessor && eat("?")) {
			Node a = ternary();
			if (!eat(":")) throw new ParseException("Expected ':' in " + src);
			Node b = ternary();
			return s -> truth(c.eval(s)) ? a.eval(s) : b.eval(s);
		}
		return c;
	}

	private Node or() {
		Node l = and();
		while (peek("||")) {
			eat("||");
			Node a = l, b = and();
			l = s -> truth(a.eval(s)) || truth(b.eval(s)) ? ONE : ZERO;
		}
		return l;
	}

	private Node and() {
		Node l = eq();
		while (peek("&&")) {
			eat("&&");
			Node a = l, b = eq();
			l = s -> truth(a.eval(s)) && truth(b.eval(s)) ? ONE : ZERO;
		}
		return l;
	}

	private Node eq() {
		Node l = rel();
		while (true) {
			if (eat("==")) {
				Node a = l, b = rel();
				l = s -> a.eval(s)[0] == b.eval(s)[0] ? ONE : ZERO;
			} else if (eat("!=")) {
				Node a = l, b = rel();
				l = s -> a.eval(s)[0] != b.eval(s)[0] ? ONE : ZERO;
			} else return l;
		}
	}

	private Node rel() {
		Node l = add();
		while (true) {
			if (eat("<=")) {
				Node a = l, b = add();
				l = s -> a.eval(s)[0] <= b.eval(s)[0] ? ONE : ZERO;
			} else if (eat(">=")) {
				Node a = l, b = add();
				l = s -> a.eval(s)[0] >= b.eval(s)[0] ? ONE : ZERO;
			} else if (peek("<") && !peek("<<")) {
				eat("<");
				Node a = l, b = add();
				l = s -> a.eval(s)[0] < b.eval(s)[0] ? ONE : ZERO;
			} else if (peek(">") && !peek(">>")) {
				eat(">");
				Node a = l, b = add();
				l = s -> a.eval(s)[0] > b.eval(s)[0] ? ONE : ZERO;
			} else return l;
		}
	}

	private Node add() {
		Node l = mul();
		while (true) {
			if (eat("+")) {
				Node a = l, b = mul();
				l = s -> op(a.eval(s), b.eval(s), '+');
			} else if (peek("-")) {
				eat("-");
				Node a = l, b = mul();
				l = s -> op(a.eval(s), b.eval(s), '-');
			} else return l;
		}
	}

	private Node mul() {
		Node l = unary();
		while (true) {
			if (eat("*")) {
				Node a = l, b = unary();
				l = s -> op(a.eval(s), b.eval(s), '*');
			} else if (eat("/")) {
				Node a = l, b = unary();
				l = s -> op(a.eval(s), b.eval(s), '/');
			} else if (eat("%")) {
				Node a = l, b = unary();
				l = s -> op(a.eval(s), b.eval(s), '%');
			} else return l;
		}
	}

	private static double[] op(double[] a, double[] b, char o) {
		int n = Math.max(a.length, b.length);
		double[] r = new double[n];
		for (int i = 0; i < n; i++) {
			double x = a[Math.min(i, a.length - 1)], y = b[Math.min(i, b.length - 1)];
			r[i] = switch (o) {
				case '+' -> x + y;
				case '-' -> x - y;
				case '*' -> x * y;
				case '/' -> y == 0 ? 0 : x / y;
				default -> y == 0 ? 0 : x % y;
			};
		}
		return r;
	}

	private Node unary() {
		if (eat("!")) {
			Node a = unary();
			return s -> truth(a.eval(s)) ? ZERO : ONE;
		}
		if (peek("-")) {
			eat("-");
			Node a = unary();
			return s -> {
				double[] v = a.eval(s), r = new double[v.length];
				for (int i = 0; i < v.length; i++) r[i] = -v[i];
				return r;
			};
		}
		if (eat("+")) return unary();
		if (preprocessor && eat("~")) {
			Node a = unary();
			return s -> new double[]{~(long) a.eval(s)[0]};
		}
		return primary();
	}

	private Node primary() {
		skip();
		if (pos >= src.length()) throw new ParseException("Unexpected end of " + src);
		char c = src.charAt(pos);
		if (c == '(') {
			pos++;
			Node n = ternary();
			if (!eat(")")) throw new ParseException("Expected ')' in " + src);
			return n;
		}
		if (Character.isDigit(c) || c == '.' && pos + 1 < src.length() && Character.isDigit(src.charAt(pos + 1))) {
			int start = pos;
			if (c == '0' && pos + 1 < src.length() && (src.charAt(pos + 1) == 'x' || src.charAt(pos + 1) == 'X')) {
				pos += 2;
				while (pos < src.length() && Character.digit(src.charAt(pos), 16) >= 0) pos++;
				double v = Long.parseLong(src.substring(start + 2, pos), 16);
				while (pos < src.length() && "uUlL".indexOf(src.charAt(pos)) >= 0) pos++;
				return s -> new double[]{v};
			}
			while (pos < src.length() && (Character.isDigit(src.charAt(pos)) || src.charAt(pos) == '.')) pos++;
			if (pos < src.length() && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
				pos++;
				if (pos < src.length() && (src.charAt(pos) == '-' || src.charAt(pos) == '+')) pos++;
				while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
			}
			double v = Double.parseDouble(src.substring(start, pos));
			while (pos < src.length() && "fFuUlL".indexOf(src.charAt(pos)) >= 0) pos++;
			Node lit = s -> new double[]{v};
			literals.add(lit);
			return lit;
		}
		if (Character.isLetter(c) || c == '_') {
			int start = pos;
			while (pos < src.length() && (Character.isLetterOrDigit(src.charAt(pos)) || src.charAt(pos) == '_' || !preprocessor && src.charAt(pos) == '.')) pos++;
			String id = src.substring(start, pos);
			if (preprocessor && id.equals("defined")) {
				boolean paren = eat("(");
				skip();
				int s0 = pos;
				while (pos < src.length() && (Character.isLetterOrDigit(src.charAt(pos)) || src.charAt(pos) == '_')) pos++;
				String name = src.substring(s0, pos);
				if (paren && !eat(")")) throw new ParseException("Expected ')' after defined in " + src);
				return s -> s.defined(name) ? ONE : ZERO;
			}
			if (peek("(")) {
				eat("(");
				List<Node> args = new ArrayList<>();
				if (!eat(")")) {
					do args.add(ternary()); while (eat(","));
					if (!eat(")")) throw new ParseException("Expected ')' after arguments of " + id + " in " + src);
				}
				return call(id, args);
			}
			return ident(id);
		}
		throw new ParseException("Unexpected '" + c + "' in " + src);
	}

	private Node ident(String id) {
		switch (id) {
			case "true":
				return s -> ONE;
			case "false":
				return s -> ZERO;
			case "pi":
				return s -> new double[]{Math.PI};
		}
		if (preprocessor) return s -> {
			double[] v = s.get(id);
			return v == null ? ZERO : v;
		};
		int dot = id.indexOf('.');
		if (dot < 0) return s -> {
			double[] v = s.get(id);
			return v == null ? ZERO : v;
		};
		String base = id.substring(0, dot);
		String[] parts = id.substring(dot + 1).split("\\.");
		return s -> {
			double[] v = s.get(id);
			if (v != null) return v;
			v = s.get(base);
			if (v == null) return ZERO;
			if (parts.length == 2 && v.length == 16) {
				int r = Integer.parseInt(parts[0]), c = Integer.parseInt(parts[1]);
				return new double[]{v[c * 4 + r]};
			}
			String sw = parts[0];
			double[] out = new double[sw.length()];
			for (int i = 0; i < sw.length(); i++) {
				int k = "xyzw".indexOf(sw.charAt(i));
				if (k < 0) k = "rgba".indexOf(sw.charAt(i));
				if (k < 0) k = "stpq".indexOf(sw.charAt(i));
				out[i] = k >= 0 && k < v.length ? v[k] : 0;
			}
			return out;
		};
	}

	private static double f(Node n, Scope s) {
		return n.eval(s)[0];
	}

	private Node call(String name, List<Node> a) {
		int n = a.size();
		switch (name) {
			case "sin": return s -> new double[]{Math.sin(f(a.get(0), s))};
			case "cos": return s -> new double[]{Math.cos(f(a.get(0), s))};
			case "asin": return s -> new double[]{Math.asin(f(a.get(0), s))};
			case "acos": return s -> new double[]{Math.acos(f(a.get(0), s))};
			case "tan": return s -> new double[]{Math.tan(f(a.get(0), s))};
			case "atan": return s -> new double[]{Math.atan(f(a.get(0), s))};
			case "atan2": return s -> new double[]{Math.atan2(f(a.get(0), s), f(a.get(1), s))};
			case "torad": return s -> new double[]{Math.toRadians(f(a.get(0), s))};
			case "todeg": return s -> new double[]{Math.toDegrees(f(a.get(0), s))};
			case "abs": return s -> map(a.get(0).eval(s), Math::abs);
			case "floor": return s -> map(a.get(0).eval(s), Math::floor);
			case "ceil": return s -> map(a.get(0).eval(s), Math::ceil);
			case "exp": return s -> new double[]{Math.exp(f(a.get(0), s))};
			case "exp2": return s -> new double[]{Math.pow(2, f(a.get(0), s))};
			case "frac": return s -> map(a.get(0).eval(s), x -> x - Math.floor(x));
			case "fract": return s -> map(a.get(0).eval(s), x -> x - Math.floor(x));
			case "log": return s -> new double[]{Math.log(f(a.get(0), s))};
			case "log2": return s -> new double[]{Math.log(f(a.get(0), s)) / Math.log(2)};
			case "pow": return s -> new double[]{Math.pow(f(a.get(0), s), f(a.get(1), s))};
			case "random": return s -> new double[]{RANDOM.nextDouble()};
			case "round": return s -> map(a.get(0).eval(s), x -> (double) Math.round(x));
			case "signum": case "sign": return s -> map(a.get(0).eval(s), Math::signum);
			case "sqrt": return s -> new double[]{Math.sqrt(f(a.get(0), s))};
			case "fmod": return s -> {
				double x = f(a.get(0), s), y = f(a.get(1), s);
				return new double[]{y == 0 ? 0 : x - y * Math.floor(x / y)};
			};
			case "lerp": case "mix": return s -> {
				double k = f(a.get(0), s);
				double[] x = a.get(1).eval(s), y = a.get(2).eval(s);
				if (name.equals("mix")) {
					x = a.get(0).eval(s);
					y = a.get(1).eval(s);
					k = f(a.get(2), s);
				}
				int m = Math.max(x.length, y.length);
				double[] r = new double[m];
				for (int i = 0; i < m; i++) r[i] = x[Math.min(i, x.length - 1)] + (y[Math.min(i, y.length - 1)] - x[Math.min(i, x.length - 1)]) * k;
				return r;
			};
			case "min": return s -> {
				double v = f(a.get(0), s);
				for (int i = 1; i < n; i++) v = Math.min(v, f(a.get(i), s));
				return new double[]{v};
			};
			case "max": return s -> {
				double v = f(a.get(0), s);
				for (int i = 1; i < n; i++) v = Math.max(v, f(a.get(i), s));
				return new double[]{v};
			};
			case "clamp": return s -> new double[]{Math.clamp(f(a.get(0), s), f(a.get(1), s), Math.max(f(a.get(1), s), f(a.get(2), s)))};
			case "smoothstep": return s -> {
				double e0 = f(a.get(0), s), e1 = f(a.get(1), s), x = f(a.get(2), s);
				double t = e1 == e0 ? 0 : Math.clamp((x - e0) / (e1 - e0), 0, 1);
				return new double[]{t * t * (3 - 2 * t)};
			};
			case "step": return s -> new double[]{f(a.get(1), s) < f(a.get(0), s) ? 0 : 1};
			case "length": return s -> {
				double[] v = a.get(0).eval(s);
				double t = 0;
				for (double x : v) t += x * x;
				return new double[]{Math.sqrt(t)};
			};
			case "dot": return s -> {
				double[] x = a.get(0).eval(s), y = a.get(1).eval(s);
				double t = 0;
				for (int i = 0; i < Math.min(x.length, y.length); i++) t += x[i] * y[i];
				return new double[]{t};
			};
			case "if": case "ifb": return s -> {
				for (int i = 0; i + 1 < n; i += 2) if (truth(a.get(i).eval(s))) return a.get(i + 1).eval(s);
				return n % 2 == 1 ? a.get(n - 1).eval(s) : ZERO;
			};
			case "between": return s -> {
				double x = f(a.get(0), s);
				return x >= f(a.get(1), s) && x <= f(a.get(2), s) ? ONE : ZERO;
			};
			case "equals": return s -> Math.abs(f(a.get(0), s) - f(a.get(1), s)) <= f(a.get(2), s) ? ONE : ZERO;
			case "in": return s -> {
				double x = f(a.get(0), s);
				for (int i = 1; i < n; i++) if (x == f(a.get(i), s)) return ONE;
				return ZERO;
			};
			case "vec2": case "vec3": case "vec4": {
				int size = name.charAt(3) - '0';
				return s -> {
					double[] r = new double[size];
					int k = 0;
					for (Node x : a) for (double d : x.eval(s)) if (k < size) r[k++] = d;
					if (a.size() == 1) for (int i = 1; i < size; i++) r[i] = r[0];
					return r;
				};
			}
			case "smooth": return smooth(a);
			case "print": return s -> a.get(n - 1).eval(s);
			case "float": case "int": return s -> name.equals("int") ? new double[]{(long) f(a.get(0), s)} : a.get(0).eval(s);
			default:
				throw new ParseException("Unknown function " + name);
		}
	}

	private static double[] map(double[] v, java.util.function.DoubleUnaryOperator f) {
		double[] r = new double[v.length];
		for (int i = 0; i < v.length; i++) r[i] = f.applyAsDouble(v[i]);
		return r;
	}

	private final java.util.Set<Node> literals = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

	private Node smooth(List<Node> args) {
		int n = args.size();
		Node v, up = null, down = null;
		if (n >= 4) {
			v = args.get(1);
			up = args.get(2);
			down = args.get(3);
		} else if (n == 3) {
			boolean id = literals.contains(args.get(0)) && !literals.contains(args.get(1));
			v = id ? args.get(1) : args.get(0);
			up = args.get(id ? 2 : 1);
			down = id ? up : args.get(2);
		} else if (n == 2) {
			boolean id = literals.contains(args.get(0)) && !literals.contains(args.get(1));
			v = id ? args.get(1) : args.get(0);
			if (!id) up = down = args.get(1);
		} else v = args.get(0);
		Node fv = v, fu = up, fd = down;
		double[] state = {Double.NaN, 0};
		return s -> {
			double target = f(fv, s);
			double now = s.seconds();
			if (Double.isNaN(state[0])) {
				state[0] = target;
				state[1] = now;
				return new double[]{target};
			}
			double dt = Math.max(0, now - state[1]);
			state[1] = now;
			double time = target > state[0] ? (fu == null ? 1 : f(fu, s)) : (fd == null ? 1 : f(fd, s));
			if (time <= 0) state[0] = target;
			else state[0] += (target - state[0]) * (1 - Math.exp(-dt * 4.0 / time));
			return new double[]{state[0]};
		};
	}
}
