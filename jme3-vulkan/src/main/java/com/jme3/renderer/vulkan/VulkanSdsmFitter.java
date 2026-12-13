/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.asset.AssetManager;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector2f;
import com.jme3.renderer.BufferReadback;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.RendererException;
import com.jme3.renderer.rgi.RGISdsmFitter;
import com.jme3.shader.Shader;
import com.jme3.shader.ShaderBufferBlock.BufferType;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shadow.SdsmFitter.*;
import com.jme3.texture.Texture;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;

/** Vulkan service using the existing SDSM shaders and delayed result policy. */
final class VulkanSdsmFitter implements RGISdsmFitter {
    // Preserve the raw shader calculations while using legacy Shader naming conventions.
    private static final String INPUT_ALIASES = "#define inputDepth m_InputDepth\n"
            + "#define cameraToLightView m_CameraToLightView\n"
            + "#define splitCount m_SplitCount\n"
            + "#define cameraFrustum m_CameraFrustum\n"
            + "#define blendZone m_BlendZone\n"
            + "#define MinMaxBuffer m_MinMaxBuffer\n"
            + "#define CascadeBounds m_CascadeBounds\n";
    private static final int[] INITIAL_FIT = new int[32];
    static {
        for (int i = 0; i < 4; i++) {
            INITIAL_FIT[i * 4] = -1;
            INITIAL_FIT[i * 4 + 1] = -1;
            INITIAL_FIT[16 + i * 2] = -1;
        }
        INITIAL_FIT[24] = -1;
    }

    private final Renderer renderer;
    private final VulkanDrv device;
    private final AssetManager assets;
    private final Runnable suspend;
    private final LinkedList<Holder> inFlight = new LinkedList<>();
    private final LinkedList<Holder> available = new LinkedList<>();
    private Shader[] ordinary;
    private Shader[] multisample;
    private SplitFitResult readyToYield;
    private int maxFrameLag = 3;
    private boolean closed;

    VulkanSdsmFitter(Renderer renderer, VulkanDrv device, AssetManager assets, Runnable suspend) {
        this.renderer = renderer;
        this.device = device;
        this.assets = assets;
        this.suspend = suspend;
    }

    private final class Holder {
        final BufferObject minimum = new BufferObject();
        final BufferObject bounds = new BufferObject();
        final ByteBuffer bytes = BufferUtils.createByteBuffer(128);
        BufferReadback snapshot;
        FitParameters parameters;

        Holder() {
            minimum.initializeEmpty(8);
            bounds.initializeEmpty(128);
        }

        boolean isReady(boolean wait) {
            if (snapshot.isReady()) {
                return true;
            }
            if (wait) {
                suspend.run();
                device.RGIWaitResourceCommands();
            }
            return snapshot.isReady();
        }

        SplitFitResult extract() {
            snapshot.read(bytes);
            snapshot.close();
            snapshot = null;
            float[] fit = new float[32];
            for (int i = 0; i < fit.length; i++) {
                int value = bytes.getInt(i * 4);
                fit[i] = Float.intBitsToFloat((value & 0x80000000) != 0 ? value ^ 0x80000000 : ~value);
            }
            if (fit[24] == Float.POSITIVE_INFINITY || fit[25] == 0) {
                return new SplitFitResult(parameters, null);
            }
            List<SplitBounds> splits = new ArrayList<>();
            for (int i = 0; i < parameters.splitCount; i++) {
                int xy = i * 4;
                int z = 16 + i * 2;
                SplitBounds bounds = new SplitBounds(fit[xy], fit[xy + 1], fit[xy + 2], fit[xy + 3], fit[z], fit[z + 1]);
                splits.add(bounds.isValid() ? bounds : null);
            }
            List<SplitInfo> starts = new ArrayList<>();
            for (int i = 0; i < parameters.splitCount - 1; i++) {
                starts.add(new SplitInfo(fit[26 + i * 2], fit[27 + i * 2]));
            }
            float a = parameters.cameraFar / (parameters.cameraFar - parameters.cameraNear);
            float b = parameters.cameraFar * parameters.cameraNear / (parameters.cameraNear - parameters.cameraFar);
            return new SplitFitResult(parameters, new SplitFit(splits, b / (fit[24] - a), b / (fit[25] - a), starts));
        }

        void cleanup() {
            if (snapshot != null) {
                snapshot.close();
                snapshot = null;
            }
            renderer.deleteBuffer(minimum);
            renderer.deleteBuffer(bounds);
            minimum.setData(null);
            bounds.setData(null);
            BufferUtils.destroyDirectBuffer(bytes);
        }
    }

    private Shader[] shaders(boolean ms) {
        Shader[] result = ms ? multisample : ordinary;
        if (result == null) {
            result = new Shader[2];
            String[] paths = {"Common/MatDefs/Shadow/Sdsm/ReduceDepth.comp", "Common/MatDefs/Shadow/Sdsm/FitLightFrustums.comp"};
            for (int i = 0; i < paths.length; i++) {
                result[i] = new Shader();
                // The common compiler owns the target version declaration.
                String source = ((String) assets.loadAsset(paths[i])).replaceFirst("(?m)^#version[^\\r\\n]*", "");
                result[i].addSource(Shader.ShaderType.Compute, paths[i], source,
                        INPUT_ALIASES + (ms ? "#define RESOLVE_DEPTH_MS 1\n" : ""), "GLSL430");
            }
            if (ms) {
                multisample = result;
            } else {
                ordinary = result;
            }
        }
        return result;
    }

