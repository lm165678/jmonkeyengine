# RGI low-level shader fixtures

These shaders validate the explicit resource contract, not the application
Material/J3MD path. They are project sources under the repository license.

`TestRGIResources` loads the same `Resource.vert` and `Resource.frag` source
bodies for both backends. `RGIGlslSource` supplies the language version,
sampler layout, instance index and clip-depth adaptation. Vulkan compiles the
result to SPIR-V 1.0 using the optional backend's bundled shaderc dependency.
OpenGL uses its normal GLSL compiler. No separately authored Vulkan source or
developer-installed compiler is needed.

The shader uses one combined image sampler at set 0 / binding 0 and attribute
locations 0 / 1 for position / texture coordinates. Both offscreen variants
return bytes ordered by increasing clip-space Y; swapchain orientation is
outside this contract. See `jme3-vulkan/README.md` for commands and native results.

The retained `.spv` files are historical explicit-binary fixtures from the
previous version of this diagnostic. They are not loaded by the current
example and are not generated from the current common source bodies. Their
SHA-256 values are:

- `Resource.vert.spv`: `b148d02b4797f9502a5ba1a3da2958259ddc112340370a134577031332b0b87d`
- `Resource.frag.spv`: `54b5fedf92089a08545367794e998cf6cecd01fc85ce9774a809290fc29dd25f`
