# Vesuvian: Vulkan renderer for Minecraft 1.21.11

Status legend: `[ ]` not started, `[~]` partial, `[x]` written (compiles), `[T]` run and tested.

## Fixed decisions
- Minecraft **1.21.11**, Fabric, Mojang mappings, Java 21 bytecode, LWJGL 3.3.3 (vanilla's version) + vulkan/vma/shaderc (chosen by the user).
- Full replacement: we own the Vulkan device. Vanilla GL only runs as a fallback.
- Clean room: no Sodium/Iris source read, copied or translated.
- Build: `JAVA_HOME` must be JDK 21+ (dev box: `C:\Program Files\Java\jdk-25.0.3`), then `./gradlew build`.
- Validation: on only when `-Dvesuvian.validation=true` (set by the `runClient` run config).
- Workflow: ONE launch test (section 0), then write A-H compiling after each, then the testing phase. No launches in between.

## Key facts about 1.21.11
- All GL lives in `com.mojang.blaze3d.opengl`. Everything else uses `GpuDevice` / `CommandEncoder` / `RenderPass` / `GpuBuffer` / `GpuTexture`, created in `RenderSystem.initRenderer`. Section F = implement those for Vulkan.
- Window is created with GL hints in `Window.<init>`; swap is `RenderSystem.flipFrame`; vsync is `Window.updateVsync`.

## Coordinate conventions (backend)
- Keep GL memory layout: framebuffer row 0 is the BOTTOM. No negative viewport. Textures, `gl_FragCoord` and scissor then match vanilla unmodified.
- Winding is inverted by that, so `frontFace = CLOCKWISE`.
- Depth: GL clip z is -1..1, so vertex shaders get `gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5` appended.
- Present is a vertically flipped blit to the swapchain image.

## Packages
| Package | Classes | Section |
|---|---|---|
| `dev.vesuvian` | `Vesuvian`, `VulkanBootstrap` (init, GL fallback, shutdown) | 0, H |
| `dev.vesuvian.vk` | `VkContext`, `Gfx`, `Swapchain`, `PipelineCacheFile`, `Shaders`, `VkDebug`, `VkCheck` | A |
| `dev.vesuvian.memory` | `Vma`, `ArenaAllocator`, `ChunkArena`, `StagingRing`, `TransferUploader` | B |
| `dev.vesuvian.terrain.mesh` | `SectionMesher`, `QuadSink`, `TerrainVertex`, `TranslucentSort`, `MeshWorkers`, `MeshResult` | C |
| `dev.vesuvian.terrain` | `TerrainRenderer`, `SectionTable`, `GpuSectionMesh`, `HiZPyramid`, `BindlessTable` | C, D |
| `dev.vesuvian.entity` | `InstanceBatcher` | E |
| `dev.vesuvian.backend` | `VkGpuDevice`, `VkEncoder`, `VkPass`, `VkPipelineObject`, `GlslTranslator`, `VkTexture(View)`, `VkSampler`, `VkGpuBuffer` | F |
| `dev.vesuvian.shaderpack` | `SpirvCache` (shared with F) | G |
| `dev.vesuvian.config` | `VesuvianConfig`, `ConfigScreen`, `DebugOverlay` | H |
| `src/main/shaders` | `terrain.vert/frag`, `cull.comp`, `hiz.comp`, `terrain_common.glsl` | D |

## Progress
- [T] 0, A, B, C, D, E, F run in game, 0 validation errors (smoke and shots modes, RX 6600 only).
- D extras [T]: front-to-back order, static-frame culling reuse, Hi-Z entity culling (`OcclusionReadback`), gated CPU section loops.
- E [T]: GPU skeletons (`InstanceBatcher`, `ModelPartMixin`), including armor glint.
- F extras [T]: deferred clears as load ops, pass merging, present thread (`Presenter`), 3 frames in flight.
- [T] G shader packs (OptiFine/Iris format), written from the public OptiFine shaders.txt/shaders.properties docs; Iris code not read.
  - `shaderpack/`: `PackFiles` (zip/folder), `PackOptions` (#define/const options, `<pack>.txt` settings), `Props` (properties preprocessor),
    `Expr` (custom uniform expressions), `PackGlsl` + `ProgramGlsl` (translation to Vulkan GLSL 460), `PackUniforms`, `IdMaps`, `PackCheck` (offline compile).
  - `backend/PackRenderer` (targets, ping-pong, deferred/composite/final, shadow maps, horizon), `backend/PackPipeline`.
  - Translation: includes inlined, options applied, comment directives (DRAWBUFFERS/RENDERTARGETS/const formats) turned into `vsv_dir_*` marker
    tokens (shaderc drops unknown pragmas), shaderc preprocess, token rewrite: compat built-ins -> globals filled by a generated `main`,
    loose uniforms -> one std140 block with explicit offsets shared by both stages, varyings get matched locations, gl_FragData -> outputs.
  - Wrappers: VANILLA (vanilla vertex formats), VANILLA_SHADOW, TERRAIN (vertex pulling; normals/tangents/mid-UV from the quad), COMPOSITE.
  - Terrain vertices carry pack data in spare bits: quad vertex 0 word 4 high = block id, vertex 1 = block-local position + emission.
  - Lightmap is also exposed as gl_MultiTexCoord1 (OptiFine-era packs read it there).
  - Hand: depth not cleared; hand z scaled by MC_HAND_DEPTH (0.125) in HAND phase.
  - Shadow pass: cull mode 3 in `cull.comp` (frustum only), opaque -> entities (re-submitted with shadow matrices) -> copy to shadowtex1 -> translucent.
  - Not supported (reported unsupported so packs fall back): compute programs, custom images, SSBOs, geometry shaders, DH/Voxy programs.
  - All 408 programs of BSL 10.1.8, Complementary Reimagined/Unbound 5.9.3, Sildur's Vibrant 2.02 Extreme, Bliss 2.1.2 compile (`./gradlew packCheck`).
  - Debug: `-Dvesuvian.packView=N` shows colortexN (100+N: depthtexN), `-Dvesuvian.packDebug=true` logs draws per program, `-Dvesuvian.packNoPasses`, `-Dvesuvian.packNoShadow`.
  - Known differences vs Iris: Sildur's far water with no seabed behind renders black; Bliss slightly brighter exposure; Complementary leaves crisper (TAA);
    entity ids/blockEntityId per draw are 0; no pack options GUI screens (flat list only); nether/end not compared yet.
- [x] H: config, overlay, always-on FPS counter; config screen, GL fallback and resize/fullscreen with the present thread UNTESTED.
- Not written: mesh shader path, async compute, multithreaded recording, particle/item instancing, "animate only visible textures".
- Parity: matches vanilla within run-to-run noise except leaf AO (Fabric Indigo in the reference) and isolated texel-edge pixels
  with filtering off (spawn shot 0.36% of pixels differ by more than 16). Probably UV quantization; unconfirmed.

## Performance
See BENCHMARK.md. Mobs +90% over Sodium, terrain scenes tied, 1% lows 11-12% behind when standing/rotating.
Pacing is now set by the present thread (~0.6 ms per present); cutting CPU or GPU work barely shows in terrain scenes.
Batch 3 [T, 0 validation errors]: `HudCache` (F3 only), `SpriteAnimation`, `EntityCache` (distant mob state + pose reuse), 6-deep
vanilla ring buffers. Not compared against vanilla.

## GPU vendors
- Only an RX 6600 has ever run this. Core Vulkan 1.3 plus optional push descriptors / memory budget.
- `-Dvesuvian.simulate=minimal` (one queue, no optional extensions, like many Intel drivers) passes with 0 validation errors.
- No NVIDIA or Intel driver has been tested; no vendor-specific tuning exists. GPUs without Vulkan 1.3 fall back to OpenGL (untested).

## Frame flow
`prepareChunkRenders` -> `TerrainRenderer.beginFrame` (uploads, order list, frame data). `renderGroup(OPAQUE)` -> cull mode 0 -> draw -> Hi-Z -> cull mode 1 -> draw -> cull mode 2 (ordered). `TRANSLUCENT`/`TRIPWIRE` -> one indirect draw each. Vanilla passes go through `VkEncoder`, which keeps one rendering scope open across passes on the same attachments. `flipFrame` -> `VkEncoder.swap` -> `Gfx.endFrame`.

## Known risks to check first
- Transient ring slices (immediate geometry, frame data) are tagged with the submission current at allocation. A mid-frame `flush` followed by a ring wrap in the same frame could reuse them early; needs tagging by frame.
- Vanilla's `SectionBufferBuilderPool` still allocates memory we never use.
- Cube mesh ids are never reclaimed on resource reload.
- `GlslTranslator` is regex based; resource-pack shaders with unusual formatting may fail (they log and draw nothing).
- Wireframe debug mode is ignored for terrain. Vanilla `core/terrain` overrides in resource packs are ignored.

## Environment notes
- LWJGL 3.3.3 logs "Unsupported JNI version" on Java 25; works, but test on Java 21 before release.
- Force vanilla GL for comparisons: `-Dvesuvian.disable=true` (e.g. `./gradlew runClient -PvesuvianArgs=-Dvesuvian.disable=true`).
- Write scripts and code with the file tools; large shell heredocs get mangled or rejected on this machine.
