/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.renderer.vulkan.VulkanDrv;
import com.jme3.renderer.vulkan.VulkanNativeCompute;
import com.jme3.system.JmeSystem;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.ui.Picture;
import com.jme3.util.BufferUtils;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.util.shaderc.Shaderc.*;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Offscreen Draw, native compute and Draw regression. Run main with desktop
 * Vulkan, RGBA8 storage image support and the bundled LWJGL shaderc runtime.
 * No interactive controls. The default dispatch inverts a changing image.
 * Use --bypass for two ordinary draws without a native call. Both modes check
 * every pixel and require reuse of both complete Draw records after warmup.
 * Set jme.vulkan.recordingThreads to 0 or 2 to compare recording paths.
 * All recording and retirement requests run on the device owner thread.
 *
 * <pre>{@code
 * // 第一步：在引擎根目录运行离屏验证，检查 VULKAN_NATIVE_COMPUTE_OK。
 * gradlew :jme3-examples:rgiVulkanNativeComputeSmoke
 * // 第二步：常规渲染写入 input。回调只在借用的命令缓冲中录制反色计算。
 * VulkanNativeCompute.dispatch(renderer, new Texture2D[]{input}, new Texture2D[]{output},
 *         (commands, reads, writes) -> kernel.record(commands, reads[0], writes[0]));
 * // 第三步：普通材质采样 output。停用时改回 input，等 GPU 完成后回收原生对象。
 * VulkanNativeCompute.retire(renderer, kernel::destroy);
 * }</pre>
 */
public final class TestVulkanNativeCompute {
    private static final int SIZE = 32;
    private static final int FRAMES = 12;

    public static void main(String[] args) throws Exception {
        boolean bypass = Arrays.asList(args).contains("--bypass");
        System.setProperty("jme.vulkan.retainedGeometry", "true");
        System.setProperty("jme.vulkan.preparedDrawDiagnostics", "true");
        Kernel kernel = bypass ? null : new Kernel();
        VulkanDrv device = new VulkanDrv();
        long hits;
        try {
            Renderer renderer = device.RGICreateRenderer();
            renderer.initialize();
            try {
                hits = verify(renderer, kernel);
            } finally {
                if (kernel != null && kernel.pipeline != 0 && !kernel.retiring) {
                    VulkanNativeCompute.retire(renderer, kernel::destroy);
                }
            }
        } finally {
            device.RGICloseResourceCommands();
        }
        if (!bypass && !kernel.destroyed) {
            throw new AssertionError("Native resources were not retired");
        }
        System.out.println("VULKAN_NATIVE_COMPUTE_OK frames=" + FRAMES + " bypass=" + bypass
                + " retainedHits=" + hits + " pixels=" + FRAMES * SIZE * SIZE);
    }

