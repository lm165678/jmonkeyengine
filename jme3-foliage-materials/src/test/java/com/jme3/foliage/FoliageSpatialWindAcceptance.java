package com.jme3.foliage;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Native offscreen regression for root locking and spatially independent wind.
 * Uses three markers in one mesh: a fixed root and two tips sharing height/UVs.
 * The image, not a CPU copy of the wind formula, verifies different tip motion,
 * leaf flutter, bark/leaf base-motion agreement and exact disabled restoration.
 * Requires OpenGL 4.3 and the desktop/LWJGL runtime; no input or saved assets.
 * <pre>{@code
 * // 第一步：运行 :jme3-foliage-materials:compileTestJava。
 * // 第二步：使用模块 main/test classes、资源和现有 LWJGL 运行依赖启动入口。
 * // java -cp <runtime-classpath> com.jme3.foliage.FoliageSpatialWindAcceptance
 * // 第三步：检查 FOLIAGE_SPATIAL_WIND_PASS；这是行为回归，不是性能测试。
 * }</pre>
 */
public final class FoliageSpatialWindAcceptance extends SimpleApplication {
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(512 * 512 * 4);
    private Material leaves;
    private Material bark;
    private Geometry geometry;
    private byte[] rest;
    private byte[] barkFrame;
    private double[] coherent;
    private double[] spatial;
    private int frame;

    public static void main(String[] args) {
        FoliageSpatialWindAcceptance app = new FoliageSpatialWindAcceptance();
        AppSettings settings = new AppSettings(true);
        settings.setResolution(512, 512);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setVSync(false);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void handleError(String message, Throwable error) {
        error.printStackTrace();
        System.exit(2);
    }

    @Override
    public void simpleInitApp() {
        getSceneServices().setEnabled(false);
        setDisplayFps(false);
        setDisplayStatView(false);
        viewPort.setBackgroundColor(ColorRGBA.Black);
        cam.setParallelProjection(true);
        cam.setFrustum(0.1f, 100f, -3f, 3f, 2f, -2f);
        cam.setLocation(new Vector3f(0, 1.5f, 10));
        cam.lookAt(new Vector3f(0, 1.5f, 0), Vector3f.UNIT_Y);
        Mesh mesh = new Mesh();
        float[] positions = new float[36];
        float[] normals = new float[36];
        float[] uv = new float[24];
        int[] indices = new int[18];
        for (int marker = 0; marker < 3; marker++) {
            float x = marker == 0 ? 0 : marker == 1 ? -1.5f : 1.5f;
            float y = marker == 0 ? 0 : 2f;
            float[] corners = {x, y, 0, x + 0.15f, y, 0,
                x + 0.15f, y + 0.15f, 0, x, y + 0.15f, 0};
            System.arraycopy(corners, 0, positions, marker * 12, 12);
            System.arraycopy(new float[]{0, 0, 1, 0, 1, 1, 0, 1}, 0, uv, marker * 8, 8);
            for (int vertex = 0; vertex < 4; vertex++) {
                normals[marker * 12 + vertex * 3 + 2] = 1;
            }
            int[] triangles = {0, 1, 2, 0, 2, 3};
            for (int i = 0; i < 6; i++) {
                indices[marker * 6 + i] = marker * 4 + triangles[i];
            }
        }
        mesh.setBuffer(VertexBuffer.Type.Position, 3, positions);
        mesh.setBuffer(VertexBuffer.Type.Normal, 3, normals);
        mesh.setBuffer(VertexBuffer.Type.TexCoord, 2, uv);
        mesh.setBuffer(VertexBuffer.Type.Index, 3, indices);
        mesh.updateBound();
        geometry = new Geometry("three markers, one mesh", mesh);
        rootNode.attachChild(geometry);
        leaves = FoliageMaterials.create(assetManager, FoliageMaterials.Kind.LEAF);
        bark = FoliageMaterials.create(assetManager, FoliageMaterials.Kind.BARK);
        FoliageMaterials.configureTreeWind(leaves, bark, Vector3f.UNIT_Y, 0f, 3f);
        for (Material material : new Material[]{leaves, bark}) {
            material.setColor("Emissive", ColorRGBA.White);
            material.setBoolean("EnvironmentLighting", false);
            material.setBoolean("FoliageManualTime", true);
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (frame % 8 != 0) {
            return;
        }
        int stage = frame / 8 % 7;
        renderManager.setRenderPath(frame < 56 ? RenderPath.Forward : RenderPath.TiledDeferredGPU);
        Material material = stage == 5 ? bark : leaves;
        material.setFloat("WindStrength", stage == 0 || stage == 4 ? 0f : 0.25f);
        material.setFloat("WindBranchStrength", stage == 1 ? 0f : 0.8f);
        material.setFloat("WindFlutter", stage == 6 ? 0.6f : 0f);
        material.setFloat("FoliageTime", stage == 3 ? 1.8f : 0.8f);
        geometry.setMaterial(material);
    }

    @Override
    public void simpleRender(RenderManager manager) {
        frame++;
        if (frame % 8 != 0) {
            return;
        }
        int stage = (frame / 8 - 1) % 7;
        pixels.clear();
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
        byte[] current = new byte[pixels.capacity()];
        pixels.rewind();
        pixels.get(current);
        double[] centers = centers(current);
        if (stage == 0) {
            rest = current;
        } else {
            for (int i = 0; i < 160 * 512 * 4; i++) {
                if (current[i] != rest[i]) {
                    throw new AssertionError("Root moved at stage " + stage);
                }
            }
        }
        if (stage == 1) {
            coherent = centers;
        } else if (stage == 2) {
            spatial = centers;
            if (Math.abs((centers[1] - coherent[1]) - (centers[0] - coherent[0])) < 0.5) {
                throw new AssertionError("Equal-height, equal-UV tips still move together");
            }
        } else if (stage == 3) {
            if (Math.abs(centers[0] - spatial[0]) + Math.abs(centers[1] - spatial[1]) < 0.5) {
                throw new AssertionError("Wind did not animate");
            }
        } else if (stage == 4 && !Arrays.equals(rest, current)) {
            throw new AssertionError("Zero wind failed to restore rest pose");
        } else if (stage == 5) {
            barkFrame = current;
            if (Math.abs(centers[0] - spatial[0]) + Math.abs(centers[1] - spatial[1]) > 0.01) {
                throw new AssertionError("Bark and leaf base motion diverged");
            }
        } else if (stage == 6 && Arrays.equals(barkFrame, current)) {
            throw new AssertionError("Leaf flutter missing");
        }
        System.out.println("SPATIAL_WIND stage=" + stage + " centers=" + Arrays.toString(centers));
        if (frame == 112) {
            System.out.println("FOLIAGE_SPATIAL_WIND_PASS");
            stop();
        }
    }

    private double[] centers(byte[] image) {
        double[] sums = new double[2];
        int[] counts = new int[2];
        for (int y = 160; y < 512; y++) {
            for (int x = 0; x < 512; x++) {
                if ((image[(y * 512 + x) * 4] & 255) > 100) {
                    int side = x < 256 ? 0 : 1;
                    sums[side] += x;
                    counts[side]++;
                }
            }
        }
        for (int i = 0; i < 2; i++) {
            if (counts[i] == 0) {
                throw new AssertionError("Tip marker disappeared");
            }
            sums[i] /= counts[i];
        }
        return sums;
    }
}
