# Third-party notices

The Vesuvian jar bundles these libraries. Their full license texts are in [`licenses/`](licenses)
and inside the jar under `META-INF/licenses/`.

| Library | Used for | License |
|---|---|---|
| [LWJGL 3](https://www.lwjgl.org/) `lwjgl-vulkan`, `lwjgl-vma`, `lwjgl-shaderc` 3.3.3 | Java bindings for Vulkan, VMA and shaderc | BSD 3-Clause ([LWJGL.txt](licenses/LWJGL.txt)) |
| [Vulkan Memory Allocator](https://github.com/GPUOpen-LibrariesAndSDKs/VulkanMemoryAllocator) (native, via LWJGL) | GPU memory allocation | MIT ([VulkanMemoryAllocator.txt](licenses/VulkanMemoryAllocator.txt)) |
| [shaderc](https://github.com/google/shaderc) (native, via LWJGL) | Compiling shader-pack GLSL to SPIR-V at runtime | Apache 2.0 ([shaderc.txt](licenses/shaderc.txt)) |
| [glslang](https://github.com/KhronosGroup/glslang) (inside shaderc) | GLSL front end | BSD 3-Clause and others ([glslang.txt](licenses/glslang.txt)) |
| [SPIRV-Tools](https://github.com/KhronosGroup/SPIRV-Tools) (inside shaderc) | SPIR-V optimiser | Apache 2.0 (same text as [shaderc.txt](licenses/shaderc.txt)) |
| [SPIRV-Headers](https://github.com/KhronosGroup/SPIRV-Headers) (inside shaderc) | SPIR-V definitions | MIT-style Khronos license ([SPIRV-Headers.txt](licenses/SPIRV-Headers.txt)) |

Minecraft, Fabric Loader and Fabric API are not bundled; players install them separately.
Shader packs are not bundled; they belong to their authors.