    @Override
    public void RGIFit(Texture depthTexture, int splitCount, Matrix4f cameraToLight, float cameraNear, float cameraFar) {
        if (closed) {
            throw new IllegalStateException("SDSM fitter is closed");
        }
        if (depthTexture == null || depthTexture.getImage() == null || cameraToLight == null
                || splitCount < 1 || splitCount > 4 || !Float.isFinite(cameraNear) || !Float.isFinite(cameraFar)
                || cameraNear <= 0 || cameraFar <= cameraNear) {
            throw new IllegalArgumentException("SDSM requires a depth image, one to four splits and a finite camera frustum");
        }
        int x = (depthTexture.getImage().getWidth() + 31) / 32;
        int y = (depthTexture.getImage().getHeight() + 31) / 32;
        if (x < 2) {
            throw new RendererException("Depth texture too small for SDSM fit");
        }
        Shader[] programs = shaders(depthTexture.getImage().getMultiSamples() > 1);
        Holder holder;
        if (!available.isEmpty()) {
            holder = available.removeFirst();
        } else if (inFlight.size() <= maxFrameLag) {
            holder = new Holder();
        } else {
            holder = inFlight.removeFirst();
            holder.isReady(true);
            readyToYield = holder.extract();
        }
        try {
            holder.parameters = new FitParameters(cameraToLight.clone(), splitCount, cameraNear, cameraFar);
            holder.minimum.getData().putInt(0, -1).putInt(4, 0);
            holder.minimum.setUpdateNeeded();
            for (int i = 0; i < INITIAL_FIT.length; i++) {
                holder.bounds.getData().putInt(i * 4, INITIAL_FIT[i]);
            }
            holder.bounds.setUpdateNeeded();
            for (int i = 0; i < programs.length; i++) {
                Shader shader = programs[i];
                shader.getUniform("m_InputDepth").setValue(VarType.Int, 0);
                shader.getUniform("m_NumSamplesDepth").setValue(VarType.Int, depthTexture.getImage().getMultiSamples());
                shader.getBufferBlock("m_MinMaxBuffer").setBufferObject(BufferType.ShaderStorageBufferObject, holder.minimum);
                if (i == 1) {
                    shader.getBufferBlock("m_CascadeBounds").setBufferObject(BufferType.ShaderStorageBufferObject, holder.bounds);
                    shader.getUniform("m_CameraToLightView").setValue(VarType.Matrix4, holder.parameters.cameraToLight);
                    shader.getUniform("m_SplitCount").setValue(VarType.Int, splitCount);
                    shader.getUniform("m_CameraFrustum").setValue(VarType.Vector2, new Vector2f(cameraNear, cameraFar));
                    shader.getUniform("m_BlendZone").setValue(VarType.Float, 0.05f);
                }
                try {
                    renderer.setTexture(0, depthTexture);
                } catch (com.jme3.renderer.TextureUnitException failure) {
                    throw new RendererException(failure);
                }
                renderer.prepareShader(shader);
                renderer.dispatchCompute(x, y, 1);
            }
            holder.snapshot = renderer.requestBufferReadback(holder.bounds, 0, 128);
            // Raw compute bindings must not leak into subsequent scene samplers.
            renderer.invalidateState();
            inFlight.add(holder);
        } catch (RuntimeException | Error failure) {
            try {
                holder.cleanup();
            } catch (RuntimeException | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    @Override
    public SplitFitResult RGIGetResult(boolean wait) {
        if (readyToYield != null) {
            SplitFitResult result = readyToYield;
            readyToYield = null;
            return result;
        }
        SplitFitResult result = null;
        Iterator<Holder> iterator = inFlight.iterator();
        while (iterator.hasNext()) {
            Holder next = iterator.next();
            if (!next.isReady(wait && result == null)) {
                break;
            }
            iterator.remove();
            result = next.extract();
            available.add(next);
        }
        if (wait && result == null) {
            throw new IllegalStateException("No SDSM result is in flight");
        }
        return result;
    }

    @Override
    public void RGICleanup() {
        if (closed) {
            return;
        }
        closed = true;
        for (Holder holder : inFlight) {
            holder.cleanup();
        }
        inFlight.clear();
        for (Holder holder : available) {
            holder.cleanup();
        }
        available.clear();
        for (Shader[] programs : new Shader[][]{ordinary, multisample}) {
            if (programs != null) {
                for (Shader shader : programs) {
                    renderer.deleteShader(shader);
                }
            }
        }
        readyToYield = null;
    }

    @Override
    public void RGISetMaxFrameLag(int maxFrameLag) {
        if (maxFrameLag < 0) {
            throw new IllegalArgumentException("Frame lag cannot be negative");
        }
        this.maxFrameLag = maxFrameLag;
    }
}
