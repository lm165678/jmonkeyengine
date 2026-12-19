AMD FidelityFX FSR2 algorithm sources, MIT license retained in each source file.
Official source: https://github.com/GPUOpen-Effects/FidelityFX-FSR2
Official tree: 1680d1edd5c034f88ebbbb793d8b88f8842cf804
OpenGL reference: https://github.com/JuanDiegoMontoya/FidelityFX-FSR2-OpenGL
OpenGL reference tree: f188a0d839665cf110957c1510dfeba4e746aa98
JME modifies callbacks_glsl, depth_clip and accumulate (see below).
Fsr2Pipeline adapts the sources at runtime:
- FP32 GLSL430; removes Vulkan descriptor sets and separate sampler syntax.
- Assigns OpenGL sampler/image/UBO slots once per linked program.
- Uses signed floating-point prepared color (also corrected by the GL reference)
  and R32F dilated depth consistent with the upstream CPU resource contract.
- Renames wrappers shadowing GLSL bitfield built-ins on NVIDIA's source compiler.
- Ignores generated force16 includes only in this FP32 configuration.
JME folds invalid velocity handling into motion loads and depth clip. The last
std140 padding word selects the custom mask path. Without masks the shader skips
the 3x3 mask gather. Accumulation retains more samples at stationary silhouettes.
Custom masks remain application-owned. The old prepare_reactive adapter is unused.
maximum_bias.bin is little-endian signed short round(table[i]/2*32767), matching
upstream CPU upload. Its original MIT-licensed table is retained alongside it.
