// The JME CustomPresent integration uses only AMD's manual frame-generation API.
// Keep third-party swapchains and driver override discovery out of this build.
#include "ffx_provider_framegeneration.h"

const ffxProvider* GetffxProvider(ffxStructType_t type, uint64_t id, void*)
{
    const auto& provider = ffxProvider_FrameGeneration::Instance;
    return provider.CanProvide(type) && (!id || id == provider.GetId()) ? &provider : nullptr;
}

const ffxProvider* GetAssociatedProvider(ffxContext* context)
{
    return reinterpret_cast<const InternalContextHeader*>(*context)->provider;
}

uint64_t GetProviderCount(ffxStructType_t type, void* device)
{
    return GetffxProvider(type, 0, device) ? 1 : 0;
}

uint64_t GetProviderVersions(ffxStructType_t type, void* device, uint64_t capacity,
                             uint64_t* ids, const char** names)
{
    const auto* provider = GetffxProvider(type, 0, device);
    if (!provider || !capacity) {
        return 0;
    }
    if (ids) {
        ids[0] = provider->GetId();
    }
    if (names) {
        names[0] = provider->GetVersionName();
    }
    return 1;
}

// LWJGL owns the loader. Transfer the Vulkan entry points that AMD references
// directly. Device-level dispatch continues through the per-context callback.
#include <vulkan/vulkan.h>

namespace {
    std::mutex loaderLock;
    const void* loaderFunctions[8] = {};
}

extern "C" __attribute__((visibility("default")))
int jmeFsr3SetVulkan(const void* const* addresses)
{
    if (!addresses) {
        return 1;
    }
    std::lock_guard<std::mutex> lock(loaderLock);
    for (size_t i = 0; i < _countof(loaderFunctions); ++i) {
        if (!addresses[i]) {
            return 1;
        }
        if (loaderFunctions[i] && loaderFunctions[i] != addresses[i]) {
            return 2;
        }
    }
    if (!loaderFunctions[0]) {
        std::copy_n(addresses, _countof(loaderFunctions), loaderFunctions);
    }
    return 0;
}

// Hide these forwarding definitions to avoid symbol interposition with the loader.
#define VK_FORWARD(type, name, index, args, call) \
    extern "C" __attribute__((visibility("hidden"))) type name args \
    { \
        auto function = reinterpret_cast<PFN_##name>(const_cast<void*>(loaderFunctions[index])); \
        return function call; \
    }

VK_FORWARD(VkResult, vkEnumerateDeviceExtensionProperties, 0,
           (VkPhysicalDevice gpu, const char* layer, uint32_t* count, VkExtensionProperties* props),
           (gpu, layer, count, props))
VK_FORWARD(void, vkGetPhysicalDeviceMemoryProperties, 1,
           (VkPhysicalDevice gpu, VkPhysicalDeviceMemoryProperties* props), (gpu, props))
VK_FORWARD(void, vkGetPhysicalDeviceProperties, 2,
           (VkPhysicalDevice gpu, VkPhysicalDeviceProperties* props), (gpu, props))
VK_FORWARD(void, vkGetPhysicalDeviceProperties2, 3,
           (VkPhysicalDevice gpu, VkPhysicalDeviceProperties2* props), (gpu, props))
VK_FORWARD(void, vkGetPhysicalDeviceFeatures2, 4,
           (VkPhysicalDevice gpu, VkPhysicalDeviceFeatures2* features), (gpu, features))
VK_FORWARD(void, vkGetPhysicalDeviceFeatures, 5,
           (VkPhysicalDevice gpu, VkPhysicalDeviceFeatures* features), (gpu, features))
VK_FORWARD(VkResult, vkCreateBuffer, 6,
           (VkDevice device, const VkBufferCreateInfo* info, const VkAllocationCallbacks* alloc, VkBuffer* buffer),
           (device, info, alloc, buffer))
VK_FORWARD(PFN_vkVoidFunction, vkGetDeviceProcAddr, 7,
           (VkDevice device, const char* name), (device, name))

#include <FidelityFX/host/backends/vk/ffx_vk.h>
#include <ffx_api/vk/ffx_api_vk.h>
#include <ffx_api/ffx_framegeneration.h>

// JME's LWJGL binding uses the same offsets on every supported 64-bit target.
static_assert(sizeof(void*) == 8);
static_assert(sizeof(FfxApiResource) == 48);
static_assert(offsetof(FfxApiResource, state) == 40);
static_assert(sizeof(ffxCreateBackendVKDesc) == 40);
static_assert(sizeof(ffxCreateContextDescFrameGeneration) == 40);
static_assert(sizeof(ffxQueryGetProviderVersion) == 32);
static_assert(sizeof(ffxConfigureDescFrameGeneration) == 144);
static_assert(offsetof(ffxConfigureDescFrameGeneration, HUDLessColor) == 64);
static_assert(offsetof(ffxConfigureDescFrameGeneration, frameID) == 136);
static_assert(sizeof(ffxDispatchDescFrameGenerationPrepareCameraInfo) == 64);
static_assert(sizeof(ffxDispatchDescFrameGenerationPrepare) == 184);
static_assert(offsetof(ffxDispatchDescFrameGenerationPrepare, depth) == 88);
static_assert(offsetof(ffxDispatchDescFrameGenerationPrepare, motionVectors) == 136);
static_assert(sizeof(ffxDispatchDescFrameGeneration) == 312);
static_assert(offsetof(ffxDispatchDescFrameGeneration, outputs) == 72);
static_assert(offsetof(ffxDispatchDescFrameGeneration, frameID) == 304);

// The manual API must use FFX_FRAMEGENERATION_FLAG_NO_SWAPCHAIN_CONTEXT_NOTIFY.
FfxErrorCode ffxSetFrameGenerationConfigToSwapchainVK(const FfxFrameGenerationConfig*)
{
    return FFX_ERROR_INVALID_ARGUMENT;
}
