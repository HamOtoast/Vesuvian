package dev.vesuvian.shaderpack;

import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class IdMaps {
	public static final int NONE = 0xFFFF;
	public final Reference2IntOpenHashMap<BlockState> blocks = new Reference2IntOpenHashMap<>();
	public final Reference2IntOpenHashMap<Item> items = new Reference2IntOpenHashMap<>();
	public final Reference2IntOpenHashMap<EntityType<?>> entities = new Reference2IntOpenHashMap<>();

	public IdMaps() {
		blocks.defaultReturnValue(NONE);
		items.defaultReturnValue(0);
		entities.defaultReturnValue(0);
	}

	public static IdMaps load(ShaderPack pack) {
		IdMaps m = new IdMaps();
		String b = pack.files.read("shaders/block.properties");
		if (b != null) m.loadBlocks(Props.parse(b, pack.macros));
		String i = pack.files.read("shaders/item.properties");
		if (i != null) {
			for (Map.Entry<String, String> e : Props.parse(i, pack.macros).entrySet()) {
				Integer id = id(e.getKey(), "item.");
				if (id == null) continue;
				for (String name : e.getValue().split("\\s+")) {
					Identifier rl = Identifier.tryParse(name.contains(":") ? name : "minecraft:" + name);
					if (rl == null) continue;
					Optional<Item> item = BuiltInRegistries.ITEM.getOptional(rl);
					item.ifPresent(it -> m.items.putIfAbsent(it, (int) id));
				}
			}
		}
		String en = pack.files.read("shaders/entity.properties");
		if (en != null) {
			for (Map.Entry<String, String> e : Props.parse(en, pack.macros).entrySet()) {
				Integer id = id(e.getKey(), "entity.");
				if (id == null) continue;
				for (String name : e.getValue().split("\\s+")) {
					Identifier rl = Identifier.tryParse(name.contains(":") ? name : "minecraft:" + name);
					if (rl == null) continue;
					BuiltInRegistries.ENTITY_TYPE.getOptional(rl).ifPresent(t -> m.entities.putIfAbsent(t, (int) id));
				}
			}
		}
		return m;
	}

	private static Integer id(String key, String prefix) {
		if (!key.startsWith(prefix)) return null;
		try {
			return Integer.parseInt(key.substring(prefix.length()).trim());
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private record Entry(Block block, List<String[]> props, int id) {
	}

	private void loadBlocks(Map<String, String> props) {
		List<Entry> generic = new ArrayList<>(), specific = new ArrayList<>();
		for (Map.Entry<String, String> e : props.entrySet()) {
			Integer id = id(e.getKey(), "block.");
			if (id == null || id < 0 || id >= NONE) continue;
			for (String token : e.getValue().split("\\s+")) {
				if (token.isEmpty()) continue;
				String[] parts = token.split(":");
				String ns = "minecraft", name;
				int k;
				if (parts.length >= 2 && !parts[1].contains("=")) {
					ns = parts[0];
					name = parts[1];
					k = 2;
				} else {
					name = parts[0];
					k = 1;
				}
				Identifier rl = Identifier.tryParse(ns + ":" + name);
				if (rl == null) continue;
				Optional<Block> block = BuiltInRegistries.BLOCK.getOptional(rl);
				if (block.isEmpty()) continue;
				List<String[]> ps = new ArrayList<>();
				for (int j = k; j < parts.length; j++) {
					String[] kv = parts[j].split("=", 2);
					if (kv.length == 2) ps.add(kv);
				}
				(ps.isEmpty() ? generic : specific).add(new Entry(block.get(), ps, id));
			}
		}
		for (Entry en : generic) for (BlockState s : en.block.getStateDefinition().getPossibleStates()) blocks.putIfAbsent(s, en.id);
		for (Entry en : specific) {
			for (BlockState s : en.block.getStateDefinition().getPossibleStates()) {
				if (matches(s, en.props)) blocks.put(s, en.id);
			}
		}
	}

	private static boolean matches(BlockState s, List<String[]> props) {
		for (String[] kv : props) {
			Property<?> p = s.getBlock().getStateDefinition().getProperty(kv[0]);
			if (p == null) return false;
			String value = name(p, s);
			boolean any = false;
			for (String v : kv[1].split(",")) if (v.equals(value)) any = true;
			if (!any) return false;
		}
		return true;
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static String name(Property p, BlockState s) {
		return p.getName(s.getValue(p));
	}
}
