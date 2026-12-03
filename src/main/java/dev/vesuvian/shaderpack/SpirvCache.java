package dev.vesuvian.shaderpack;

import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static org.lwjgl.util.shaderc.Shaderc.*;

public final class SpirvCache {
	private static final Logger LOG = LoggerFactory.getLogger("Vesuvian/Shaderc");
	private static final String VERSION = "1";
	private final Path dir;
	private final long compiler, options;

	public SpirvCache(Path dir) {
		this.dir = dir;
		compiler = shaderc_compiler_initialize();
		options = shaderc_compile_options_initialize();
		if (compiler == 0 || options == 0) throw new IllegalStateException("shaderc failed to initialize");
		shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_3);
		shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_performance);
	}

	public static final class CompileException extends Exception {
		public CompileException(String message) {
			super(message);
		}
	}

	public String preprocess(String source, boolean vertex, String name) throws CompileException {
		long r = run(source, kind(vertex), name, true);
		try {
			if (shaderc_result_get_compilation_status(r) != shaderc_compilation_status_success) throw new CompileException(shaderc_result_get_error_message(r));
			ByteBuffer b = shaderc_result_get_bytes(r);
			return b == null ? "" : StandardCharsets.UTF_8.decode(b).toString();
		} finally {
			shaderc_result_release(r);
		}
	}

	public ByteBuffer compile(String source, boolean vertex, String name) throws CompileException {
		Path file = dir.resolve(hash(source, vertex) + ".spv");
		try {
			if (Files.isRegularFile(file)) {
				byte[] bytes = Files.readAllBytes(file);
				if (bytes.length >= 20 && bytes.length % 4 == 0) return copy(bytes);
			}
		} catch (IOException e) {
			LOG.warn("Cannot read {}", file, e);
		}
		long r = run(source, kind(vertex), name, false);
		try {
			if (shaderc_result_get_compilation_status(r) != shaderc_compilation_status_success) throw new CompileException(shaderc_result_get_error_message(r));
			ByteBuffer b = shaderc_result_get_bytes(r);
			byte[] bytes = new byte[b.remaining()];
			b.get(bytes);
			try {
				Files.createDirectories(dir);
				Files.write(file, bytes);
			} catch (IOException e) {
				LOG.warn("Cannot write {}", file, e);
			}
			return copy(bytes);
		} finally {
			shaderc_result_release(r);
		}
	}

	private long run(String source, int kind, String name, boolean preprocess) {
		ByteBuffer src = MemoryUtil.memUTF8(source, false), file = MemoryUtil.memUTF8(name), entry = MemoryUtil.memUTF8("main");
		try {
			return preprocess ? shaderc_compile_into_preprocessed_text(compiler, src, kind, file, entry, options)
					: shaderc_compile_into_spv(compiler, src, kind, file, entry, options);
		} finally {
			MemoryUtil.memFree(src);
			MemoryUtil.memFree(file);
			MemoryUtil.memFree(entry);
		}
	}

	public ByteBuffer compile(String source, int kind, String name) throws CompileException {
		Path file = dir.resolve(hash(source, kind == shaderc_glsl_vertex_shader) + "-" + kind + ".spv");
		try {
			if (Files.isRegularFile(file)) {
				byte[] bytes = Files.readAllBytes(file);
				if (bytes.length >= 20 && bytes.length % 4 == 0) return copy(bytes);
			}
		} catch (IOException e) {
			LOG.warn("Cannot read {}", file, e);
		}
		long r = run(source, kind, name, false);
		try {
			if (shaderc_result_get_compilation_status(r) != shaderc_compilation_status_success) throw new CompileException(shaderc_result_get_error_message(r));
			ByteBuffer b = shaderc_result_get_bytes(r);
			byte[] bytes = new byte[b.remaining()];
			b.get(bytes);
			try {
				Files.createDirectories(dir);
				Files.write(file, bytes);
			} catch (IOException e) {
				LOG.warn("Cannot write {}", file, e);
			}
			return copy(bytes);
		} finally {
			shaderc_result_release(r);
		}
	}

	private static int kind(boolean vertex) {
		return vertex ? Shaderc.shaderc_glsl_vertex_shader : Shaderc.shaderc_glsl_fragment_shader;
	}

	private static ByteBuffer copy(byte[] bytes) {
		ByteBuffer out = MemoryUtil.memAlloc(bytes.length);
		out.put(bytes).flip();
		return out;
	}

	private static String hash(String source, boolean vertex) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			md.update((VERSION + (vertex ? "v" : "f")).getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(md.digest(source.getBytes(StandardCharsets.UTF_8)), 0, 20);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	public void destroy() {
		shaderc_compile_options_release(options);
		shaderc_compiler_release(compiler);
	}
}
