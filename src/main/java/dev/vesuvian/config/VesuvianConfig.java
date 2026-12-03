package dev.vesuvian.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.vesuvian.Vesuvian;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

public final class VesuvianConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static VesuvianConfig instance;

	public boolean useVulkan = true;
	public boolean presentThread = true;
	public int queuedFrames = 2;
	public int workerThreads = 0;

	public String shaderPack = "";
	public boolean autoTuned = false;

	public boolean occlusionCulling = true;
	public int occlusionRefreshMs = 4;
	public boolean faceCulling = true;
	public boolean reuseWhenStill = true;
	public boolean skyAfterTerrain = true;
	public boolean packDepthPrepass = true;
	public boolean packEntityReplay = true;
	public boolean animateOnlyVisible = true;

	public boolean gpuModels = true;
	public boolean entityOcclusion = true;
	public boolean limitDistantMobs = true;
	public int limitStart = 12;
	public boolean skipEmptyOutline = true;

	public boolean showFps = true;
	public int fpsCorner = 0;
	public int hudCacheMode = 1;
	public int hudRate = 60;
	public boolean debugOverlay = false;
	public boolean profiler = false;

	public static VesuvianConfig get() {
		if (instance == null) instance = load();
		return instance;
	}

	public static void reset() {
		instance = new VesuvianConfig();
	}

	private static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve("vesuvian.json");
	}

	private static VesuvianConfig load() {
		try {
			if (Files.isRegularFile(file())) {
				VesuvianConfig c = GSON.fromJson(Files.readString(file()), VesuvianConfig.class);
				if (c != null) return c.clamp();
			}
		} catch (Exception e) {
			Vesuvian.LOG.warn("Ignoring unreadable config", e);
		}
		return new VesuvianConfig();
	}

	private VesuvianConfig clamp() {
		queuedFrames = Math.clamp(queuedFrames, 2, 3);
		workerThreads = Math.clamp(workerThreads, 0, 64);
		occlusionRefreshMs = Math.clamp(occlusionRefreshMs, 0, 50);
		limitStart = Math.clamp(limitStart, 0, 128);
		fpsCorner = Math.clamp(fpsCorner, 0, 3);
		hudCacheMode = Math.clamp(hudCacheMode, 0, 2);
		hudRate = Math.clamp(hudRate, 20, 240);
		if (shaderPack == null) shaderPack = "";
		return this;
	}

	public void save() {
		try {
			Files.createDirectories(file().getParent());
			Files.writeString(file(), GSON.toJson(this));
		} catch (Exception e) {
			Vesuvian.LOG.warn("Could not save config", e);
		}
	}
}
