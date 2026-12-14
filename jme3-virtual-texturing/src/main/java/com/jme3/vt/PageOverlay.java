/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.vt;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.renderer.framegraph.ResourceAccess;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.FrameBuffer;

/** Per-view diagnostic storage, separate from the sparse streaming feedback. */
final class PageOverlay implements AutoCloseable {
    final BufferObject pixels = new BufferObject();
    private final Geometry quad = new Geometry("VT/PageOverlay", new Quad(1, 1));
    private final Renderer renderer;
    private final int width;
    private final int height;

    PageOverlay(AssetManager assets, Renderer renderer, int width, int height) {
        this.renderer = renderer;
        this.width = width;
        this.height = height;
        Material material = new Material(assets, "VirtualTexture/PageOverlay.j3md");
        pixels.initializeEmpty(Math.toIntExact(16L + 4L * width * height));
        pixels.getData().putInt(0, width).putInt(4, height);
        renderer.updateShaderStorageBufferObjectData(pixels);
        material.setShaderStorageBufferObject(VtParams.PAGE_DEBUG, pixels);
        quad.setMaterial(material);
        quad.updateGeometricState();
    }

    boolean matches(int w, int h) {
        return width == w && height == h;
    }

    void append(FrameGraph graph, RenderManager manager, ViewPort view) {
        var marks = graph.importResource("VT/PageMarks", BufferObject.class, () -> pixels);
        graph.addPass("VT/PageOverlay", context -> {
            context.get(marks);
            // Scene material writes are implicit, outside the graph's buffer handles.
            renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
            FrameBuffer previous = renderer.getCurrentFrameBuffer();
            try {
                renderer.setFrameBuffer(view.getOutputFrameBuffer());
                manager.setCamera(view.getCamera(), false, width, height);
                quad.getMaterial().render(quad, manager);
            } finally {
                renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
                renderer.setFrameBuffer(previous);
            }
        }).write(marks, ResourceAccess.STORAGE_BUFFER).sideEffect();
    }

    @Override
    public void close() {
        renderer.deleteBuffer(pixels);
        for (var buffer : quad.getMesh().getBufferList()) {
            if (buffer.getId() == com.jme3.util.NativeObject.INVALID_ID) {
                renderer.deleteBuffer(buffer);
            }
            buffer.dispose();
        }
    }
}
