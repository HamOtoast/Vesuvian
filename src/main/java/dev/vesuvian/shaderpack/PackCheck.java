package dev.vesuvian.shaderpack;

import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

public final class PackCheck {
	private PackCheck() {
	}

	public static void main(String[] args) throws IOException {
		Path dir = Path.of(args[0]);
		Path out = Path.of(args.length > 1 ? args[1] : "build/packcheck");
		Files.createDirectories(out);
		SpirvCache spirv = new SpirvCache(out.resolve("spirv"));
		List<Path> packs;
		try (Stream<Path> s = Files.list(dir)) {
			packs = s.filter(p -> p.toString().endsWith(".zip") || Files.isDirectory(p)).sorted().toList();
		}
		int total = 0, failed = 0;
		List<ProgramGlsl.Attr> entity = List.of(new ProgramGlsl.Attr("Position", "vec3", false), new ProgramGlsl.Attr("Color", "vec4", false),
				new ProgramGlsl.Attr("UV0", "vec2", false), new ProgramGlsl.Attr("UV1", "ivec2", true), new ProgramGlsl.Attr("UV2", "ivec2", true),
				new ProgramGlsl.Attr("Normal", "vec3", false));
		for (Path p : packs) {
			Map<String, String> settings = new HashMap<>();
			Path txt = Path.of(p + ".txt");
			if (Files.isRegularFile(txt) && args.length > 2) {
				for (String l : Files.readAllLines(txt)) {
					int eq = l.indexOf('=');
					if (eq > 0 && !l.startsWith("#")) settings.put(l.substring(0, eq).trim(), l.substring(eq + 1).trim());
				}
			}
			try (ShaderPack pack = ShaderPack.load(p, settings, ShaderPack.standardMacros("AMD"))) {
				System.out.println("== " + pack.id + "  options=" + pack.options.options.size() + " props=" + pack.props.size());
				for (String dim : List.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end")) {
					String d = pack.dimensionDir(dim);
					List<String> names = new ArrayList<>();
					for (String g : ShaderPack.GBUFFERS) names.add("gbuffers_" + g);
					names.add("shadow");
					for (String pre : List.of("prepare", "deferred", "composite", "begin", "shadowcomp")) names.addAll(pack.passes(d, pre));
					names.add("final");
					for (String n : names) {
						ShaderPack.Files f = n.startsWith("gbuffers") || n.equals("shadow") ? pack.exact(d, n) : pack.exact(d, n);
						if (f == null) continue;
						total++;
						ProgramGlsl.Wrapper w = n.equals("gbuffers_terrain") || n.equals("gbuffers_water") || n.startsWith("shadow") || n.startsWith("gbuffers_terrain")
								? ProgramGlsl.Wrapper.TERRAIN : n.startsWith("gbuffers") ? ProgramGlsl.Wrapper.VANILLA : ProgramGlsl.Wrapper.COMPOSITE;
						String stage = "translate";
						String vsrc = null, fsrc = null;
						try {
							ProgramGlsl g = pack.translate(f, spirv);
							vsrc = g.vertexSource(w, entity);
							fsrc = g.fragmentSource();
							stage = "vertex";
							ByteBuffer v = spirv.compile(vsrc, true, f.vertex());
							MemoryUtil.memFree(v);
							stage = "fragment";
							ByteBuffer fr = spirv.compile(fsrc, false, f.fragment());
							MemoryUtil.memFree(fr);
						} catch (Exception e) {
							failed++;
							String msg = e.getMessage() == null ? e.toString() : e.getMessage();
							String[] lines = msg.split("\n");
							System.out.println("  FAIL " + d + "/" + n + " [" + w + "] " + stage + ": " + String.join(" | ", java.util.Arrays.copyOf(lines, Math.min(3, lines.length))));
							String safe = (pack.id + "_" + d + "_" + n).replaceAll("[^\\w.-]", "_");
							if (vsrc != null) Files.writeString(out.resolve(safe + ".vert"), vsrc);
							if (fsrc != null) Files.writeString(out.resolve(safe + ".frag"), fsrc);
							if (!(e instanceof PackGlsl.TranslateException) && !(e instanceof SpirvCache.CompileException)) e.printStackTrace(System.out);
						}
					}
				}
			} catch (IOException e) {
				System.out.println("== " + p.getFileName() + " failed to load: " + e.getMessage());
			}
		}
		System.out.println("programs " + total + ", failed " + failed);
		spirv.destroy();
	}
}
