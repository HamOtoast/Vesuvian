package dev.vesuvian.terrain.mesh;

import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.lwjgl.system.MemoryUtil;

import java.util.List;

public final class MeshResult {
	public static final int SOLID = 0, CUTOUT = 1;
	public long vertices;
	public int vertexCount;
	public final int[][] quads = new int[2][QuadSink.BUCKETS];
	public int translucentQuads, tripwireQuads;
	public final int[] layerStart = new int[2];
	public int translucentStart, tripwireStart;
	public long translucentIndices;
	public float[] translucentCenters;
	public float minX, minY, minZ, maxX, maxY, maxZ;
	public VisibilitySet visibility;
	public List<BlockEntity> blockEntities;
	public net.minecraft.client.renderer.texture.SpriteContents[] animated;

	public boolean empty() {
		return vertexCount == 0;
	}

	public void free() {
		if (vertices != 0) MemoryUtil.nmemFree(vertices);
		if (translucentIndices != 0) MemoryUtil.nmemFree(translucentIndices);
		vertices = translucentIndices = 0;
	}
}
