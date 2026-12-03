package dev.vesuvian.entity;

import dev.vesuvian.VulkanBootstrap;
import dev.vesuvian.config.VesuvianConfig;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;

import java.util.ArrayList;

public final class EntityCache {
	public interface Holder {
		EntityRenderState vesuvian$state();

		long vesuvian$stateTime();

		void vesuvian$setState(EntityRenderState state, long time);
	}

	public interface Poses {
		ArrayList<Pose> vesuvian$poses();

		void vesuvian$setPoses(ArrayList<Pose> poses);
	}

	public static final class Pose {
		final Model<?> model;
		int[] parts, cubes;
		boolean valid;

		Pose(Model<?> model) {
			this.model = model;
		}
	}

	private EntityCache() {
	}

	private static long interval(double distanceSquared) {
		int start = VesuvianConfig.get().limitStart;
		if (distanceSquared < start * start) return 0;
		if (distanceSquared < 32 * 32) return 8_000_000L;
		return distanceSquared < 64 * 64 ? 16_000_000L : 33_000_000L;
	}

	public static EntityRenderState reuse(Entity e, double distanceSquared) {
		if (!enabled(e)) return null;
		Holder h = (Holder) e;
		EntityRenderState s = h.vesuvian$state();
		if (s == null) return null;
		return System.nanoTime() - h.vesuvian$stateTime() < interval(distanceSquared) ? s : null;
	}

	public static void store(Entity e, EntityRenderState state, double distanceSquared) {
		if (!enabled(e)) return;
		if (interval(distanceSquared) == 0) {
			((Holder) e).vesuvian$setState(null, 0);
			return;
		}
		Holder h = (Holder) e;
		ArrayList<Pose> poses = h.vesuvian$state() == null ? null : ((Poses) h.vesuvian$state()).vesuvian$poses();
		if (poses == null) poses = new ArrayList<>(3);
		else for (int i = 0; i < poses.size(); i++) poses.get(i).valid = false;
		((Poses) state).vesuvian$setPoses(poses);
		h.vesuvian$setState(state, System.nanoTime());
	}

	private static boolean enabled(Entity e) {
		return e instanceof Mob && VulkanBootstrap.active() && VesuvianConfig.get().limitDistantMobs;
	}

	public static Pose pose(Object state, Model<?> model) {
		if (!(state instanceof Poses p)) return null;
		ArrayList<Pose> poses = p.vesuvian$poses();
		if (poses == null) return null;
		for (int i = 0; i < poses.size(); i++) if (poses.get(i).model == model) return poses.get(i);
		Pose fresh = new Pose(model);
		poses.add(fresh);		return fresh;
	}

	public static boolean recorded(Pose pose) {
		return pose != null && pose.valid;
	}
}
