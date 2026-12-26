/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.nio.file.Path;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.Callback;
import org.lwjgl.system.CallbackI;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.system.SharedLibrary;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkInstance;
import static org.lwjgl.system.APIUtil.*;
import static org.lwjgl.system.MemoryUtil.*;
import static org.lwjgl.system.libffi.LibFFI.ffi_type_pointer;
import static org.lwjgl.vulkan.VK10.nvkGetDeviceProcAddr;
import static org.lwjgl.vulkan.VK10.vkGetInstanceProcAddr;

/** FidelityFX SDK 1.1.4. Its single Vulkan library has a different ABI from the 2.4 loader. */
final class Fsr3FrameLibrary {
    enum Bundle {
        WINDOWS_X64(Platform.WINDOWS, Platform.Architecture.X64, "windows-x86_64", "amd_fidelityfx_vk.dll",
                "a1624cc4238fef046f30c4d80ce3f47be63fc5f5373f49e3ee9edb9960f54c78"),
        LINUX_X64(Platform.LINUX, Platform.Architecture.X64, "linux-x86_64", "libjme_fsr3_vk.so",
                "33f7668e609af925c7e0d74377c39b395ef191614904d8d3da5d75811edfc560"),
        LINUX_ARM64(Platform.LINUX, Platform.Architecture.ARM64, "linux-arm64", "libjme_fsr3_vk.so",
                "f4c591dbe34e241c4afe2366f6ffec5afca546c39a83ba020bc4619da0dc0220"),
        MAC_X64(Platform.MACOSX, Platform.Architecture.X64, "macos-x86_64", "libjme_fsr3_vk.dylib",
                "44ec289a7b1585c7d04bd2756aaa9d3d8b9959ea5a7716e524443c6649e1533c"),
        MAC_ARM64(Platform.MACOSX, Platform.Architecture.ARM64, "macos-arm64", "libjme_fsr3_vk.dylib",
                "767d9f55e74df92b2c332a256572cbb75d85bc1da854ed2107130863771aceff");

        final Platform platform;
        final Platform.Architecture architecture;
        final String root;
        final String name;
        final String hash;

        Bundle(Platform platform, Platform.Architecture architecture, String folder, String name, String hash) {
            this.platform = platform;
            this.architecture = architecture;
            this.root = "/Common/FidelityFX/FSR3FrameGeneration/" + folder + "/";
            this.name = name;
            this.hash = hash;
        }

        static Bundle select(Platform platform, Platform.Architecture architecture) {
            for (Bundle bundle : values()) {
                if (bundle.platform == platform && bundle.architecture == architecture) {
                    return bundle;
                }
            }
            throw new UnsupportedOperationException("No FSR3 frame generation library for "
                    + platform + " " + architecture);
        }
    }

    private static Fsr3FrameLibrary instance;

    // Keep the library mapped as long as any native function may be called.
    private final SharedLibrary library;
    final long create;
    final long destroy;
    final long query;
    final long configure;
    final long dispatch;

    private Fsr3FrameLibrary(SharedLibrary library) {
        this.library = library;
        create = function("ffxCreateContext");
        destroy = function("ffxDestroyContext");
        query = function("ffxQuery");
        configure = function("ffxConfigure");
        dispatch = function("ffxDispatch");
    }

    private long function(String name) {
        long address = library.getFunctionAddress(name);
        if (address == NULL) {
            throw new UnsupportedOperationException("Missing FidelityFX function " + name);
        }
        return address;
    }

    static synchronized Fsr3FrameLibrary load(VkDevice device) {
        if (instance == null) {
            Bundle bundle = Bundle.select(Platform.get(), Platform.getArchitecture());
            try {
                Path cache = FidelityFxLibrary.cache("fsr3-fg", bundle.hash.substring(0, 16));
                try (FidelityFxLibrary entry = FidelityFxLibrary.open(cache, bundle.root, bundle.name, bundle.hash)) {
                    instance = new Fsr3FrameLibrary(entry.load());
                }
            } catch (IOException | RuntimeException | LinkageError problem) {
                throw new UnsupportedOperationException("Cannot load FSR3 Frame Generation for " + bundle, problem);
            }
        }
        if (Platform.get() != Platform.WINDOWS) {
            instance.bindLoader(device.getPhysicalDevice().getInstance());
        }
        return instance;
    }

    // The portable backend uses the host's loader, including its active Vulkan layers.
    // Keep this table in the order specified by manual.cpp. Never replace a live table.
    private void bindLoader(VkInstance owner) {
        String[] names = {
            "vkEnumerateDeviceExtensionProperties", "vkGetPhysicalDeviceMemoryProperties",
            "vkGetPhysicalDeviceProperties", "vkGetPhysicalDeviceProperties2",
            "vkGetPhysicalDeviceFeatures2", "vkGetPhysicalDeviceFeatures",
            "vkCreateBuffer", "vkGetDeviceProcAddr"
        };
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer addresses = stack.mallocPointer(names.length);
            for (int i = 0; i < names.length; i++) {
                long address = vkGetInstanceProcAddr(owner, names[i]);
                if (address == NULL) {
                    throw new UnsupportedOperationException("Missing Vulkan function " + names[i]);
                }
                addresses.put(i, address);
            }
            int status = JNI.invokePI(memAddress(addresses), function("jmeFsr3SetVulkan"));
            if (status != 0) {
                throw new UnsupportedOperationException("Cannot bind FSR3 to this Vulkan loader, status " + status);
            }
        }
    }

    /**
     * PFN_vkGetDeviceProcAddr for this SDK instance only. The older backend calls the
     * KHR entry unconditionally. Vulkan 1.1 promoted it to core, and a device created
     * without the extension can legally return NULL for the KHR name.
     */
    @FunctionalInterface
    interface DeviceProc extends CallbackI {
        Callback.Descriptor SIGNATURE = new Callback.Descriptor(DeviceProc.class, MethodHandles.lookup(),
                apiCreateCIF(apiStdcall(), ffi_type_pointer, ffi_type_pointer, ffi_type_pointer));

        long invoke(long device, long name);

        @Override
        default Callback.Descriptor getDescriptor() {
            return SIGNATURE;
        }

        @Override
        default void callback(long result, long args) {
            long device = memGetAddress(memGetAddress(args));
            long name = memGetAddress(memGetAddress(args + POINTER_SIZE));
            apiClosureRetP(result, invoke(device, name));
        }
    }

    static long createResolver(VkDevice owner) {
        long requirements = owner.getCapabilities().vkGetBufferMemoryRequirements2;
        boolean debug = owner.getCapabilitiesInstance().VK_EXT_debug_utils;
        DeviceProc resolver = (device, name) -> {
            if (device != owner.address() || name == NULL) {
                return NULL;
            }
            String function = memUTF8(name);
            if ("vkGetBufferMemoryRequirements2KHR".equals(function)) {
                return requirements;
            }
            if (!debug && function.contains("DebugUtils")) {
                return NULL;
            }
            return nvkGetDeviceProcAddr(owner, name);
        };
        return resolver.address();
    }
}
