package dev.vesuvian.shaderpack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

public final class PackFiles implements AutoCloseable {
	private final FileSystem zip;
	private final Path root;
	public final String name;

	private PackFiles(FileSystem zip, Path root, String name) {
		this.zip = zip;
		this.root = root;
		this.name = name;
	}

	public static PackFiles open(Path path) throws IOException {
		String name = path.getFileName().toString();
		if (Files.isDirectory(path)) return new PackFiles(null, findRoot(path), name);
		FileSystem fs = FileSystems.newFileSystem(path);
		return new PackFiles(fs, findRoot(fs.getPath("/")), name);
	}

	private static Path findRoot(Path p) throws IOException {
		if (Files.isDirectory(p.resolve("shaders"))) return p;
		try (Stream<Path> s = Files.list(p)) {
			for (Path c : s.toList()) if (Files.isDirectory(c.resolve("shaders"))) return c;
		}
		return p;
	}

	public boolean valid() {
		return Files.isDirectory(root.resolve("shaders"));
	}

	private Path path(String rel) {
		String r = rel.replace('\\', '/');
		while (r.startsWith("/")) r = r.substring(1);
		return root.resolve(r);
	}

	public boolean exists(String rel) {
		return Files.isRegularFile(path(rel));
	}

	public boolean isDirectory(String rel) {
		return Files.isDirectory(path(rel));
	}

	public String read(String rel) {
		byte[] b = bytes(rel);
		if (b == null) return null;
		String s = new String(b, StandardCharsets.UTF_8);
		return s.startsWith("﻿") ? s.substring(1) : s;
	}

	public byte[] bytes(String rel) {
		Path p = path(rel);
		try {
			return Files.isRegularFile(p) ? Files.readAllBytes(p) : null;
		} catch (IOException e) {
			return null;
		}
	}

	public List<String> list(String dir) {
		List<String> out = new ArrayList<>();
		Path p = path(dir);
		if (!Files.isDirectory(p)) return out;
		try (Stream<Path> s = Files.list(p)) {
			s.forEach(c -> out.add(c.getFileName().toString().replace("/", "")));
		} catch (IOException ignored) {
		}
		return out;
	}

	public List<String> walk(String dir) {
		List<String> out = new ArrayList<>();
		Path p = path(dir);
		if (!Files.isDirectory(p)) return out;
		try (Stream<Path> s = Files.walk(p)) {
			s.filter(Files::isRegularFile).forEach(c -> out.add(root.relativize(c).toString().replace('\\', '/')));
		} catch (IOException ignored) {
		}
		return out;
	}

	@Override
	public void close() {
		try {
			if (zip != null) zip.close();
		} catch (IOException ignored) {
		}
	}
}
