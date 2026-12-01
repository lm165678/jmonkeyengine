/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.rgi.*;
import com.jme3.material.RenderState;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.VarType;
import com.jme3.texture.Image;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Optional Vulkan 1.0 offscreen driver using the same RGICommandContext contract
 * as OpenGL. The current subset accepts one RGBA8 attachment, triangle lists,
 * one float vertex stream and a combined sampler at set 0/binding 0, without
 * depth/blending/culling. Unsupported descriptions fail explicitly. Common GLSL
 * is compiled at program creation; no compiler work occurs at draw submission.
 * Legacy Material/Renderer/FrameGraph translation and a window swapchain are not
 * implemented here. No Vulkan or shaderc code is loaded by ordinary OpenGL scenes.
 * A platform Vulkan loader and a graphics device are required. macOS additionally
 * needs a Vulkan portability implementation; that platform is not validated here.
 *
 * <pre>{@code
 * // 第一步：在独立渲染线程创建驱动；当前 OpenGL 上下文不受影响。
 * VulkanDrv driver = new VulkanDrv();
 * try {
 *     // 第二步：通过 RGICommands 创建/提交资源；完整示例见 TestRGIResources。
 *     RGIRenderTarget target = driver.RGICreateRenderTargetResource(
 *             new RGIRenderTarget.Descriptor(128, 128));
 *     driver.RGIBeginResourcePass(target, 0, 0, 0, 1);
 *     driver.RGIEndResourcePass();
 *     driver.RGISubmitResourceCommands();
 *     driver.RGIDestroyResource(target);
 * } finally {
 *     // 第三步：同一线程等待使用完成并释放设备；重复关闭是安全的。
 *     driver.RGICloseResourceCommands();
 * }
 * }</pre>
 */
public final class VulkanDrv implements RGIInterface, RGICommandContext {
    private final Thread thread = Thread.currentThread();
    private final Set<Handle> resources = Collections.newSetFromMap(new IdentityHashMap<>());
    private VkInstance instance;
    private VkPhysicalDevice physical;
    private VkDevice device;
    private VkQueue queue;
    private VkCommandBuffer commands;
    private long commandPool;
    private long renderPass;
    private long setLayout;
    private long pipelineLayout;
    private long descriptorPool;
    private boolean recording;
    private boolean closed;
    private Target target;
    private Pipeline pipeline;
    private Buffer vertex;
    private Buffer index;
    private long indexOffset;
    private RGIIndexType indexType;
    private boolean textureBound;
    private String deviceName;
    private Pipeline pendingPipeline;
    private ShaderBindings pendingBindings;
    private VertexInput pendingInput;

    private abstract static class Handle implements RGIResource {
    }
    private static final class Buffer extends Handle implements RGIBuffer {
        long buffer;
        long memory;
        int size;
        RGIBuffer.Descriptor.Usage usage;
    }
    private static class ImageResource extends Handle {
        long image;
        long memory;
        long view;
        int width;
        int height;
        int layout = VK_IMAGE_LAYOUT_UNDEFINED;
    }
    private static final class Sampled extends ImageResource implements RGITexture {
        long sampler;
        long descriptor;
    }
    private static final class Target extends ImageResource implements RGIRenderTarget {
        long framebuffer;
        RGIAccess access = RGIAccess.COLOR_ATTACHMENT;
    }
    private static final class Pipeline extends Handle implements RGIGraphicsPipeline {
        long pipeline;
        ShaderProgram program;
        RGIVertexLayout.Attribute[] layout;
    }
    private static final class ShaderProgram extends Handle implements RGIShaderProgram {
        long vertex;
        long fragment;
    }
    private static final class ShaderBindings extends Handle implements RGIShaderBindings {
        ShaderProgram program;
        Sampled texture;
    }
    private static final class VertexInput extends Handle implements RGIVertexInput {
        RGIVertexInput.Descriptor descriptor;
        RGIVertexInput.Attribute[] attributes;
    }

    @Override
    public RGICommandContext RGIGetCommandContext() {
        checkThread();
        return this;
    }

