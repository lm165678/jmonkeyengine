/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.math.Vector2f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.TextureUnitException;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.renderer.rgi.RGITexture;
import com.jme3.renderer.vulkan.Fsr2VulkanBackend.Surface;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Per-resolution, single-view resources. The caller drains pending work before close. */
final class Fsr3FrameInputs implements AutoCloseable {
    private static final String SOURCE = "/Common/MatDefs/Post/Upscaling/Fsr3FrameInputs.comp";
    private final Renderer renderer;
    private final Shader pack = new Shader();
    private final Surface depth;
    private final Surface velocity;
    final Fsr3FrameApi api;
    final int width;
    final int height;

    Fsr3FrameInputs(Renderer renderer, VulkanDrv driver, int width, int height, int outWidth, int outHeight) {
        this.renderer = renderer;
        this.width = width;
        this.height = height;
        depth = new Surface(new Image(Image.Format.R32F, width, height, (ByteBuffer) null), false, true);
        velocity = new Surface(new Image(Image.Format.RG16F, width, height, (ByteBuffer) null), false, true);
        try (InputStream stream = Fsr3FrameInputs.class.getResourceAsStream(SOURCE)) {
            if (stream == null) {
                throw new IllegalStateException("Missing " + SOURCE);
            }
            pack.addSource(Shader.ShaderType.Compute, SOURCE,
                    new String(stream.readAllBytes(), StandardCharsets.UTF_8), "", "GLSL430");
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load " + SOURCE, e);
        }
        pack.getUniform("m_Depth").setValue(VarType.Int, 0);
        pack.getUniform("m_Velocity").setValue(VarType.Int, 1);
        pack.getUniform("m_DepthOut").setValue(VarType.Int, 0);
        pack.getUniform("m_VelocityOut").setValue(VarType.Int, 1);
        api = Fsr3FrameApi.create(driver.nativeDevice(), width, height, outWidth, outHeight, false);
    }

    void record(Texture2D sceneDepth, Texture2D sceneMotion, Camera camera, Vector2f jitter,
            float seconds, boolean reset, long frameId, long hudless) {
        // Convert depth to a color view for the SDK. Vulkan may store Depth24 in
        // a packed format, and the motion texture also carries a validity bit.
        try {
            renderer.setTexture(0, sceneDepth);
            renderer.setTexture(1, sceneMotion);
            renderer.setTextureImage(0, depth.storage);
            renderer.setTextureImage(1, velocity.storage);
            renderer.prepareShader(pack);
            renderer.dispatchCompute((width + 7) / 8, (height + 7) / 8, 1);
            renderer.resourceBarrier(RGIBarrier.STORAGE_IMAGE | RGIBarrier.SAMPLED_TEXTURE);
        } catch (TextureUnitException e) {
            throw new IllegalStateException("Cannot bind FSR3 frame generation inputs", e);
        }

        float fov = 2f * (float) Math.atan(1f / camera.getProjectionMatrix().m11);
        float deltaMs = 1000f * Math.min(1f, Math.max(0f, seconds));
        // AMD owns the intermediate outputs. Only the two sampled inputs are
        // borrowed from JME and no placeholder storage target is needed.
        VulkanNativeCompute.adapter(renderer).resolveTexture(true, (driver, resolve) -> {
            RGITexture[] textures = {resolve.apply(depth.point), resolve.apply(velocity.point)};
            driver.withNativeCompute(textures, textures.length, (commands, read, write) ->
                    api.prepare(commands, read[0], read[1], jitter.x, jitter.y, -width, -height,
                            deltaMs, camera.getFrustumNear(), camera.getFrustumFar(), fov, reset,
                            frameId, camera, hudless), null);
        });
    }

    @Override
    public void close() {
        try {
            api.close();
        } finally {
            renderer.deleteImage(depth.point.getImage());
            renderer.deleteImage(velocity.point.getImage());
            renderer.deleteShader(pack);
        }
    }
}