    private static long verify(Renderer renderer, Kernel kernel) throws ReflectiveOperationException {
        AssetManager assets = JmeSystem.newAssetManager(JmeSystem.getPlatformAssetConfigURL());
        RenderManager manager = new RenderManager(renderer);
        Camera camera = new Camera(SIZE, SIZE);
        Texture2D input = texture();
        Texture2D output = kernel == null ? input : texture();
        FrameBuffer source = new FrameBuffer(SIZE, SIZE, 1);
        source.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(input));
        FrameBuffer destination = new FrameBuffer(SIZE, SIZE, 1);
        destination.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        Picture patch = picture(assets, SIZE / 2);
        patch.getMaterial().setColor("Color", ColorRGBA.Green);
        Picture screen = picture(assets, SIZE);
        screen.getMaterial().setTexture("ColorMap", output);
        ByteBuffer pixels = BufferUtils.createByteBuffer(SIZE * SIZE * 4);
        Object adapter = ((RGIRenderer) renderer).getRGI();
        // As in TestRGIRetainedGeometry, diagnostic counters stay private in production.
        Field hits = adapter.getClass().getDeclaredField("retainedGeometryHits");
        hits.setAccessible(true);
        for (int frame = 0; frame < FRAMES; frame++) {
            long before = hits.getLong(adapter);
            renderer.setFrameBuffer(source);
            manager.setCamera(camera, true);
            renderer.setBackgroundColor(frame % 2 == 0 ? ColorRGBA.Red : ColorRGBA.Blue);
            renderer.clearBuffers(true, false, false);
            manager.renderGeometry(patch);
            if (kernel != null) {
                VulkanNativeCompute.dispatch(renderer, new Texture2D[]{input}, new Texture2D[]{output},
                        (commands, reads, writes) -> kernel.record(commands, reads[0], writes[0]));
                if (frame == FRAMES - 1) {
                    VulkanNativeCompute.retire(renderer, kernel::destroy);
                    kernel.retiring = true;
                    if (kernel.destroyed) {
                        throw new AssertionError("Pipeline released before submission");
                    }
                }
            }
            renderer.setFrameBuffer(destination);
            manager.setCamera(camera, true);
            renderer.setBackgroundColor(ColorRGBA.Black);
            renderer.clearBuffers(true, false, false);
            manager.renderGeometry(screen);
            // Readback also completes the previous use before the next descriptor update.
            pixels.clear();
            renderer.readFrameBufferWithFormat(destination, pixels, Image.Format.RGBA8);
            renderer.postFrame();
            checkPixels(pixels, frame, kernel != null);
            if (frame > 0 && hits.getLong(adapter) - before != 2) {
                throw new AssertionError("Lost retained Draw at frame " + frame);
            }
        }
        return hits.getLong(adapter);
    }

    private static Texture2D texture() {
        Texture2D result = new Texture2D(SIZE, SIZE, Image.Format.RGBA8);
        result.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        result.setMagFilter(Texture.MagFilter.Nearest);
        return result;
    }

    private static Picture picture(AssetManager assets, int side) {
        Picture quad = new Picture("Quad " + side);
        quad.setWidth(side);
        quad.setHeight(side);
        quad.setPosition((SIZE - side) / 2, (SIZE - side) / 2);
        Material material = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
        material.getAdditionalRenderState().setDepthTest(false);
        material.getAdditionalRenderState().setDepthWrite(false);
        quad.setMaterial(material);
        quad.updateGeometricState();
        return quad;
    }

    private static void checkPixels(ByteBuffer pixels, int frame, boolean invert) {
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                boolean patch = x >= SIZE / 4 && x < SIZE * 3 / 4 && y >= SIZE / 4 && y < SIZE * 3 / 4;
                int color = patch ? 1 : (frame % 2 == 0 ? 0 : 2);
                for (int c = 0; c < 4; c++) {
                    int expected = (c == 3 || (c == color) != invert) ? 255 : 0;
                    int actual = pixels.get((y * SIZE + x) * 4 + c) & 255;
                    if (actual != expected) {
                        throw new AssertionError("Frame " + frame + " at " + x + "," + y
                                + " channel " + c + " expected " + expected + " got " + actual);
                    }
                }
            }
        }
    }

    /** Minimal stand-in for a native library owning its own pipeline and descriptor set. */
    private static final class Kernel {
        private final String source;
        private VkDevice device;
        private long layout;
        private long setLayout;
        private long pool;
        private long set;
        private long pipeline;
        private boolean retiring;
        private boolean destroyed;

        Kernel() throws IOException {
            try (InputStream stream = Kernel.class.getResourceAsStream("/Shaders/NativeCompute/Invert.comp")) {
                if (stream == null) {
                    throw new IOException("Missing Invert.comp on the Vulkan example classpath");
                }
                source = new String(stream.readAllBytes(), StandardCharsets.US_ASCII);
            }
        }

        void record(VkCommandBuffer commands, VulkanNativeCompute.Image input, VulkanNativeCompute.Image output) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                if (device == null) {
                    device = commands.getDevice();
                    try {
                        create(stack);
                    } catch (RuntimeException | Error failure) {
                        destroy();
                        throw failure;
                    }
                }
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(2, stack);
                for (int i = 0; i < 2; i++) {
                    VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack);
                    info.imageView(i == 0 ? input.view : output.view)
                            .imageLayout(i == 0 ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_GENERAL);
                    writes.get(i).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1)
                            .descriptorType(type(i)).pImageInfo(info);
                }
                vkUpdateDescriptorSets(device, writes, null);
                vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
                vkCmdBindDescriptorSets(commands, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, stack.longs(set), null);
                vkCmdDispatch(commands, SIZE / 8, SIZE / 8, 1);
            }
        }

        private static int type(int binding) {
            return binding == 0 ? VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE : VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
        }

        private void create(MemoryStack stack) {
            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(2, stack);
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(2, stack);
            for (int i = 0; i < 2; i++) {
                bindings.get(i).binding(i).descriptorType(type(i)).descriptorCount(1)
                        .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
                sizes.get(i).type(type(i)).descriptorCount(1);
            }
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType$Default().pBindings(bindings), null, handle));
            setLayout = handle.get(0);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                    .maxSets(1).pPoolSizes(sizes), null, handle));
            pool = handle.get(0);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                    .descriptorPool(pool).pSetLayouts(stack.longs(setLayout)), handle));
            set = handle.get(0);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                    .pSetLayouts(stack.longs(setLayout)), null, handle));
            layout = handle.get(0);
            long module = compile(stack);
            try {
                VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack);
                info.sType$Default().layout(layout);
                info.stage().sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main"));
                check(vkCreateComputePipelines(device, VK_NULL_HANDLE, info, null, handle));
                pipeline = handle.get(0);
            } finally {
                vkDestroyShaderModule(device, module, null);
            }
        }

        private long compile(MemoryStack stack) {
            long compiler = shaderc_compiler_initialize();
            if (compiler == 0) {
                throw new IllegalStateException("Could not create shaderc compiler");
            }
            long result = 0;
            try {
                result = shaderc_compile_into_spv(compiler, source, shaderc_compute_shader, "Invert.comp", "main", 0);
                if (result == 0 || shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
                    throw new IllegalStateException(result == 0 ? "Compilation failed"
                            : shaderc_result_get_error_message(result));
                }
                LongBuffer module = stack.mallocLong(1);
                check(vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack)
                        .sType$Default().pCode(shaderc_result_get_bytes(result)), null, module));
                return module.get(0);
            } finally {
                if (result != 0) {
                    shaderc_result_release(result);
                }
                shaderc_compiler_release(compiler);
            }
        }

        private static void check(int status) {
            if (status != VK_SUCCESS) {
                throw new IllegalStateException("Vulkan status " + status);
            }
        }

        void destroy() {
            vkDestroyPipeline(device, pipeline, null);
            vkDestroyPipelineLayout(device, layout, null);
            vkDestroyDescriptorPool(device, pool, null);
            vkDestroyDescriptorSetLayout(device, setLayout, null);
            destroyed = true;
        }
    }
}
