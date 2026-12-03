package dev.vesuvian.terrain;

import net.minecraft.client.renderer.chunk.*;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.List;

public final class GpuSectionMesh implements SectionMesh {
	private final TerrainRenderer owner;
	private final VisibilitySet visibility;
	private final List<BlockEntity> blockEntities;
	private final boolean solid, cutout;
	TranslucencyPointOfView pointOfView;
	final int sectionX, sectionY, sectionZ;
	final int translucentQuads, tripwireQuads;
	net.minecraft.client.renderer.texture.SpriteContents[] animated;
	float[] centers;
	int slot = -1;
	long vertexOffset = -1, indexOffset = -1;
	int liveIndex = -1;
	int distance;
	private boolean closed;

	GpuSectionMesh(TerrainRenderer owner, int sx, int sy, int sz, VisibilitySet visibility, List<BlockEntity> blockEntities,
			boolean solid, boolean cutout, int translucentQuads, int tripwireQuads, float[] centers, TranslucencyPointOfView pov) {
		this.owner = owner;
		this.sectionX = sx;
		this.sectionY = sy;
		this.sectionZ = sz;
		this.visibility = visibility;
		this.blockEntities = blockEntities;
		this.solid = solid;
		this.cutout = cutout;
		this.translucentQuads = translucentQuads;
		this.tripwireQuads = tripwireQuads;
		this.centers = centers;
		this.pointOfView = pov;
	}

	boolean closed() {
		return closed;
	}

	boolean ordered() {
		return translucentQuads > 0 || tripwireQuads > 0;
	}

	@Override
	public boolean isDifferentPointOfView(TranslucencyPointOfView p) {
		return !p.equals(pointOfView);
	}

	@Override
	public boolean hasRenderableLayers() {
		return slot >= 0;
	}

	@Override
	public boolean hasTranslucentGeometry() {
		return translucentQuads > 0;
	}

	@Override
	public boolean isEmpty(ChunkSectionLayer layer) {
		return switch (layer) {
			case SOLID -> !solid;
			case CUTOUT -> !cutout;
			case TRANSLUCENT -> translucentQuads == 0;
			case TRIPWIRE -> tripwireQuads == 0;
		};
	}

	@Override
	public List<BlockEntity> getRenderableBlockEntities() {
		return blockEntities;
	}

	@Override
	public boolean facesCanSeeEachother(Direction a, Direction b) {
		return visibility.visibilityBetween(a, b);
	}

	@Override
	public void close() {
		if (closed) return;
		closed = true;
		owner.release(this);
	}
}
