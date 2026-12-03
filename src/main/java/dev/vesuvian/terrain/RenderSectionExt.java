package dev.vesuvian.terrain;

import dev.vesuvian.terrain.mesh.MeshWorkers;
import net.minecraft.client.renderer.chunk.SectionMesh;

public interface RenderSectionExt {
	MeshWorkers.Task vesuvian$build();

	void vesuvian$setBuild(MeshWorkers.Task task);

	MeshWorkers.Task vesuvian$sort();

	void vesuvian$setSort(MeshWorkers.Task task);

	void vesuvian$install(SectionMesh mesh);

	long vesuvian$uploadedTime();

	void vesuvian$setUploadedTime(long ms);

	long vesuvian$fadeDuration();
}
