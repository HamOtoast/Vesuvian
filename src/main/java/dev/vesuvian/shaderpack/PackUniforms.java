package dev.vesuvian.shaderpack;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class PackUniforms implements Expr.Scope {
	private record Custom(String name, String type, Expr.Node node, boolean uniform) {
	}

	private final Map<String, double[]> v = new HashMap<>(256);
	private final Map<String, double[]> custom = new HashMap<>();
	private final List<Custom> customs = new ArrayList<>();
	private final IdMaps ids;
	private final ShaderPack pack;
	public final Matrix4f view = new Matrix4f(), proj = new Matrix4f(), viewInv = new Matrix4f(), projInv = new Matrix4f(), bob = new Matrix4f();
	public static final Matrix4f PURE_PROJECTION = new Matrix4f();
	public static boolean pureProjectionSet;
	public final Matrix4f shadowView = new Matrix4f(), shadowProj = new Matrix4f();
	private final Matrix4f prevView = new Matrix4f(), prevProj = new Matrix4f();
	private Vec3 prevCamera = Vec3.ZERO;
	private boolean first = true;
	private long lastNanos;
	private double timeCounter;
	private int frameCounter;
	private double eyeBlock = -1, eyeSky = -1, wetness, centerDepth = 1;
	public float shadowDistance = 160, sunPathRotation, shadowInterval = 2, shadowFar = 256;
	public int shadowResolution = 1024;
	public float wetnessHalflife = 600, drynessHalflife = 200, eyeHalflife = 10, centerHalflife = 1;
	public final Vector4f fog = new Vector4f(), fogParams = new Vector4f(), sky = new Vector4f();
	public int renderStage;
	public float seconds;

	public PackUniforms(ShaderPack pack, IdMaps ids) {
		this.pack = pack;
		this.ids = ids;
		for (Map.Entry<String, String> e : pack.props.entrySet()) {
			String k = e.getKey();
			boolean uniform = k.startsWith("uniform."), variable = k.startsWith("variable.");
			if (!uniform && !variable) continue;
			String[] parts = k.split("\\.", 3);
			if (parts.length < 3) continue;
			try {
				customs.add(new Custom(parts[2], parts[1], Expr.parse(e.getValue()), uniform));
			} catch (RuntimeException ex) {
				dev.vesuvian.Vesuvian.LOG.warn("Shader pack {}: ignoring {} ({})", pack.id, k, ex.getMessage());
			}
		}
	}

	@Override
	public double[] get(String name) {
		double[] c = custom.get(name);
		if (c != null) return c;
		c = v.get(name);
		if (c != null) return c;
		if (name.startsWith("BIOME_")) return new double[]{biomeId(name.substring(6).toLowerCase())};
		return switch (name) {
			case "PPT_NONE" -> new double[]{0};
			case "PPT_RAIN" -> new double[]{1};
			case "PPT_SNOW" -> new double[]{2};
			default -> name.startsWith("CAT_") ? new double[]{category(name.substring(4))} : null;
		};
	}

	@Override
	public double seconds() {
		return seconds;
	}

	private static final String[] CATEGORIES = {"NONE", "TAIGA", "EXTREME_HILLS", "JUNGLE", "MESA", "PLAINS", "SAVANNA", "ICY", "THE_END", "BEACH",
			"FOREST", "OCEAN", "DESERT", "RIVER", "SWAMP", "MUSHROOM", "NETHER"};

	private static int category(String n) {
		for (int i = 0; i < CATEGORIES.length; i++) if (CATEGORIES[i].equals(n)) return i;
		return 0;
	}

	private int biomeId(String path) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) return -1;
		var reg = level.registryAccess().lookupOrThrow(Registries.BIOME);
		Biome b = reg.getValue(Identifier.withDefaultNamespace(path));
		return b == null ? -1 : reg.getId(b);
	}

	private void put(String n, double... x) {
		v.put(n, x);
	}

	private void put(String n, Vec3 p) {
		v.put(n, new double[]{p.x, p.y, p.z});
	}

	private void put(String n, Vector3f p) {
		v.put(n, new double[]{p.x, p.y, p.z});
	}

	private void put(String n, Matrix4fc m) {
		float[] f = m.get(new float[16]);
		double[] d = new double[16];
		for (int i = 0; i < 16; i++) d[i] = f[i];
		v.put(n, d);
	}

	private void put(String n, boolean b) {
		v.put(n, new double[]{b ? 1 : 0});
	}

	public void update(Camera camera, Matrix4fc viewMatrix, Matrix4fc projection, Vector4f fogColor, float partial, int width, int height) {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		Entity cam = camera.entity();
		if (level == null || cam == null) return;
		long now = System.nanoTime();
		double dt = first ? 0 : Math.min(1, (now - lastNanos) / 1e9);
		lastNanos = now;
		timeCounter = (timeCounter + dt) % 3600;
		seconds = (float) timeCounter;
		frameCounter = (frameCounter + 1) % 720720;
		v.clear();
		Vec3 pos = camera.position();
		if (first) {
			prevView.set(viewMatrix);
			prevProj.set(projection);
			prevCamera = pos;
		}
		if (pureProjectionSet) {
			proj.set(PURE_PROJECTION);
			new Matrix4f(PURE_PROJECTION).invert().mul(projection, bob);
			bob.mul(viewMatrix, view);
		} else {
			bob.identity();
			view.set(viewMatrix);
			proj.set(projection);
		}
		view.invert(viewInv);
		proj.invert(projInv);
		put("gbufferModelView", view);
		put("gbufferModelViewInverse", viewInv);
		put("gbufferProjection", proj);
		put("gbufferProjectionInverse", projInv);
		put("gbufferPreviousModelView", prevView);
		put("gbufferPreviousProjection", prevProj);
		put("cameraPosition", pos);
		put("previousCameraPosition", prevCamera);
		put("cameraPositionInt", Math.floor(pos.x), Math.floor(pos.y), Math.floor(pos.z));
		put("cameraPositionFract", pos.x - Math.floor(pos.x), pos.y - Math.floor(pos.y), pos.z - Math.floor(pos.z));
		put("previousCameraPositionInt", Math.floor(prevCamera.x), Math.floor(prevCamera.y), Math.floor(prevCamera.z));
		put("previousCameraPositionFract", prevCamera.x - Math.floor(prevCamera.x), prevCamera.y - Math.floor(prevCamera.y), prevCamera.z - Math.floor(prevCamera.z));
		put("frameCounter", frameCounter);
		put("frameTime", dt);
		put("frameTimeCounter", timeCounter);
		put("viewWidth", width);
		put("viewHeight", height);
		put("aspectRatio", width / (double) Math.max(1, height));
		put("near", 0.05);
		put("far", mc.options.getEffectiveRenderDistance() * 16.0);
		long day = level.getDayTime();
		put("worldTime", Math.floorMod(day, 24000L));
		put("worldDay", Math.floorDiv(day, 24000L));
		var probe = camera.attributeProbe();
		float sunDeg = probe.getValue(EnvironmentAttributes.SUN_ANGLE, partial);
		double celestial = sunDeg / 360.0;
		celestial -= Math.floor(celestial);
		put("moonPhase", probe.getValue(EnvironmentAttributes.MOON_PHASE, partial).ordinal());
		int sky = probe.getValue(EnvironmentAttributes.SKY_COLOR, partial);
		put("skyColor", (sky >> 16 & 255) / 255.0, (sky >> 8 & 255) / 255.0, (sky & 255) / 255.0);
		this.sky.set((sky >> 16 & 255) / 255f, (sky >> 8 & 255) / 255f, (sky & 255) / 255f, 1f);
		put("cloudHeight", probe.getValue(EnvironmentAttributes.CLOUD_HEIGHT, partial));
		put("fogColor", fogColor.x, fogColor.y, fogColor.z);
		fog.set(fogColor.x, fogColor.y, fogColor.z, 1);
		put("fogStart", fogParams.y);
		put("fogEnd", fogParams.z);
		put("fogDensity", fogParams.x);
		put("fogMode", 9729);
		put("fogShape", 1);
		double rain = level.getRainLevel(partial);
		put("rainStrength", rain);
		put("thunderStrength", level.getThunderLevel(partial));
		double target = rain;
		double hl = (target > wetness ? wetnessHalflife : drynessHalflife) / 20.0;
		wetness = first ? target : target + (wetness - target) * Math.exp(-dt * Math.log(2) / Math.max(1e-3, hl));
		put("wetness", wetness);

		double sunAngle = celestial < 0.75 ? celestial + 0.25 : celestial - 0.75;
		double shadowAngle = sunAngle > 0.5 ? sunAngle - 0.5 : sunAngle;
		put("sunAngle", sunAngle);
		put("shadowAngle", shadowAngle);
		float angle = (float) (celestial * -360.0);
		Matrix4f rot = new Matrix4f().rotateX((float) Math.toRadians(90)).rotateZ((float) Math.toRadians(sunAngle <= 0.5 ? angle : angle + 180))
				.rotateX((float) Math.toRadians(sunPathRotation));
		Vector3f light = new Matrix4f(rot).invert().transformDirection(new Vector3f(0, 0, 1)).normalize();
		Vector3f sunDir = sunAngle <= 0.5 ? new Vector3f(light) : new Vector3f(light).negate();
		Vector3f sunView = view.transformDirection(new Vector3f(sunDir).mul(100));
		Vector3f moonView = view.transformDirection(new Vector3f(sunDir).negate().mul(100));
		put("sunPosition", sunView);
		put("moonPosition", moonView);
		put("shadowLightPosition", sunAngle <= 0.5 ? sunView : moonView);
		put("upPosition", view.transformDirection(new Vector3f(0, 100, 0)));
		shadowView.identity().translate(0, 0, -100).mul(rot);
		float t = shadowInterval;
		if (t > 0) {
			shadowView.translate((float) (pos.x % t) - t / 2, (float) (pos.y % t) - t / 2, (float) (pos.z % t) - t / 2);
		}
		shadowProj.setOrtho(-shadowDistance, shadowDistance, -shadowDistance, shadowDistance, 0.05f, shadowFar);
		put("shadowModelView", shadowView);
		put("shadowModelViewInverse", new Matrix4f(shadowView).invert());
		put("shadowProjection", shadowProj);
		put("shadowProjectionInverse", new Matrix4f(shadowProj).invert());

		FogType fluid = camera.getFluidInCamera();
		put("isEyeInWater", fluid == FogType.WATER ? 1 : fluid == FogType.LAVA ? 2 : fluid == FogType.POWDER_SNOW ? 3 : 0);
		Vec3 eye = cam.getEyePosition(partial);
		BlockPos eb = BlockPos.containing(eye);
		double bl = level.getBrightness(LightLayer.BLOCK, eb) * 16.0, sl = level.getBrightness(LightLayer.SKY, eb) * 16.0;
		put("eyeBrightness", bl, sl);
		double k = Math.exp(-dt * Math.log(2) / Math.max(1e-3, eyeHalflife / 20.0));
		eyeBlock = eyeBlock < 0 ? bl : bl + (eyeBlock - bl) * k;
		eyeSky = eyeSky < 0 ? sl : sl + (eyeSky - sl) * k;
		put("eyeBrightnessSmooth", Math.round(eyeBlock), Math.round(eyeSky));
		put("eyeAltitude", eye.y);
		put("eyePosition", eye);
		put("relativeEyePosition", eye.subtract(pos));
		Vec3 look = cam.getViewVector(partial);
		put("playerLookVector", look);
		put("playerBodyVector", look);
		put("screenBrightness", mc.options.gamma().get());
		put("hideGUI", mc.options.hideGui);
		put("heightLimit", level.getHeight());
		put("bedrockLevel", level.getMinY());
		put("logicalHeightLimit", level.getHeight());
		put("isRightHanded", mc.options.mainHand().get() == HumanoidArm.RIGHT);
		LocalPlayer player = mc.player;
		if (player != null) {
			put("nightVision", player.hasEffect(MobEffects.NIGHT_VISION) ? GameRenderer.getNightVisionScale(player, partial) : 0);
			put("blindness", player.getEffectBlendFactor(MobEffects.BLINDNESS, partial));
			double dark = player.getEffectBlendFactor(MobEffects.DARKNESS, partial) * mc.options.darknessEffectScale().get();
			put("darknessFactor", dark);
			put("darknessLightFactor", dark * 0.45);
			put("playerMood", player.getCurrentMood());
			put("currentPlayerHealth", player.getHealth() / Math.max(1, player.getMaxHealth()));
			put("maxPlayerHealth", player.getMaxHealth());
			put("currentPlayerHunger", player.getFoodData().getFoodLevel() / 20.0);
			put("maxPlayerHunger", 20);
			put("currentPlayerAir", player.getAirSupply() / (double) Math.max(1, player.getMaxAirSupply()));
			put("maxPlayerAir", player.getMaxAirSupply());
			put("currentPlayerArmor", player.getArmorValue() / 20.0);
			put("maxPlayerArmor", 20);
			put("isSpectator", player.isSpectator());
			put("isElytraFlying", player.isFallFlying());
			put("isDead", player.isDeadOrDying());
			held("heldItemId", "heldBlockLightValue", player.getMainHandItem());
			held("heldItemId2", "heldBlockLightValue2", player.getOffhandItem());
		}
		put("is_alive", cam.isAlive());
		put("is_burning", cam.isOnFire());
		put("is_child", cam instanceof LivingEntity le && le.isBaby());
		put("is_glowing", cam.isCurrentlyGlowing());
		put("is_hurt", cam instanceof LivingEntity le && le.hurtTime > 0);
		put("is_in_lava", cam.isInLava());
		put("is_in_water", cam.isInWater());
		put("is_invisible", cam.isInvisible());
		put("is_on_ground", cam.onGround());
		put("is_ridden", cam.isVehicle());
		put("is_riding", cam.isPassenger());
		put("is_sneaking", cam.isCrouching());
		put("is_sprinting", cam.isSprinting());
		put("is_wet", cam.isInWaterOrRain());
		Holder<Biome> biome = level.getBiome(eb);
		var reg = level.registryAccess().lookupOrThrow(Registries.BIOME);
		put("biome", reg.getId(biome.value()));
		put("biome_category", 0);
		put("biome_precipitation", biome.value().getPrecipitationAt(eb, level.getSeaLevel()).ordinal());
		put("temperature", biome.value().getBaseTemperature());
		put("rainfall", 0.5);
		double[] bolt = {0, 0, 0, 0};
		for (Entity e : level.entitiesForRendering()) {
			if (e instanceof LightningBolt) {
				Vec3 p = e.position().subtract(pos);
				bolt = new double[]{p.x, p.y, p.z, 1};
				break;
			}
		}
		put("lightningBoltPosition", bolt);
		var atlas = mc.getTextureManager().getTexture(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS).getTexture();
		put("atlasSize", atlas.getWidth(0), atlas.getHeight(0));
		HitResult hit = mc.hitResult;
		double dist = hit != null && hit.getType() == HitResult.Type.BLOCK ? hit.getLocation().distanceTo(pos) : mc.options.getEffectiveRenderDistance() * 16.0;
		Vector4f clip = proj.transform(new Vector4f(0, 0, (float) -Math.max(0.06, dist), 1));
		double depth = clip.w == 0 ? 1 : (clip.z / clip.w) * 0.5 + 0.5;
		double ck = Math.exp(-dt * Math.log(2) / Math.max(1e-3, centerHalflife / 20.0));
		centerDepth = first ? depth : depth + (centerDepth - depth) * ck;
		put("centerDepthSmooth", centerDepth);
		put("entityId", 0);
		put("blockEntityId", 0);
		put("currentRenderedItemId", 0);
		put("bossBattle", 0);
		put("renderStage", renderStage);
		put("dhRenderDistance", 0);
		put("dhNearPlane", 0.05);
		put("dhFarPlane", mc.options.getEffectiveRenderDistance() * 16.0);
		put("blendFunc", 1, 0, 1, 0);
		custom.clear();
		for (Custom c : customs) {
			double[] r;
			try {
				r = c.node.eval(this);
			} catch (RuntimeException e) {
				r = new double[]{0};
			}
			custom.put(c.name, convert(c.type, r));
		}
		prevView.set(view);
		prevProj.set(proj);
		prevCamera = pos;
		first = false;
	}

	private void held(String idName, String lightName, ItemStack stack) {
		put(idName, stack.isEmpty() ? 0 : ids.items.getInt(stack.getItem()));
		int light = stack.getItem() instanceof BlockItem b ? b.getBlock().defaultBlockState().getLightEmission() : 0;
		put(lightName, light);
	}

	private static double[] convert(String type, double[] r) {
		int n = switch (type) {
			case "vec2", "ivec2" -> 2;
			case "vec3", "ivec3" -> 3;
			case "vec4", "ivec4" -> 4;
			default -> 1;
		};
		double[] o = new double[n];
		for (int i = 0; i < n; i++) o[i] = r.length == 0 ? 0 : r[Math.min(i, r.length - 1)];
		if (type.equals("int") || type.startsWith("ivec")) for (int i = 0; i < n; i++) o[i] = (long) o[i];
		if (type.equals("bool")) o[0] = o[0] != 0 ? 1 : 0;
		return o;
	}

	public void write(ProgramGlsl.Member m, long address, boolean shadow, float depthScale) {
		double[] val = switch (m.name()) {
			case "vsv_view" -> mat(shadow ? shadowView : view);
			case "vsv_proj" -> mat(shadow ? shadowProj : proj);
			case "vsv_viewInv" -> mat(viewInv);
			case "vsv_fogColor" -> new double[]{fog.x, fog.y, fog.z, fog.w};
			case "vsv_fogParams" -> new double[]{fogParams.x, fogParams.y, fogParams.z, 1.0 / Math.max(1e-3, fogParams.z - fogParams.y)};
			case "vsv_misc" -> new double[]{depthScale, depthScale < 1 ? 1 : 0, 0, 0};
			case "vsv_bob" -> mat(shadow ? new Matrix4f() : bob);
			case "renderStage" -> new double[]{renderStage};
			default -> get(m.name());
		};
		writeValue(m.type(), m.arrayLength(), val, address);
	}

	private static double[] mat(Matrix4fc m) {
		float[] f = m.get(new float[16]);
		double[] d = new double[16];
		for (int i = 0; i < 16; i++) d[i] = f[i];
		return d;
	}

	private static void writeValue(String type, int array, double[] val, long a) {
		if (array > 0) {
			int[] sa = PackGlsl.std140(type);
			int stride = (sa[0] + 15) & ~15;
			MemoryUtil.memSet(a, 0, (long) stride * array);
			if (val == null) return;
			int per = Math.max(1, sa[0] / 4);
			for (int i = 0; i < array; i++) {
				double[] e = new double[per];
				for (int j = 0; j < per && i * per + j < val.length; j++) e[j] = val[i * per + j];
				writeValue(type, 0, e, a + (long) i * stride);
			}
			return;
		}
		boolean integer = PackGlsl.isInteger(type);
		switch (type) {
			case "mat4" -> {
				for (int i = 0; i < 16; i++) MemoryUtil.memPutFloat(a + i * 4L, val != null && val.length == 16 ? (float) val[i] : i % 5 == 0 ? 1 : 0);
			}
			case "mat3" -> {
				for (int c = 0; c < 3; c++) for (int r = 0; r < 4; r++) {
					float x = 0;
					if (r < 3 && val != null) x = val.length == 16 ? (float) val[c * 4 + r] : val.length == 9 ? (float) val[c * 3 + r] : 0;
					else if (r < 3 && c == r) x = 1;
					MemoryUtil.memPutFloat(a + c * 16L + r * 4L, x);
				}
			}
			case "mat2" -> {
				for (int c = 0; c < 2; c++) for (int r = 0; r < 4; r++) MemoryUtil.memPutFloat(a + c * 16L + r * 4L, r < 2 && val != null && val.length >= 4 ? (float) val[c * 2 + r] : 0);
			}
			default -> {
				int n = Math.max(1, PackGlsl.std140(type)[0] / 4);
				for (int i = 0; i < n; i++) {
					double x = val == null || val.length == 0 ? 0 : val[Math.min(i, val.length - 1)];
					if (val != null && i >= val.length) x = 0;
					if (integer) MemoryUtil.memPutInt(a + i * 4L, type.startsWith("b") ? (x != 0 ? 1 : 0) : (int) (long) x);
					else MemoryUtil.memPutFloat(a + i * 4L, (float) x);
				}
			}
		}
	}
}