    @Override
    public RGIShaderProgram RGICreateShaderProgram(RGIShaderProgram.Descriptor descriptor) {
        outsidePass();
        ShaderProgram program = new ShaderProgram();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (RGIShaderProgram.Stage stage : descriptor.RGIStages()) {
                if (!stage.language.startsWith("GLSL")
                        || (stage.type != ShaderType.Vertex && stage.type != ShaderType.Fragment)) {
                    throw new UnsupportedOperationException("This Vulkan pipeline supports GLSL vertex and fragment stages");
                }
                boolean vertexStage = stage.type == ShaderType.Vertex;
                if ((vertexStage ? program.vertex : program.fragment) != 0) {
                    throw new IllegalArgumentException("Duplicate shader stage");
                }
                String source = RGIGlslSource.RGIForVulkan(stage.defines + "\n" + stage.source, vertexStage);
                try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compile(source, vertexStage)) {
                    long module = shader(compiled.code(), stack);
                    if (vertexStage) {
                        program.vertex = module;
                    } else {
                        program.fragment = module;
                    }
                }
            }
            if (program.vertex == 0 || program.fragment == 0) {
                throw new IllegalArgumentException("A vertex and fragment stage are required");
            }
            resources.add(program);
            return program;
        } catch (RuntimeException | Error failure) {
            freeProgram(program);
            throw failure;
        }
    }

    private void freeProgram(ShaderProgram program) {
        if (program.vertex != 0) {
            vkDestroyShaderModule(device, program.vertex, null);
        }
        if (program.fragment != 0) {
            vkDestroyShaderModule(device, program.fragment, null);
        }
    }

    @Override
    public RGIGraphicsPipeline RGICreateGraphicsPipeline(RGIGraphicsPipeline.Descriptor descriptor) {
        outsidePass();
        ShaderProgram program = own(descriptor.program, ShaderProgram.class);
        RenderState state = descriptor.RGIRenderState();
        Image.Format[] formats = descriptor.RGIColorFormats();
        if (descriptor.topology != RGIGraphicsPipeline.Topology.TRIANGLES || descriptor.samples != 1
                || descriptor.depthFormat != null || formats.length != 1 || formats[0] != Image.Format.RGBA8
                || state.isDepthTest() || state.isDepthWrite() || state.isStencilTest()
                || state.isWireframe() || state.isPolyOffset() || !state.isColorWrite()
                || state.getBlendMode() != RenderState.BlendMode.Off
                || state.getFaceCullMode() != RenderState.FaceCullMode.Off) {
            throw new UnsupportedOperationException("Vulkan resource pipeline requires RGBA8 triangles, no depth/blend/culling");
        }
        if (descriptor.vertexLayout == null) {
            throw new IllegalArgumentException("Vulkan pipelines require an explicit vertex layout");
        }
        RGIVertexLayout.Attribute[] layout = descriptor.vertexLayout.RGIAttributes();
        if (layout.length == 0) {
            throw new IllegalArgumentException("Vertex attributes are required");
        }
        int stride = layout[0].stride;
        RGIPipeline.Attribute[] attributes = new RGIPipeline.Attribute[layout.length];
        for (int i = 0; i < layout.length; i++) {
            RGIVertexLayout.Attribute attribute = layout[i];
            if (attribute.binding != 0 || attribute.stride != stride || attribute.instanceSpan != 0
                    || attribute.format != VertexBuffer.Format.Float || attribute.normalized) {
                throw new UnsupportedOperationException("Vulkan resource pipeline supports one float per-vertex stream");
            }
            attributes[i] = new RGIPipeline.Attribute(attribute.location, attribute.components, attribute.offset);
        }
        // Reuse descriptor validation for duplicate locations and out-of-stride attributes.
        new RGIPipeline.Descriptor(null, null, null, null, stride, attributes);
        Pipeline result = createPipeline(program.vertex, program.fragment, stride, attributes);
        result.program = program;
        result.layout = layout;
        return result;
    }

    @Override
    public RGIShaderBindings RGICreateShaderBindings(RGIShaderBindings.Descriptor descriptor) {
        outsidePass();
        ShaderBindings bindings = new ShaderBindings();
        bindings.program = own(descriptor.program, ShaderProgram.class);
        RGIShaderBindings.Value[] values = descriptor.RGIValues();
        if (values.length != 1 || values[0].type != VarType.Texture2D || !(values[0].value instanceof RGITexture)) {
            throw new UnsupportedOperationException("Vulkan resource bindings require one Texture2D at set 0/binding 0");
        }
        bindings.texture = own((RGITexture) values[0].value, Sampled.class);
        resources.add(bindings);
        return bindings;
    }

    @Override
    public RGIVertexInput RGICreateVertexInput(RGIVertexInput.Descriptor descriptor) {
        outsidePass();
        VertexInput input = new VertexInput();
        input.descriptor = descriptor;
        input.attributes = descriptor.RGIAttributes();
        for (RGIVertexInput.Attribute attribute : input.attributes) {
            Buffer buffer = own(attribute.buffer, Buffer.class);
            if (buffer.usage != RGIBuffer.Descriptor.Usage.VERTEX) {
                throw new IllegalArgumentException("Expected a vertex buffer");
            }
        }
        if (descriptor.indices != null) {
            Buffer buffer = own(descriptor.indices, Buffer.class);
            if (buffer.usage != RGIBuffer.Descriptor.Usage.INDEX) {
                throw new UnsupportedOperationException("Vulkan resource indices require UINT16 or UINT32");
            }
        }
        resources.add(input);
        return input;
    }

    @Override
    public void RGISetGraphicsPipeline(RGIGraphicsPipeline pipeline) {
        pass();
        pendingPipeline = own(pipeline, Pipeline.class);
        if (pendingPipeline.program == null) {
            throw new IllegalArgumentException("Use RGICreateGraphicsPipeline for the command context");
        }
    }

    @Override
    public void RGISetShaderBindings(RGIShaderBindings bindings) {
        pass();
        pendingBindings = own(bindings, ShaderBindings.class);
    }

    @Override
    public void RGISetVertexInput(RGIVertexInput input) {
        pass();
        pendingInput = own(input, VertexInput.class);
    }

    private void setupDraw(boolean indexed) {
        pass();
        if (pendingPipeline == null || pendingBindings == null || pendingInput == null) {
            throw new IllegalStateException("Bind pipeline, shader parameters and vertex input before drawing");
        }
        Pipeline pso = own(pendingPipeline, Pipeline.class);
        ShaderBindings bindings = own(pendingBindings, ShaderBindings.class);
        VertexInput input = own(pendingInput, VertexInput.class);
        own(pso.program, ShaderProgram.class);
        if (bindings.program != pso.program || input.attributes.length != pso.layout.length) {
            throw new IllegalStateException("Pipeline, shader bindings and vertex input do not match");
        }
        Buffer stream = null;
        long offset = -1;
        for (RGIVertexLayout.Attribute declaration : pso.layout) {
            RGIVertexInput.Attribute matched = null;
            for (RGIVertexInput.Attribute attribute : input.attributes) {
                if (attribute.semantic == declaration.semantic) {
                    matched = attribute;
                    break;
                }
            }
            if (matched == null || matched.components != declaration.components || matched.format != declaration.format
                    || matched.stride != declaration.stride || matched.instanceSpan != declaration.instanceSpan
                    || matched.normalized != declaration.normalized) {
                throw new IllegalArgumentException("Vertex input does not match the pipeline layout");
            }
            Buffer buffer = own(matched.buffer, Buffer.class);
            long bindingOffset = (long) matched.offset - declaration.offset;
            if (stream != null && (stream != buffer || offset != bindingOffset)) {
                throw new IllegalArgumentException("Vertex attributes must describe one interleaved stream");
            }
            stream = buffer;
            offset = bindingOffset;
        }
        RGIBindPipelineResource(pso);
        RGIBindTextureResource(own(bindings.texture, Sampled.class));
        RGIBindVertexBufferResource(stream, offset);
        if (indexed) {
            RGIBindIndexBufferResource(input.descriptor.indices, input.descriptor.indexOffset, input.descriptor.indexType);
        }
    }

    @Override
    public void RGIDrawPrimitive(int firstVertex, int vertexCount, int instanceCount) {
        if (firstVertex < 0 || vertexCount < 0 || instanceCount < 0) {
            throw new IllegalArgumentException("Invalid vertex draw range");
        }
        setupDraw(false);
        vkCmdDraw(commands, vertexCount, instanceCount, firstVertex, 0);
    }

    @Override
    public void RGIDrawIndexedPrimitive(int firstIndex, int indexCount, int baseVertex,
            int instanceCount, int firstInstance, int maxVertex) {
        setupDraw(true);
        RGIDrawIndexedResource(indexCount, instanceCount, firstIndex, baseVertex, firstInstance);
    }

    @Override
    public void RGIDrawIndexedIndirect(RGIBuffer commands, long byteOffset, int drawCount,
            RGIBuffer countBuffer, long countOffset, RGIBuffer statisticsSource, int[] sourceVertexCounts, int maxVertex) {
        throw new UnsupportedOperationException("Indirect draw is outside the initial Vulkan resource subset");
    }

    @Override
    public void RGIDispatch(int x, int y, int z) {
        throw new UnsupportedOperationException("Compute is outside the initial Vulkan resource subset");
    }

    public VulkanDrv() {
        try {
            createDevice();
            createSharedObjects();
        } catch (RuntimeException | Error failure) {
            RGICloseResourceCommands();
            throw failure;
        }
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with Vulkan result " + result);
        }
    }

    private void createDevice() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkApplicationInfo application = VkApplicationInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_APPLICATION_INFO)
                    .pApplicationName(stack.UTF8("jME RGI"))
                    .apiVersion(VK_API_VERSION_1_0);
            VkInstanceCreateInfo info = VkInstanceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO).pApplicationInfo(application);
            PointerBuffer handle = stack.mallocPointer(1);
            check(vkCreateInstance(info, null, handle), "vkCreateInstance");
            instance = new VkInstance(handle.get(0), info);
            IntBuffer count = stack.mallocInt(1);
            check(vkEnumeratePhysicalDevices(instance, count, null), "vkEnumeratePhysicalDevices");
            PointerBuffer devices = stack.mallocPointer(count.get(0));
            check(vkEnumeratePhysicalDevices(instance, count, devices), "vkEnumeratePhysicalDevices");
            int family = -1;
            for (int i = 0; i < devices.capacity() && family < 0; i++) {
                VkPhysicalDevice candidate = new VkPhysicalDevice(devices.get(i), instance);
                vkGetPhysicalDeviceQueueFamilyProperties(candidate, count, null);
                VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.calloc(count.get(0), stack);
                vkGetPhysicalDeviceQueueFamilyProperties(candidate, count, families);
                for (int j = 0; j < families.capacity(); j++) {
                    if ((families.get(j).queueFlags() & VK_QUEUE_GRAPHICS_BIT) != 0) {
                        physical = candidate;
                        family = j;
                        break;
                    }
                }
            }
            if (physical == null) {
                throw new UnsupportedOperationException("No Vulkan graphics queue is available");
            }
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(physical, properties);
            deviceName = properties.deviceNameString();
            VkDeviceQueueCreateInfo.Buffer queueInfo = VkDeviceQueueCreateInfo.calloc(1, stack);
            queueInfo.get(0).sType(VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO)
                    .queueFamilyIndex(family).pQueuePriorities(stack.floats(1));
            VkDeviceCreateInfo deviceInfo = VkDeviceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO).pQueueCreateInfos(queueInfo);
            check(vkCreateDevice(physical, deviceInfo, null, handle), "vkCreateDevice");
            device = new VkDevice(handle.get(0), physical, deviceInfo);
            vkGetDeviceQueue(device, family, 0, handle);
            queue = new VkQueue(handle.get(0), device);
            VkCommandPoolCreateInfo pool = VkCommandPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                    .queueFamilyIndex(family).flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
            LongBuffer value = stack.mallocLong(1);
            check(vkCreateCommandPool(device, pool, null, value), "vkCreateCommandPool");
            commandPool = value.get(0);
            VkCommandBufferAllocateInfo allocate = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO).commandPool(commandPool)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1);
            check(vkAllocateCommandBuffers(device, allocate, handle), "vkAllocateCommandBuffers");
            commands = new VkCommandBuffer(handle.get(0), device);
        }
    }

    private void createSharedObjects() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer value = stack.mallocLong(1);
            VkAttachmentDescription.Buffer attachment = VkAttachmentDescription.calloc(1, stack);
            attachment.get(0).format(VK_FORMAT_R8G8B8A8_UNORM).samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .finalLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            VkAttachmentReference.Buffer color = VkAttachmentReference.calloc(1, stack);
            color.get(0).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack);
            subpass.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1).pColorAttachments(color);
            VkRenderPassCreateInfo renderInfo = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO).pAttachments(attachment).pSubpasses(subpass);
            VkSubpassDependency.Buffer dependency = VkSubpassDependency.calloc(1, stack);
            dependency.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            renderInfo.pDependencies(dependency);
            check(vkCreateRenderPass(device, renderInfo, null, value), "vkCreateRenderPass");
            renderPass = value.get(0);
            VkDescriptorSetLayoutBinding.Buffer binding = VkDescriptorSetLayoutBinding.calloc(1, stack);
            binding.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            VkDescriptorSetLayoutCreateInfo layout = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO).pBindings(binding);
            check(vkCreateDescriptorSetLayout(device, layout, null, value), "vkCreateDescriptorSetLayout");
            setLayout = value.get(0);
            VkPipelineLayoutCreateInfo pipelineInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO).pSetLayouts(stack.longs(setLayout));
            check(vkCreatePipelineLayout(device, pipelineInfo, null, value), "vkCreatePipelineLayout");
            pipelineLayout = value.get(0);
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(1, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(256);
            VkDescriptorPoolCreateInfo pool = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .flags(VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT).maxSets(256).pPoolSizes(sizes);
            check(vkCreateDescriptorPool(device, pool, null, value), "vkCreateDescriptorPool");
            descriptorPool = value.get(0);
        }
    }

    /** Returns the selected physical device name for diagnostics. */
    public String RGIGetDeviceName() {
        return deviceName;
    }

    @Override
    public boolean RGISupportsResourceCommands() {
        return !closed && device != null;
    }

    private void checkThread() {
        if (Thread.currentThread() != thread || closed) {
            throw new IllegalStateException("VulkanDrv is closed or called from another thread");
        }
    }

    private void outsidePass() {
        checkThread();
        if (target != null) {
            throw new IllegalStateException("End the RGI resource pass first");
        }
    }

    private void pass() {
        checkThread();
        if (target == null) {
            throw new IllegalStateException("Begin an RGI resource pass first");
        }
    }

    private <T extends Handle> T own(RGIResource resource, Class<T> type) {
        checkThread();
        if (!type.isInstance(resource) || !resources.contains(resource)) {
            throw new IllegalArgumentException("Resource is destroyed or belongs to another driver");
        }
        return type.cast(resource);
    }

    private int memoryType(int bits, int properties, MemoryStack stack) {
        VkPhysicalDeviceMemoryProperties memory = VkPhysicalDeviceMemoryProperties.calloc(stack);
        vkGetPhysicalDeviceMemoryProperties(physical, memory);
        for (int i = 0; i < memory.memoryTypeCount(); i++) {
            if ((bits & (1 << i)) != 0 && (memory.memoryTypes(i).propertyFlags() & properties) == properties) {
                return i;
            }
        }
        throw new UnsupportedOperationException("Required Vulkan memory type is unavailable");
    }

    private Buffer allocateBuffer(int size, int usage) {
        Buffer result = new Buffer();
        result.size = size;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer value = stack.mallocLong(1);
            VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO).size(size).usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            check(vkCreateBuffer(device, info, null, value), "vkCreateBuffer");
            result.buffer = value.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device, result.buffer, requirements);
            VkMemoryAllocateInfo allocate = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO).allocationSize(requirements.size())
                    .memoryTypeIndex(memoryType(requirements.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, stack));
            check(vkAllocateMemory(device, allocate, null, value), "vkAllocateMemory");
            result.memory = value.get(0);
            check(vkBindBufferMemory(device, result.buffer, result.memory, 0), "vkBindBufferMemory");
            return result;
        } catch (RuntimeException failure) {
            freeBuffer(result);
            throw failure;
        }
    }

    private void write(Buffer buffer, long offset, ByteBuffer source) {
        if (source == null || !source.isDirect() || offset < 0
                || offset > buffer.size - (long) source.remaining()) {
            throw new IllegalArgumentException("Buffer update exceeds allocation");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer mapped = stack.mallocPointer(1);
            check(vkMapMemory(device, buffer.memory, 0, buffer.size, 0, mapped), "vkMapMemory");
            try {
                MemoryUtil.memByteBuffer(mapped.get(0) + offset, source.remaining()).put(source.duplicate());
            } finally {
                vkUnmapMemory(device, buffer.memory);
            }
        }
    }

    @Override
    public RGIBuffer RGICreateBufferResource(RGIBuffer.Descriptor descriptor, ByteBuffer data) {
        outsidePass();
        if (data != null && (!data.isDirect() || data.remaining() > descriptor.byteSize)) {
            throw new IllegalArgumentException("Initial data exceeds buffer allocation");
        }
        Buffer buffer = allocateBuffer(descriptor.byteSize, descriptor.usage == RGIBuffer.Descriptor.Usage.VERTEX
                ? VK_BUFFER_USAGE_VERTEX_BUFFER_BIT : VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
        try {
            buffer.usage = descriptor.usage;
            if (data != null) {
                write(buffer, 0, data);
            }
            resources.add(buffer);
            return buffer;
        } catch (RuntimeException | Error failure) {
            freeBuffer(buffer);
            throw failure;
        }
    }

    @Override
    public void RGIUpdateBufferResource(RGIBuffer resource, long offset, ByteBuffer data) {
        outsidePass();
        Buffer buffer = own(resource, Buffer.class);
        if (data == null || !data.isDirect() || offset < 0
                || offset > buffer.size - (long) data.remaining()) {
            throw new IllegalArgumentException("Buffer update exceeds allocation or is not direct");
        }
        RGISubmitResourceCommands();
        write(buffer, offset, data);
    }

    private void allocateImage(ImageResource image, int width, int height, int usage) {
        image.width = width;
        image.height = height;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer value = stack.mallocLong(1);
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO).imageType(VK_IMAGE_TYPE_2D)
                    .format(VK_FORMAT_R8G8B8A8_UNORM).mipLevels(1).arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            info.extent().set(width, height, 1);
            check(vkCreateImage(device, info, null, value), "vkCreateImage");
            image.image = value.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device, image.image, requirements);
            VkMemoryAllocateInfo allocate = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO).allocationSize(requirements.size())
                    .memoryTypeIndex(memoryType(requirements.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, stack));
            check(vkAllocateMemory(device, allocate, null, value), "vkAllocateMemory(image)");
            image.memory = value.get(0);
            check(vkBindImageMemory(device, image.image, image.memory, 0), "vkBindImageMemory");
            VkImageViewCreateInfo view = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO).image(image.image)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D).format(VK_FORMAT_R8G8B8A8_UNORM);
            view.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
            check(vkCreateImageView(device, view, null, value), "vkCreateImageView");
            image.view = value.get(0);
        }
    }

    private void record() {
        if (!recording) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                check(vkResetCommandBuffer(commands, 0), "vkResetCommandBuffer");
                VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                        .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
                check(vkBeginCommandBuffer(commands, begin), "vkBeginCommandBuffer");
                recording = true;
            }
        }
    }

    private void transition(ImageResource image, int layout) {
        if (image.layout == layout) {
            return;
        }
        record();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .oldLayout(image.layout).newLayout(layout).image(image.image)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED);
            barrier.get(0).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
            int sourceStage = VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
            int destinationStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
            if (image.layout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL) {
                barrier.get(0).srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
                sourceStage = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
            } else if (image.layout == VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL) {
                barrier.get(0).srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                sourceStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
            } else if (image.layout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
                barrier.get(0).srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
                sourceStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
            }
            if (layout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL) {
                barrier.get(0).dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
                destinationStage = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
            } else if (layout == VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL) {
                barrier.get(0).dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
            } else if (layout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
                barrier.get(0).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
            } else if (layout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
                barrier.get(0).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                destinationStage = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
            }
            vkCmdPipelineBarrier(commands, sourceStage, destinationStage, 0, null, null, barrier);
            image.layout = layout;
        }
    }

    private VkBufferImageCopy.Buffer copyRegion(ImageResource image, MemoryStack stack) {
        VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack);
        copy.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        copy.get(0).imageExtent().set(image.width, image.height, 1);
        return copy;
    }

    @Override
    public RGITexture RGICreateTextureResource(RGITexture.Descriptor descriptor, ByteBuffer data) {
        outsidePass();
        if (data == null || !data.isDirect() || data.remaining() != descriptor.RGIByteSize()) {
            throw new IllegalArgumentException("Texture upload must contain all RGBA8 texels");
        }
        Sampled image = new Sampled();
        Buffer upload = allocateBuffer(data.remaining(), VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            allocateImage(image, descriptor.width, descriptor.height,
                    VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT);
            write(upload, 0, data);
            transition(image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdCopyBufferToImage(commands, upload.buffer, image.image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copyRegion(image, stack));
            transition(image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            RGISubmitResourceCommands();
            LongBuffer value = stack.mallocLong(1);
            VkSamplerCreateInfo sampler = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO).magFilter(VK_FILTER_NEAREST).minFilter(VK_FILTER_NEAREST)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST).addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .maxLod(0);
            check(vkCreateSampler(device, sampler, null, value), "vkCreateSampler");
            image.sampler = value.get(0);
            VkDescriptorSetAllocateInfo allocate = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO).descriptorPool(descriptorPool)
                    .pSetLayouts(stack.longs(setLayout));
            check(vkAllocateDescriptorSets(device, allocate, value), "vkAllocateDescriptorSets");
            image.descriptor = value.get(0);
            VkDescriptorImageInfo.Buffer texture = VkDescriptorImageInfo.calloc(1, stack);
            texture.get(0).sampler(image.sampler).imageView(image.view).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
            write.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(image.descriptor).dstBinding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).pImageInfo(texture);
            vkUpdateDescriptorSets(device, write, null);
            resources.add(image);
            return image;
        } catch (RuntimeException failure) {
            freeImage(image);
            throw failure;
        } finally {
            freeBuffer(upload);
        }
    }

    @Override
    public RGIRenderTarget RGICreateRenderTargetResource(RGIRenderTarget.Descriptor descriptor) {
        outsidePass();
        Target image = new Target();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            allocateImage(image, descriptor.width, descriptor.height,
                    VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
            VkFramebufferCreateInfo framebuffer = VkFramebufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO).renderPass(renderPass)
                    .pAttachments(stack.longs(image.view)).width(image.width).height(image.height).layers(1);
            LongBuffer value = stack.mallocLong(1);
            check(vkCreateFramebuffer(device, framebuffer, null, value), "vkCreateFramebuffer");
            image.framebuffer = value.get(0);
            resources.add(image);
            return image;
        } catch (RuntimeException failure) {
            freeImage(image);
            throw failure;
        }
    }

    private long shader(ByteBuffer code, MemoryStack stack) {
        if (code == null || !code.isDirect() || code.remaining() % 4 != 0
                || (MemoryUtil.memAddress(code) & 3) != 0) {
            throw new IllegalArgumentException("A direct aligned SPIR-V buffer is required");
        }
        VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO).pCode(code.duplicate());
        LongBuffer value = stack.mallocLong(1);
        check(vkCreateShaderModule(device, info, null, value), "vkCreateShaderModule");
        return value.get(0);
    }

    @Override
    public RGIPipeline RGICreatePipelineResource(RGIPipeline.Descriptor descriptor) {
        outsidePass();
        long vs = 0;
        long fs = 0;
        try (MemoryStack stack = MemoryStack.stackPush();
                VulkanShaderCompiler.Compilation vertex = descriptor.vkVertexSource == null ? null
                        : VulkanShaderCompiler.compile(descriptor.vkVertexSource, true);
                VulkanShaderCompiler.Compilation fragment = descriptor.vkFragmentSource == null ? null
                        : VulkanShaderCompiler.compile(descriptor.vkFragmentSource, false)) {
            vs = shader(vertex == null ? descriptor.vkVertex : vertex.code(), stack);
            fs = shader(fragment == null ? descriptor.vkFragment : fragment.code(), stack);
            return createPipeline(vs, fs, descriptor.vertexStride, descriptor.RGIAttributes());
        } finally {
            if (vs != 0) {
                vkDestroyShaderModule(device, vs, null);
            }
            if (fs != 0) {
                vkDestroyShaderModule(device, fs, null);
            }
        }
    }

    private Pipeline createPipeline(long vs, long fs, int vertexStride, RGIPipeline.Attribute[] layoutAttributes) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0).sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_VERTEX_BIT).module(vs).pName(stack.UTF8("main"));
            stages.get(1).sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fs).pName(stack.UTF8("main"));
            VkVertexInputBindingDescription.Buffer binding = VkVertexInputBindingDescription.calloc(1, stack);
            binding.get(0).binding(0).stride(vertexStride).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
            VkVertexInputAttributeDescription.Buffer attributes = VkVertexInputAttributeDescription.calloc(layoutAttributes.length, stack);
            int[] formats = {VK_FORMAT_R32_SFLOAT, VK_FORMAT_R32G32_SFLOAT,
                VK_FORMAT_R32G32B32_SFLOAT, VK_FORMAT_R32G32B32A32_SFLOAT};
            for (int i = 0; i < layoutAttributes.length; i++) {
                RGIPipeline.Attribute attribute = layoutAttributes[i];
                attributes.get(i).location(attribute.location).binding(0)
                        .format(formats[attribute.components - 1]).offset(attribute.byteOffset);
            }
            VkPipelineVertexInputStateCreateInfo vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO)
                    .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attributes);
            VkPipelineInputAssemblyStateCreateInfo assembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO).topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
            VkPipelineViewportStateCreateInfo viewport = VkPipelineViewportStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO).viewportCount(1).scissorCount(1);
            VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                    .polygonMode(VK_POLYGON_MODE_FILL).cullMode(VK_CULL_MODE_NONE)
                    .frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE).lineWidth(1);
            VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO).rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
            VkPipelineColorBlendAttachmentState.Buffer attachment = VkPipelineColorBlendAttachmentState.calloc(1, stack);
            attachment.get(0).colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT
                    | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT);
            VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO).pAttachments(attachment);
            VkPipelineDynamicStateCreateInfo dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                    .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
            VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            info.get(0).sType(VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO).pStages(stages)
                    .pVertexInputState(vertexInput).pInputAssemblyState(assembly).pViewportState(viewport)
                    .pRasterizationState(raster).pMultisampleState(multisample).pColorBlendState(blend)
                    .pDynamicState(dynamic).layout(pipelineLayout).renderPass(renderPass).subpass(0);
            LongBuffer value = stack.mallocLong(1);
            check(vkCreateGraphicsPipelines(device, 0, info, null, value), "vkCreateGraphicsPipelines");
            Pipeline result = new Pipeline();
            result.pipeline = value.get(0);
            resources.add(result);
            return result;
        }
    }

    @Override
    public void RGIBeginResourcePass(RGIRenderTarget resource, float red, float green, float blue, float alpha) {
        outsidePass();
        Target next = own(resource, Target.class);
        if (next.access != RGIAccess.COLOR_ATTACHMENT) {
            throw new IllegalStateException("Transition the target to COLOR_ATTACHMENT first");
        }
        transition(next, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        record();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkClearValue.Buffer clear = VkClearValue.calloc(1, stack);
            clear.get(0).color().float32(0, red).float32(1, green).float32(2, blue).float32(3, alpha);
            VkRenderPassBeginInfo begin = VkRenderPassBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO).renderPass(renderPass)
                    .framebuffer(next.framebuffer).pClearValues(clear);
            begin.renderArea().extent().set(next.width, next.height);
            vkCmdBeginRenderPass(commands, begin, VK_SUBPASS_CONTENTS_INLINE);
            VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
            viewport.get(0).width(next.width).height(next.height).minDepth(0).maxDepth(1);
            vkCmdSetViewport(commands, 0, viewport);
            VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
            scissor.get(0).extent().set(next.width, next.height);
            vkCmdSetScissor(commands, 0, scissor);
        }
        target = next;
        pipeline = null;
        vertex = null;
        index = null;
        textureBound = false;
    }

    @Override
    public void RGIBindPipelineResource(RGIPipeline resource) {
        pass();
        pipeline = own(resource, Pipeline.class);
        vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.pipeline);
    }

    @Override
    public void RGIBindTextureResource(RGITexture resource) {
        pass();
        Sampled image = own(resource, Sampled.class);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindDescriptorSets(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelineLayout,
                    0, stack.longs(image.descriptor), null);
        }
        textureBound = true;
    }

    @Override
    public void RGIBindVertexBufferResource(RGIBuffer resource, long offset) {
        pass();
        vertex = own(resource, Buffer.class);
        if (vertex.usage != RGIBuffer.Descriptor.Usage.VERTEX || offset < 0 || offset >= vertex.size || (offset & 3) != 0) {
            throw new IllegalArgumentException("Invalid vertex buffer binding");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindVertexBuffers(commands, 0, stack.longs(vertex.buffer), stack.longs(offset));
        }
    }

    @Override
    public void RGIBindIndexBufferResource(RGIBuffer resource, long offset, RGIIndexType type) {
        pass();
        index = own(resource, Buffer.class);
        if (type == null || index.usage != RGIBuffer.Descriptor.Usage.INDEX
                || offset < 0 || offset >= index.size || offset % type.byteSize != 0) {
            throw new IllegalArgumentException("Invalid index buffer binding");
        }
        indexOffset = offset;
        indexType = type;
        vkCmdBindIndexBuffer(commands, index.buffer, offset, type == RGIIndexType.UINT16 ? VK_INDEX_TYPE_UINT16 : VK_INDEX_TYPE_UINT32);
    }

    @Override
    public void RGIDrawIndexedResource(int count, int instances, int firstIndex, int baseVertex, int firstInstance) {
        pass();
        if (pipeline == null || vertex == null || index == null || !textureBound) {
            throw new IllegalStateException("Bind pipeline, vertex/index buffers and texture before drawing");
        }
        if (count < 0 || instances < 0 || firstIndex < 0 || firstInstance < 0
                || indexOffset + ((long) firstIndex + count) * indexType.byteSize > index.size) {
            throw new IllegalArgumentException("Invalid indexed draw range");
        }
        vkCmdDrawIndexed(commands, count, instances, firstIndex, baseVertex, firstInstance);
    }

    @Override
    public void RGIEndResourcePass() {
        pass();
        vkCmdEndRenderPass(commands);
        target = null;
    }

    @Override
    public void RGITransitionResource(RGIRenderTarget resource, RGIAccess access) {
        outsidePass();
        Target image = own(resource, Target.class);
        if (access == null) {
            throw new IllegalArgumentException("Access is required");
        }
        transition(image, access == RGIAccess.COLOR_ATTACHMENT
                ? VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        image.access = access;
    }

    @Override
    public void RGIReadRenderTargetResource(RGIRenderTarget resource, ByteBuffer destination) {
        outsidePass();
        Target image = own(resource, Target.class);
        int size = image.width * image.height * 4;
        if (image.access != RGIAccess.TRANSFER_SOURCE || destination == null
                || !destination.isDirect() || destination.isReadOnly() || destination.remaining() < size) {
            throw new IllegalArgumentException("A transfer-source target and sufficient destination are required");
        }
        Buffer readback = allocateBuffer(size, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            record();
            vkCmdCopyImageToBuffer(commands, image.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    readback.buffer, copyRegion(image, stack));
            VkBufferMemoryBarrier.Buffer hostRead = VkBufferMemoryBarrier.calloc(1, stack);
            hostRead.get(0).sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(readback.buffer).offset(0).size(size);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_HOST_BIT, 0, null, hostRead, null);
            RGISubmitResourceCommands();
            PointerBuffer mapped = stack.mallocPointer(1);
            check(vkMapMemory(device, readback.memory, 0, size, 0, mapped), "vkMapMemory(readback)");
            try {
                destination.duplicate().put(MemoryUtil.memByteBuffer(mapped.get(0), size));
            } finally {
                vkUnmapMemory(device, readback.memory);
            }
        } finally {
            freeBuffer(readback);
        }
    }

    @Override
    public void RGISubmitResourceCommands() {
        outsidePass();
        if (recording) {
            check(vkEndCommandBuffer(commands), "vkEndCommandBuffer");
            recording = false;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                        .pCommandBuffers(stack.pointers(commands.address()));
                check(vkQueueSubmit(queue, submit, 0), "vkQueueSubmit");
                check(vkQueueWaitIdle(queue), "vkQueueWaitIdle");
            }
        }
    }

    @Override
    public void RGIWaitResourceCommands() {
        RGISubmitResourceCommands();
    }

    private void freeBuffer(Buffer buffer) {
        if (buffer.buffer != 0) {
            vkDestroyBuffer(device, buffer.buffer, null);
        }
        if (buffer.memory != 0) {
            vkFreeMemory(device, buffer.memory, null);
        }
    }

    private void freeImage(ImageResource image) {
        if (image instanceof Target && ((Target) image).framebuffer != 0) {
            vkDestroyFramebuffer(device, ((Target) image).framebuffer, null);
        }
        if (image instanceof Sampled) {
            Sampled sampled = (Sampled) image;
            if (sampled.descriptor != 0) {
                vkFreeDescriptorSets(device, descriptorPool, sampled.descriptor);
            }
            if (sampled.sampler != 0) {
                vkDestroySampler(device, sampled.sampler, null);
            }
        }
        if (image.view != 0) {
            vkDestroyImageView(device, image.view, null);
        }
        if (image.image != 0) {
            vkDestroyImage(device, image.image, null);
        }
        if (image.memory != 0) {
            vkFreeMemory(device, image.memory, null);
        }
    }

    @Override
    public void RGIDestroyResource(RGIResource resource) {
        outsidePass();
        Handle handle = own(resource, Handle.class);
        RGISubmitResourceCommands();
        if (handle instanceof Buffer) {
            freeBuffer((Buffer) handle);
        } else if (handle instanceof ImageResource) {
            freeImage((ImageResource) handle);
        } else if (handle instanceof Pipeline) {
            vkDestroyPipeline(device, ((Pipeline) handle).pipeline, null);
        } else if (handle instanceof ShaderProgram) {
            freeProgram((ShaderProgram) handle);
        }
        resources.remove(handle);
    }

    @Override
    public void RGICloseResourceCommands() {
        if (closed) {
            return;
        }
        if (Thread.currentThread() != thread) {
            throw new IllegalStateException("Close VulkanDrv on its creating thread");
        }
        if (device != null) {
            if (target != null) {
                RGIEndResourcePass();
            }
            for (Handle resource : resources.toArray(new Handle[0])) {
                RGIDestroyResource(resource);
            }
            vkDeviceWaitIdle(device);
            if (descriptorPool != 0) {
                vkDestroyDescriptorPool(device, descriptorPool, null);
            }
            if (pipelineLayout != 0) {
                vkDestroyPipelineLayout(device, pipelineLayout, null);
            }
            if (setLayout != 0) {
                vkDestroyDescriptorSetLayout(device, setLayout, null);
            }
            if (renderPass != 0) {
                vkDestroyRenderPass(device, renderPass, null);
            }
            if (commandPool != 0) {
                vkDestroyCommandPool(device, commandPool, null);
            }
            vkDestroyDevice(device, null);
        }
        if (instance != null) {
            vkDestroyInstance(instance, null);
        }
        closed = true;
    }
}
