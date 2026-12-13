/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.*;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.bufferobject.BufferRegion;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Isolated native regression for CPU upload reuse and intervening GPU writes.
 * Compile in this package against the examples runtime classpath and run its main.
 * No window, SDK, performance measurement or authored shader changes.
 * <pre>{@code
 * // 第一步：用引擎 examples runtimeClasspath 编译诊断，不构建 SDK。
 * javac --release 11 -cp <runtime-classpath> -d build/rgi-buffer-check tools/rgi/RgiBufferUploadCheck.java
 * // 第二步：在 Windows 上使用分号连接诊断目录和运行时类路径。
 * java -cp "build/rgi-buffer-check;<runtime-classpath>" com.jme3.renderer.vulkan.RgiBufferUploadCheck
 * // 第三步：检查 RGI_BUFFER_UPLOAD_REUSE_OK；设备在同一线程创建、执行和关闭。
 * }</pre>
 */
public final class RgiBufferUploadCheck {
    public static void main(String[] args) {
        VulkanDrv device = new VulkanDrv();
        try {
            Renderer renderer = device.RGICreateRenderer();
            RGILegacyBridge bridge = (RGILegacyBridge) ((RGIRenderer) renderer).getRGI();
            BufferObject source = new BufferObject();
            ByteBuffer initial = BufferUtils.createByteBuffer(16);
            for (int i = 0; i < 4; i++) {
                initial.putInt(7);
            }
            source.setData(initial.flip());
            RGIBuffer handle = bridge.RGILegacyBuffer(source);
            require(device.legacyBufferContentsMatch(handle, 0, source.getData()), "initial mirror");
            RGIShaderProgram writeProgram = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                    new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430",
                            "layout(local_size_x=4) in; layout(std430,binding=1) buffer Values { int values[]; };"
                            + "uniform int increment; void main(){ values[gl_GlobalInvocationID.x]+=increment; }", "")));
            RGIShaderBindings.BufferBinding[] ranges = {new RGIShaderBindings.BufferBinding(
                    RGIShaderBindings.BufferBinding.Kind.STORAGE, "Values", 1, handle, 0, 16)};
            RGIShaderBindings first = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(writeProgram,
                    new RGIShaderBindings.Value[]{new RGIShaderBindings.Value("increment", VarType.Int, 3)}, ranges));
            RGIShaderBindings second = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(writeProgram,
                    new RGIShaderBindings.Value[]{new RGIShaderBindings.Value("increment", VarType.Int, 3)}, ranges));
            ByteBuffer packed = BufferUtils.createByteBuffer(16);
            packed.putInt(0, 3);
            Object owner = new Object();
            RGIShaderBindings importedFirst = device.createImportedShaderBindings(writeProgram, ranges,
                    new RGIShaderBindings.SampledTextureBinding[0], new RGIShaderBindings.StorageImageBinding[0],
                    packed, owner, 1);
            RGIShaderBindings importedSecond = device.createImportedShaderBindings(writeProgram, ranges,
                    new RGIShaderBindings.SampledTextureBinding[0], new RGIShaderBindings.StorageImageBinding[0],
                    packed, owner, 1);
            for (RGIShaderBindings bindings : new RGIShaderBindings[]{first, second, importedFirst, importedSecond}) {
                device.RGISetShaderBindings(bindings);
                device.RGIDispatch(1, 1, 1);
                require(!device.legacyBufferContentsMatch(handle, 0, source.getData()), "GPU write invalidates mirror");
                check(device, handle, 10, 10, 10, 10);
                source.setUpdateNeeded();
                require(bridge.RGILegacyBuffer(source) == handle, "upload keeps resource identity");
                check(device, handle, 7, 7, 7, 7);
                require(device.legacyBufferContentsMatch(handle, 0, source.getData()), "CPU restore recorded");
            }
            source.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 7),
                    new BufferRegion(8, 11), new BufferRegion(12, 15)));
            bridge.RGILegacyBuffer(source);
            device.RGISetShaderBindings(first);
            device.RGIDispatch(1, 1, 1);
            source.getRegion(1).markDirty();
            source.setUpdateNeeded(false);
            bridge.RGILegacyBuffer(source);
            check(device, handle, 10, 7, 10, 10);
            require(!device.legacyBufferContentsMatch(handle, 0, source.getData()), "partial upload leaves other bytes unknown");
            source.unsetRegions();
            source.setUpdateNeeded();
            bridge.RGILegacyBuffer(source);
            RGIShaderProgram readProgram = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                    new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430",
                            "layout(local_size_x=1) in; layout(std430,binding=1) readonly buffer Values { int values[]; };"
                            + "layout(std430,binding=2) buffer Result { int result; };"
                            + "void main(){ result=values[0]; }", "")));
            RGIBuffer result = device.RGICreateBufferResource(new RGIBuffer.Descriptor(4,
                    RGIBuffer.Descriptor.Usage.STORAGE), BufferUtils.createByteBuffer(4));
            RGIShaderBindings read = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(readProgram,
                    new RGIShaderBindings.Value[0], new RGIShaderBindings.BufferBinding[]{ranges[0],
                        new RGIShaderBindings.BufferBinding(RGIShaderBindings.BufferBinding.Kind.STORAGE,
                                "Result", 2, result, 0, 4)}));
            device.RGISetShaderBindings(read);
            device.RGIDispatch(1, 1, 1);
            require(device.legacyBufferContentsMatch(handle, 0, source.getData()), "read-only use preserves mirror");
            checkReadbackBetweenDraws(renderer, source);
            renderer.deleteBuffer(source);
            RGIBuffer replacement = bridge.RGILegacyBuffer(source);
            require(replacement != handle, "deleted buffer is reimported");
            check(device, replacement, 7, 7, 7, 7);
            System.out.println("RGI_BUFFER_UPLOAD_REUSE_OK gpuWrites=true partialUpdates=true readonly=true reimport=true readBetweenDraws=true");
        } finally {
            device.RGICloseResourceCommands();
        }
    }

    private static void checkReadbackBetweenDraws(Renderer renderer, BufferObject source) {
        renderer.initialize();
        com.jme3.texture.FrameBuffer target = new com.jme3.texture.FrameBuffer(8, 8, 1);
        target.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(com.jme3.texture.Image.Format.RGBA8));
        renderer.setFrameBuffer(target);
        renderer.setBackgroundColor(com.jme3.math.ColorRGBA.Black);
        renderer.clearBuffers(true, false, false);
        com.jme3.renderer.RenderManager manager = new com.jme3.renderer.RenderManager(renderer);
        manager.setCamera(new com.jme3.renderer.Camera(8, 8), true);
        com.jme3.ui.Picture quad = new com.jme3.ui.Picture("Readback boundary");
        quad.setWidth(8);
        quad.setHeight(8);
        com.jme3.material.Material material = new com.jme3.material.Material(
                com.jme3.system.JmeSystem.newAssetManager(com.jme3.system.JmeSystem.getPlatformAssetConfigURL()),
                "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", com.jme3.math.ColorRGBA.Red);
        material.getAdditionalRenderState().setDepthTest(false);
        material.getAdditionalRenderState().setDepthWrite(false);
        quad.setMaterial(material);
        quad.updateGeometricState();
        manager.renderGeometry(quad);
        ByteBuffer data = BufferUtils.createByteBuffer(20);
        data.position(4);
        renderer.readBufferData(source, 0, data);
        require(data.position() == 4, "readback preserves destination position");
        for (int i = 4; i < 20; i += 4) {
            require(data.getInt(i) == 7, "readback between draws sees current GPU contents");
        }
        // Drawing must resume against the same target after the explicit read.
        material.setColor("Color", com.jme3.math.ColorRGBA.Green);
        manager.renderGeometry(quad);
        ByteBuffer pixels = BufferUtils.createByteBuffer(8 * 8 * 4);
        renderer.readFrameBufferWithFormat(target, pixels, com.jme3.texture.Image.Format.RGBA8);
        for (int i = 0; i < pixels.capacity(); i += 4) {
            require((pixels.get(i) & 255) == 0 && (pixels.get(i + 1) & 255) == 255
                    && (pixels.get(i + 2) & 255) == 0, "draw after readback preserves target and parameters");
        }
        renderer.deleteFrameBuffer(target);
    }

    private static void check(VulkanDrv device, RGIBuffer buffer, int... expected) {
        ByteBuffer data = BufferUtils.createByteBuffer(expected.length * 4);
        device.readBuffer(buffer, 0, data);
        for (int i = 0; i < expected.length; i++) {
            require(data.getInt(i * 4) == expected[i], "GPU contents at " + i);
        }
    }

    private static void require(boolean valid, String message) {
        if (!valid) {
            throw new AssertionError(message);
        }
    }
}
