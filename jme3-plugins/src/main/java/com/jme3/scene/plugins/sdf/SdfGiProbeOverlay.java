package com.jme3.scene.plugins.sdf;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.scene.Geometry;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.VarType;
import com.jme3.texture.TextureImage;

/**
 * Forward probe diagnostics, drawn in one instanced pass over the scene depth.
 * The render thread owns the quad and borrows the processor's three atlases.
 */
final class SdfGiProbeOverlay implements AutoCloseable {
    private final Geometry geometry;
    private final Vector4f[] grids;
    private final Vector3f[] wraps;
    private final Matrix4f rotation = new Matrix4f();
    private final Matrix4f transform = new Matrix4f();
    private final Matrix4f inverse = new Matrix4f();
    private Renderer renderer;

    SdfGiProbeOverlay(AssetManager assets, int levels) {
        grids = new Vector4f[levels];
        wraps = new Vector3f[levels];
        for (int i = 0; i < levels; i++) {
            grids[i] = new Vector4f();
            wraps[i] = new Vector3f();
        }
        // An immutable instance index avoids a Vulkan shader draw parameters
        // requirement. The shader resolves the rolling slot and relocation.
        float[] indices = new float[levels * SdfGiGrid.COUNT];
        for (int i = 0; i < indices.length; i++) {
            indices[i] = i;
        }
        Quad quad = new Quad(1, 1);
        quad.setBuffer(VertexBuffer.Type.TexCoord2, 1, indices);
        quad.getBuffer(VertexBuffer.Type.TexCoord2).setInstanced(true);
        quad.updateCounts();
        geometry = new Geometry("SDFGI probe markers", quad);
        Material material = new Material(assets, "Common/MatDefs/SdfGi/ProbeOverlay.j3md");
        material.setInt("SdfGiCount", levels);
        geometry.setMaterial(material);
        geometry.updateGeometricState();
    }

    void draw(RenderManager manager, Camera camera, Vector3f[] origins, float baseSpacing, float yScale,
            TextureImage[] images, int mode) {
        renderer = manager.getRenderer();
        Vector3f eye = camera.getLocation();
        for (int i = 0; i < grids.length; i++) {
            Vector3f origin = origins[i];
            double spacing = Math.scalb((double) baseSpacing, i);
            grids[i].set(origin.x - eye.x, origin.y - eye.y, origin.z - eye.z, (float) (1.0 / spacing));
            wraps[i].set(Math.round(origin.x / spacing) & 15, Math.round(origin.y / (spacing * yScale)) & 15,
                    Math.round(origin.z / spacing) & 15);
        }
        rotation.set(camera.getViewMatrix());
        rotation.setTranslation(0f, 0f, 0f);
        camera.getProjectionMatrix().mult(rotation, transform);
        transform.invert(inverse);
        Material material = geometry.getMaterial();
        material.setMatrix4("RelativeViewProjection", transform);
        material.setMatrix4("Inverse", inverse);
        material.setFloat("YScale", yScale);
        material.setParam("Grids", VarType.Vector4Array, grids);
        material.setParam("Wraps", VarType.Vector3Array, wraps);
        material.setTexture("SdfGiIrradiance", images[0].getTexture());
        // Keep the moment image lazy in voxel mode. The shared sampler is
        // accessed only for mode 7, but still needs a valid 2D descriptor.
        material.setTexture("SdfGiMoments", images[mode == 7 ? 1 : 0].getTexture());
        material.setTexture("SdfGiMetadata", images[2].getTexture());
        material.setInt("SdfGiProbeMode", mode);
        material.render(geometry, null, manager);
    }

    @Override
    public void close() {
        for (VertexBuffer buffer : geometry.getMesh().getBufferList()) {
            if (renderer != null && buffer.getId() < 0) {
                renderer.deleteBuffer(buffer);
            }
            buffer.dispose();
        }
    }
}
