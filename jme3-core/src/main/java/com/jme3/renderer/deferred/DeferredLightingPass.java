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
package com.jme3.renderer.deferred;

import com.jme3.light.DirectionalLight;
import com.jme3.light.Light;
import com.jme3.material.RenderState;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import java.util.List;
import static com.jme3.renderer.deferred.DeferredRenderContext.uniform;

/** Composes the lit surfaces into the viewport while preserving scene depth. */
final class DeferredLightingPass implements DeferredPass {
    private final RenderState lightingState = new RenderState();
    private final RenderState gatherState = new RenderState();
    private final Matrix4f inverse = new Matrix4f();
    private final Vector2f resolution = new Vector2f();
    DeferredLightingPass() {
        gatherState.setDepthTest(false);
        gatherState.setDepthWrite(false);
        gatherState.setFaceCullMode(RenderState.FaceCullMode.Off);
        lightingState.setDepthTest(true);
        lightingState.setDepthWrite(true);
        lightingState.setDepthFunc(RenderState.TestFunction.LessOrEqual);
        lightingState.setFaceCullMode(RenderState.FaceCullMode.Off);
    }
    @Override
    public boolean execute(DeferredRenderContext frame) {
        RenderManager rm = frame.manager;
        Renderer renderer = frame.renderer;
        ViewPort vp = frame.viewport;
        Camera camera = frame.camera();
        boolean gpu = frame.gpu;
        int columns = frame.columns, tileSize = frame.tileSize, tileCapacity = frame.tileCapacity;
        List<Light> lights = frame.lights;
        Vector3f ambient = frame.ambient;
        DeferredProbeGi probeGi = frame.batch.probeGi;
        SdfGiLighting sdfGi = frame.batch.sdfGi;
        int screenMode = frame.batch.screenMode;
        if (sdfGi != null && sdfGi.getDebugMode() == 0 && sdfGi.isFastReconstruction()) {
            screenMode |= DeferredResources.FAST_SDF_GI;
            // A separate grid search helps deep, divergent receivers. Keep
            // the short loop for small volumes and half-resolution resolve.
            if (gpu && !sdfGi.isHalfResolution() && sdfGi.cascadeCount() > 3) {
                screenMode |= DeferredResources.SDF_GI_GROUP_SAMPLES;
            }
        }
        ScreenSpaceShadowFilter contacts = ScreenSpaceShadowFilter.active(vp);
        if (contacts != null && !frame.batch.visualizeSdfGi && (sdfGi == null || sdfGi.getDebugMode() == 0)) {
            for (Light light : lights) {
                if (light.isContactShadows()) {
                    screenMode |= 8;
                    break;
                }
            }
        }
        if (frame.batch.ssgi != null) {
            frame.batch.ssgi.prepare(camera);
        }
        boolean specularOcclusion = rm.isGiSpecularOcclusionEnabled();
        Shader shader = frame.resources.lightingShader(gpu, frame.models, probeGi != null,
                frame.resources.resolvedProbeGi != null, rm.hasBakedShadowRecords(),
                frame.batch.directShadowId != null, specularOcclusion,
                probeGi != null && probeGi.environmentSpecular(), sdfGi != null, frame.batch.visualizeSdfGi,
                sdfGi == null ? 0 : sdfGi.features(), screenMode, rm.hasTileBasedShadows());
        if (specularOcclusion) {
            uniform(shader, "GiSpecularOcclusionStrength", VarType.Float, frame.batch.giSpecularOcclusionStrength);
            uniform(shader, "GiSpecularOcclusionLuminance", VarType.Float, frame.batch.giSpecularOcclusionLuminance);
            rm.bindGiSpecularOcclusion(shader);
        }
        if (frame.batch.directShadowId != null) {
            Light bakedLight = rm.findBakedDirectLight(frame.batch.directShadowId);
            uniform(shader, "BakedDirectLightIndex", VarType.Int, lights.indexOf(bakedLight));
        }
        com.jme3.texture.FrameBuffer output = vp.getOutputFrameBuffer();
        boolean temporal = frame.resources.velocity != null && vp.getTemporalScene() != null;
        boolean multi = output != null && output.isMultiTarget();
        if (temporal) {
            output.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(vp.getTemporalScene().getVelocity()));
            output.setMultiTarget(true);
        }
        renderer.setFrameBuffer(output);
        try {
            rm.setCamera(camera, false);
            for (int i = 0; i < 6; i++) {
                bindTexture(renderer, i, frame.resources.targets[i]);
            }
            bindTexture(renderer, 6, frame.resources.lightTexture);
            if (!gpu) {
                bindTexture(renderer, 7, frame.resources.tileTexture);
            } else {
                shader.getBufferBlock("m_TileIndices").setBufferObject(com.jme3.shader.ShaderBufferBlock.BufferType.ShaderStorageBufferObject, frame.resources.gpuIndices);
            }
            String[] names = {
                "gbuffer0", "gbuffer1", "gbuffer2", "gbuffer3", "gbuffer4", "gbufferDepth"};
            for (int i = 0; i < names.length; i++) {
                uniform(shader, names[i], VarType.Int, i);
            }
            uniform(shader, "Lights", VarType.Int, 6);
            uniform(shader, "Tiles", VarType.Int, 7);
            bindTexture(renderer,
                8, frame.batch.colorRamp == null ? frame.resources.targets[0] : frame.batch.colorRamp);
            uniform(shader, "ColorRamp", VarType.Int, 8);
            // A sole directional light covers every tile at index zero.
            // Keep the GPU tile buffer available to custom shading models.
            boolean globalLight = gpu && lights.size() == 1 && lights.get(0) instanceof DirectionalLight;
            uniform(shader, "Untiled", VarType.Boolean, frame.untiled || globalLight);
            uniform(shader, "Columns", VarType.Int, columns);
            uniform(shader, "TileSize", VarType.Int, tileSize);
            uniform(shader, "LightCount", VarType.Int, lights.size());
            uniform(shader, "TileCapacity", VarType.Int, tileCapacity);
            uniform(shader, "TileTextureWidth", VarType.Int,
                gpu ? 1 : frame.resources.tileTexture.getImage().getWidth());
            inverse.set(camera.getViewProjectionMatrix()).invertLocal();
            uniform(shader, "InverseViewProjection", VarType.Matrix4, inverse);
            uniform(shader, "CameraPosition", VarType.Vector3, camera.getLocation());
            uniform(shader, "AmbientColor", VarType.Vector3, ambient);
            resolution.set(camera.getWidth(), camera.getHeight());
            uniform(shader, "Resolution", VarType.Vector2, resolution);
            renderer.prepareRenderState(lightingState);
            int temporalUnit = rm.bindManagedShadows(shader, 9);
            uniform(shader, "TemporalOutput", VarType.Boolean, temporal);
            uniform(shader, "TemporalVelocity", VarType.Int, temporal ? temporalUnit : 0);
            if (temporal) {
                bindTexture(renderer, temporalUnit, frame.resources.velocity);
            }
            if ((screenMode & 8) != 0) {
                uniform(shader, "ContactProjection", VarType.Matrix4, camera.getViewProjectionMatrix());
                uniform(shader, "ContactSettings", VarType.Vector4, new com.jme3.math.Vector4f(
                        contacts.getLength(), contacts.getThickness(), contacts.getStrength(), contacts.getSteps()));
                uniform(shader, "ContactDepth", VarType.Vector2, new com.jme3.math.Vector2f(
                        camera.getProjectionMatrix().m22, camera.getProjectionMatrix().m23));
            }
            int giUnit = temporalUnit + (temporal ? 1 : 0);
            if ((screenMode & 1) != 0) {
                DeferredProbeGiPass.texture(renderer, shader, "SsgiDiffuse", giUnit++, frame.resources.screenDiffuse);
            }
            if ((screenMode & 2) != 0) {
                DeferredProbeGiPass.texture(renderer, shader, "SsgiTrace", giUnit++, frame.resources.screenTrace);
                DeferredProbeGiPass.texture(renderer, shader, "SsgiEnvironment", giUnit++,
                        frame.resources.gbuffer.getColorTarget(frame.resources.gbuffer.getNumColorTargets() - 1).getTexture());
            }
            if (sdfGi != null) {
                sdfGi.bind(renderer, shader, camera, frame.batch.sdfGiSky, giUnit);
                giUnit += sdfGi.units();
                if (frame.resources.halfSdfGi != null) {
                    DeferredProbeGiPass.texture(renderer, shader, "SdfGiHalfLight", giUnit++,
                            frame.resources.halfSdfGi.getColorTexture(0));
                    DeferredProbeGiPass.texture(renderer, shader, "SdfGiHalfGuide", giUnit++,
                            frame.resources.halfSdfGi.getColorTexture(1));
                }
            }
            if (probeGi != null) {
                if (frame.resources.resolvedProbeGi != null) {
                    probeGi.bindResolved(renderer, shader, frame.resources.giReceivers,
                            frame.resources.resolvedProbeGi, frame.resources.fallbackProbeGi, giUnit);
                } else {
                    probeGi.bind(renderer, shader, frame.resources.giReceivers, giUnit);
                }
            }
            renderer.prepareShader(shader);
            renderer.renderMesh(frame.resources.quad, 0, 1, null);
            return true;
        } finally {
            if (temporal) {
                output.removeColorTarget(output.getNumColorTargets() - 1);
                output.setMultiTarget(multi);
                renderer.setFrameBuffer(output);
            }
        }
    }

    void gatherScreen(DeferredRenderContext frame, com.jme3.renderer.framegraph.RenderTarget output,
            com.jme3.texture.Texture2D source, boolean trace, int stride, boolean compute) {
        Renderer renderer = frame.renderer;
        Camera camera = frame.camera();
        boolean pyramid = trace && (frame.batch.screenMode & 4) != 0;
        boolean temporal = source == null && frame.batch.ssgi.history(trace).valid();
        Shader shader = frame.resources.screenShader(source != null, trace, pyramid, temporal, compute);
        try {
            if (!compute) {
                renderer.setFrameBuffer(output.getFrameBuffer());
                frame.manager.setCamera(camera, false,
                        output.getFrameBuffer().getWidth(), output.getFrameBuffer().getHeight());
            }
            DeferredProbeGiPass.texture(renderer, shader, "gbuffer0", 0, frame.resources.targets[0]);
            DeferredProbeGiPass.texture(renderer, shader, "gbuffer1", 1, frame.resources.targets[1]);
            DeferredProbeGiPass.texture(renderer, shader, "gbufferDepth", 2, frame.resources.targets[5]);
            inverse.set(camera.getViewProjectionMatrix()).invertLocal();
            uniform(shader, "InverseViewProjection", VarType.Matrix4, inverse);
            uniform(shader, "Resolution", VarType.Vector2, resolution.set(camera.getWidth(), camera.getHeight()));
            uniform(shader, "SsgiScale", VarType.Int, frame.batch.ssgi.isHalfResolution() ? 2 : 1);
            if (source == null) {
                uniform(shader, "SsgiProjection", VarType.Matrix4, camera.getViewProjectionMatrix());
                frame.batch.ssgi.bind(shader, 3);
                if (trace) {
                    uniform(shader, "CameraPosition", VarType.Vector3, camera.getLocation());
                    if (pyramid) {
                        frame.batch.ssgi.bindPyramid(shader, 4);
                    }
                }
                if (temporal) {
                    int unit = pyramid ? 6 : 4;
                    frame.batch.ssgi.history(trace).bind(renderer, shader, unit);
                    boolean motion = frame.resources.velocity != null;
                    uniform(shader, "ScreenHasVelocity", VarType.Boolean, motion);
                    uniform(shader, "ScreenVelocity", VarType.Int, motion ? unit + 1 : 0);
                    if (motion) {
                        bindTexture(renderer, unit + 1, frame.resources.velocity);
                    }
                }
            } else {
                uniform(shader, "CameraPosition", VarType.Vector3, camera.getLocation());
                uniform(shader, "FilterStride", VarType.Int, stride);
                DeferredProbeGiPass.texture(renderer, shader, "SsgiDiffuse", 3, source);
            }
            if (compute) {
                var image = new com.jme3.texture.TextureImage(output.getColorTexture(0),
                        com.jme3.texture.TextureImage.Access.WriteOnly);
                renderer.setTextureImage(7, image);
                uniform(shader, "ScreenOutput", VarType.Int, 7);
                renderer.prepareShader(shader);
                renderer.dispatchCompute((output.getFrameBuffer().getWidth() + 7) / 8,
                        (output.getFrameBuffer().getHeight() + 7) / 8, 1);
            } else {
                renderer.prepareRenderState(gatherState);
                renderer.prepareShader(shader);
                renderer.renderMesh(frame.resources.quad, 0, 1, null);
            }
        } catch (com.jme3.renderer.TextureUnitException error) {
            throw new com.jme3.renderer.RendererException(error);
        } finally {
            if (!compute) {
                renderer.setFrameBuffer(frame.viewport.getOutputFrameBuffer());
                frame.manager.setCamera(camera, false);
            }
        }
    }

    private static void bindTexture(Renderer renderer, int unit, com.jme3.texture.Texture texture) {
        try {
            renderer.setTexture(unit, texture);
        } catch (com.jme3.renderer.TextureUnitException exception) {
            throw new com.jme3.renderer.RendererException(exception);
        }
    }
}
