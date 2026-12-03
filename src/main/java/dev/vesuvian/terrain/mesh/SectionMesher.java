package dev.vesuvian.terrain.mesh;

import com.mojang.blaze3d.vertex.PoseStack;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.model.BlockModelPart;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.lwjgl.system.MemoryUtil;

import java.util.ArrayList;
import java.util.List;

public final class SectionMesher {
	private final BlockRenderDispatcher blocks;
	private final BlockEntityRenderDispatcher blockEntities;
	private final QuadSink solid = new QuadSink(true), cutout = new QuadSink(true), translucent = new QuadSink(false), tripwire = new QuadSink(false);
	private final QuadSink[] all = {solid, cutout, translucent, tripwire};
	private final PoseStack pose = new PoseStack();
	private final RandomSource random = RandomSource.create();
	private final List<BlockModelPart> parts = new ObjectArrayList<>();
	private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

	public SectionMesher(BlockRenderDispatcher blocks, BlockEntityRenderDispatcher blockEntities) {
		this.blocks = blocks;
		this.blockEntities = blockEntities;
		for (QuadSink s : all) s.animated = animated;
	}

	private final java.util.Set<net.minecraft.client.renderer.texture.SpriteContents> animated = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

	private QuadSink sink(ChunkSectionLayer layer) {
		return switch (layer) {
			case SOLID -> solid;
			case CUTOUT -> cutout;
			case TRANSLUCENT -> translucent;
			case TRIPWIRE -> tripwire;
		};
	}

	public MeshResult build(SectionPos section, RenderSectionRegion region, float camX, float camY, float camZ) {
		MeshResult out = new MeshResult();
		VisGraph graph = new VisGraph();
		List<BlockEntity> entities = null;
		for (QuadSink s : all) s.reset();
		animated.clear();
		int ox = section.minBlockX(), oy = section.minBlockY(), oz = section.minBlockZ();

		dev.vesuvian.backend.PackRenderer pack = dev.vesuvian.backend.PackRenderer.get();
		it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap<BlockState> ids = pack == null ? null : pack.ids.blocks;
		for (QuadSink s : all) {
			s.separateAo = pack != null && pack.separateAo;
			s.blockId = 0xFFFF;
			s.blockPos = 0;
		}
		ModelBlockRenderer.enableCaching();
		try {
			for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
				pos.set(ox + x, oy + y, oz + z);
				BlockState state = region.getBlockState(pos);
				if (state.isAir()) continue;
				if (state.isSolidRender()) graph.setOpaque(pos);
				if (state.hasBlockEntity()) {
					BlockEntity be = region.getBlockEntity(pos);
					if (be != null && rendersInSection(be)) {
						if (entities == null) entities = new ArrayList<>();
						entities.add(be);
					}
				}
				FluidState fluid = state.getFluidState();
				if (ids != null) {
					int lp = x | y << 4 | z << 8 | (Math.min(15, state.getLightEmission()) << 12);
					int id = fluid.isEmpty() ? ids.getInt(state) : ids.getInt(fluid.createLegacyBlock());
					for (QuadSink s : all) {
						s.blockId = id;
						s.blockPos = lp;
					}
				}
				if (ids != null && !fluid.isEmpty()) for (QuadSink s : all) s.blockFlags = 1;
				if (!fluid.isEmpty()) blocks.renderLiquid(pos, region, sink(ItemBlockRenderTypes.getRenderLayer(fluid)), state, fluid);
				if (ids != null && !fluid.isEmpty()) for (QuadSink s : all) {
					s.blockId = ids.getInt(state);
					s.blockFlags = 0;
				}
				if (state.getRenderShape() == RenderShape.MODEL) {
					random.setSeed(state.getSeed(pos));
					blocks.getBlockModel(state).collectParts(random, parts);
					pose.pushPose();
					pose.translate(x, y, z);
					blocks.renderBatched(state, pos, region, pose, sink(ItemBlockRenderTypes.getChunkRenderType(state)), true, parts);
					pose.popPose();
					parts.clear();
				}
			}
		} finally {
			ModelBlockRenderer.clearCache();
			parts.clear();
		}

		for (QuadSink s : all) s.finish();
		if (!animated.isEmpty()) out.animated = animated.toArray(new net.minecraft.client.renderer.texture.SpriteContents[0]);
		out.visibility = graph.resolve();
		out.blockEntities = entities == null ? List.of() : entities;
		layout(out);
		if (out.translucentQuads > 0) {
			out.translucentCenters = TranslucentSort.centers(out.vertices + (long) out.translucentStart * TerrainVertex.STRIDE, out.translucentQuads);
			out.translucentIndices = TranslucentSort.sortedIndices(out.translucentCenters, camX, camY, camZ);
		}
		return out;
	}

	private <E extends BlockEntity> boolean rendersInSection(E be) {
		BlockEntityRenderer<E, ?> r = blockEntities.getRenderer(be);
		return r != null && !r.shouldRenderOffScreen();
	}

	private void layout(MeshResult out) {
		int quads = 0;
		QuadSink[] opaque = {solid, cutout};
		for (int l = 0; l < 2; l++) {
			out.layerStart[l] = quads * 4;
			for (int b = 0; b < QuadSink.BUCKETS; b++) quads += out.quads[l][b] = opaque[l].quads(b);
		}
		out.translucentStart = quads * 4;
		quads += out.translucentQuads = translucent.quads(0);
		out.tripwireStart = quads * 4;
		quads += out.tripwireQuads = tripwire.quads(0);
		out.vertexCount = quads * 4;
		if (quads == 0) return;

		out.vertices = MemoryUtil.nmemAllocChecked((long) quads * TerrainVertex.QUAD);
		long p = out.vertices;
		for (QuadSink s : opaque) for (int b = 0; b < QuadSink.BUCKETS; b++) p = copy(s, b, p);
		p = copy(translucent, 0, p);
		copy(tripwire, 0, p);

		out.minX = out.minY = out.minZ = Float.POSITIVE_INFINITY;
		out.maxX = out.maxY = out.maxZ = Float.NEGATIVE_INFINITY;
		for (QuadSink s : all) {
			out.minX = Math.min(out.minX, s.minX);
			out.minY = Math.min(out.minY, s.minY);
			out.minZ = Math.min(out.minZ, s.minZ);
			out.maxX = Math.max(out.maxX, s.maxX);
			out.maxY = Math.max(out.maxY, s.maxY);
			out.maxZ = Math.max(out.maxZ, s.maxZ);
		}
	}

	private static long copy(QuadSink s, int bucket, long to) {
		long bytes = (long) s.quads(bucket) * TerrainVertex.QUAD;
		if (bytes > 0) MemoryUtil.memCopy(s.pointer(bucket), to, bytes);
		return to + bytes;
	}

	public void free() {
		for (QuadSink s : all) s.free();
	}
}
