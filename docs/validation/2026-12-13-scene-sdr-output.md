# Scene SDR output and startup dialog checks

Windows, RTX 5080, JDK 25. Engine base `a9ad63029` and SDK base
`1173df65a` with local changes. Only engine windows were launched.

## Scene output

SimpleApplication resolves the active world's saved `ShaderSrgbOutput` and
`SrgbOutputDithering` independently. A missing option uses the current
application preference. Filtering and display output remain separate.
The window consumes the decoded options without scanning the scene or its
option map again. The OpenGL final blit uses the current scene update.
Vulkan snapshots the options at the next surface negotiation boundary.

Run the serialized-scene checks on a desktop with an 8-bit SDR output.

```text
gradlew :jme3-examples:sceneSdrOutputSmoke
gradlew :jme3-examples:sceneSdrOutputSmoke -PvulkanDisplay
```

Both commands passed. Linear gray 0.5 produced 188 with shader encoding,
187 and 188 with scene dithering, and 188 after detach. The hardware sRGB
step originally produced 223 on OpenGL. The compiled blit still contained
the global SRGB define after the material's Srgb flag was cleared. The
distinct BLIT_SRGB define restored 188 without changing transfer math.
Vulkan selected its FP16 hardware blit source. Changing only dithering
preserved the Vulkan surface generation. Both window backends passed
TestHdrDisplayOutput --verify-world. TestDefaultShaderOutput,
TestSrgbPresentation --verify and the Vulkan hardware SDR, scRGB and
restart test also passed.

## TestScene6

An isolated probe loaded the original TestGame assets before the engine's
test assets on the classpath. This ordering matters because a different
Sponza model causes linked lightmaps to be rejected. The rejected run was
excluded. The retained runs had no skipped linked lightmaps.

The OpenGL 4.3 probe used a 1314 by 659 viewport, vertical FOV 45, near
0.01, far 500, position (1.1935, 9.1899, 1.3390), and normalized direction
(0.6551, -0.4952, 0.5706). It sampled frame 480 with a fixed 1/60 second
step. The existing SDK engine jars supplied the reference. The new standalone
build kept application dithering off and read both enabled options from J3O.
The comparison read the default window back buffer before swap. RGB differences
count pixels out of 865,926. The maximum is in 8-bit channel levels.

| Path | Old default vs inherited | Maximum | Old manually enabled vs inherited | Preview encoder vs inherited |
| --- | ---: | ---: | ---: | ---: |
| Forward | 467,687 | 1 | 0 | 0 |
| TiledDeferredGPU | 467,684 | 1 | 0 | 0 |

Within each path all three RGBA16F composition captures were byte-identical.
The preview comparison copied this same linear frame into the engine's
SrgbPresentation and compared its encoded RGB with the window. The actual
SDK screenshot and the local capture still differ in brightness. No complete
editor session or identically timed camera history was available. These
results verify the output stage only. They do not establish that the dark
area in the original independent screenshot was caused by dithering.

## Startup dialog

The dialog uses the original layout with the artwork above the form.
The RGI, resolution, refresh, display scale and fullscreen mode fields
share their left edge. The gap to their labels is four logical units.
Only the two action buttons have custom painting.

All 11 tests passed with `gradlew :jme3-awt-dialogs:test`. An isolated
Windows Swing probe compared the controls below the artwork against
the original buttons in zh_CN and en_US, with OpenGL and Vulkan selected
at 100%, 125%, 150% and 200% scaling. Each of the 16 comparisons showed
identical panel dimensions and zero changed pixels outside the buttons.
A second probe exercised popup item selection, version retention across
backend changes, fullscreen transitions, Enter, Escape, both buttons,
window close and reloading preferences. No SDK modules were replaced.

Core selection/serialization tests, AWT dialog tests, LWJGL3 tests and
Vulkan tests ran offline. The LWJGL3 test compilation used a local test-only
Gradle override for pre-existing unchecked ShaderAssetKey warnings in
ProbeParallaxShaderTest. The local run used existing ANGLE and LWJGL natives.
The project's compiler settings were unchanged.
