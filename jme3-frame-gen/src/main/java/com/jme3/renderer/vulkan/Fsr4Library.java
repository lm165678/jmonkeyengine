/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.io.IOException;
import java.nio.file.Path;
import org.lwjgl.system.Platform;
import org.lwjgl.system.SharedLibrary;

/** Process-lifetime AMD loader and matching provider. Neither handle is owned by a view. */
final class Fsr4Library {
    private static final String ROOT = "/Common/FidelityFX/FSR4/windows-x86_64/";
    private static final String LOADER = "amd_fidelityfx_loader_vk.dll";
    private static final String UPSCALER = "amd_fidelityfx_upscaler_vk.dll";
    private static final String LOADER_HASH = "38a56a01fb3565c0757d9f5c1e4e69de4b65e5f2e5769b323b200dc1f142bab9";
    private static final String UPSCALER_HASH = "4a7e895af6e0b615d40a84d59eb8c2b1054ad91cdd0c739567940270d51bdab7";
    private static SharedLibrary loader;
    private static SharedLibrary upscaler;

    private Fsr4Library() {
    }

    static synchronized SharedLibrary load() {
        if (Platform.get() != Platform.WINDOWS || Platform.getArchitecture() != Platform.Architecture.X64) {
            throw new UnsupportedOperationException("AMD Vulkan FSR4 requires Windows x86-64");
        }
        if (loader != null) {
            return loader;
        }
        try {
            // Windows can retain DLL mappings past exit hooks. Reuse one private cache per binary pair.
            Path directory = FidelityFxLibrary.cache("fsr4",
                    LOADER_HASH.substring(0, 16) + "-" + UPSCALER_HASH.substring(0, 16));
            try (FidelityFxLibrary provider = FidelityFxLibrary.open(directory, ROOT, UPSCALER, UPSCALER_HASH);
                    FidelityFxLibrary entry = FidelityFxLibrary.open(directory, ROOT, LOADER, LOADER_HASH)) {
                if (upscaler == null) {
                    upscaler = provider.load();
                }
                loader = entry.load();
                return loader;
            }
        } catch (IOException | RuntimeException | LinkageError problem) {
            throw new UnsupportedOperationException("Cannot load bundled AMD Vulkan FSR4 libraries", problem);
        }
    }
}
