package com.jme3.environment.gi;

import com.jme3.app.SimpleApplication;
import com.jme3.foliage.FoliageMaterials;
import com.jme3.light.DirectionalLight;
import com.jme3.light.EnvironmentLight;
import com.jme3.material.Material;
import com.jme3.material.MaterialParams;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.deferred.SdfGiLighting;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.ArrayList;

/**
 * Native OpenGL 4.3 acceptance for the foliage-owned deferred GI contract.
 * Compares material GI with deferred GI on identical front/back cutout cards,
 * including transmission, environment specular, specular AA and AO. Runs all
 * three deferred paths with full/half GI and specular occlusion off/on.
 * Run again with -Dfoliage.rayFlux=true for a constant RayFlux field on
 * Forward and deferred receivers, optionally with -Dfoliage.vulkan=true.
 * No saved scene is loaded or written. This is not an FPS benchmark.
 * <pre>{@code
 * // 第一步：编译 :jme3-foliage-materials:compileTestJava。
 * // 第二步：将该模块的 main/test classes、资源及 LWJGL 运行依赖放入 classpath。
 * // 第三步：运行下面的入口；成功时输出 FOLIAGE_DEFERRED_GI_PASS。
 * // java -cp <runtime-classpath> com.jme3.environment.gi.FoliageDeferredGiAcceptance
 * }</pre>
 * Requires an OpenGL context and desktop natives; runs offscreen without input.
 * Scene/material edits and binding disposal happen on the application thread.
 */
public final class FoliageDeferredGiAcceptance extends SimpleApplication {
    private static final RenderPath[] PATHS = {RenderPath.Deferred,
        RenderPath.TiledDeferredCPU, RenderPath.TiledDeferredGPU};
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(96 * 96 * 4);
    private Geometry card;
    private Material material;
    private GiProbeData data;
    private GiProbeData.Binding binding;
    private byte[] reference;
    private int frame;
    private int observations;
    private final boolean rayFlux = Boolean.getBoolean("foliage.rayFlux");
    private SdfGiLighting fullField;
    private SdfGiLighting halfField;
    private byte[] unlitField;

    public static void main(String[] args) {
        FoliageDeferredGiAcceptance app = new FoliageDeferredGiAcceptance();
        AppSettings settings = new AppSettings(true);
        settings.setResolution(96, 96);
        settings.setRenderer(Boolean.getBoolean("foliage.vulkan") ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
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
        cam.setLocation(new Vector3f(0, 0, 4));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        card = new Geometry("GI cutout", new Quad(2, 2));
        rootNode.attachChild(card);
        material = FoliageMaterials.create(assetManager, FoliageMaterials.Kind.LEAF);
        material.setColor("BaseColor", new ColorRGBA(0.3f, 0.6f, 0.2f, 1));
        material.setFloat("Roughness", 0.25f);
        material.setFloat("FoliageTransmission", 0.7f);
        material.setTexture("BaseColorMap", cutout());
        material.setTexture("LightMap", assetManager.loadTexture("Textures/Foliage/White.png"));
        material.setBoolean("LightMapAsAOMap", true);
        card.setMaterial(material);
        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(Vector3f.UNIT_Z);
        rootNode.addLight(sun);
        EnvironmentLight sky = new EnvironmentLight();
        ArrayList<ByteBuffer> faces = new ArrayList<>();
        for (int face = 0; face < 6; face++) {
            ByteBuffer bytes = BufferUtils.createByteBuffer(16);
            bytes.putFloat(1).putFloat(1).putFloat(1).putFloat(1).flip();
            faces.add(bytes);
        }
        TextureCubeMap cube = new TextureCubeMap(new Image(Image.Format.RGBA32F,
                1, 1, 0, faces, ColorSpace.Linear));
        cube.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        sky.setPrefilteredMap(cube);
        sky.setNbMipMaps(1);
        Vector3f[] sh = new Vector3f[9];
        for (int i = 0; i < sh.length; i++) {
            sh[i] = new Vector3f();
        }
        sky.setShCoeffs(sh);
        sky.setReady(true);
        rootNode.addLight(sky);
        if (rayFlux) {
            card.setLocalTranslation(-1, -1, 0);
            card.setMobility(Mobility.Static);
            Texture2D radiance = constantAtlas(512, .12f, .26f, .11f, 1);
            Texture2D moments = constantAtlas(512, 32, 1024, 0, 0);
            Texture2D metadata = constantAtlas(64, 0, 0, 0, 1);
            Vector3f[] origins = {new Vector3f(-8, -8, -8)};
            fullField = new SdfGiLighting(radiance, moments, metadata, origins, 1, 1, .1f, 0);
            halfField = new SdfGiLighting(radiance, moments, metadata, origins, 1, 1, .1f, 0, true);
            fullField.setUnifiedSkySH(true);
            halfField.setUnifiedSkySH(true);
            return;
        }
        GiProbeGrid grid = new GiProbeGrid(new Vector3f(-2, -2, -2),
                new Vector3f(4, 4, 4), 2, 2, 2);
        float[][] coefficients = new float[8][27];
        float[][] moments = new float[8][8];
        for (int probe = 0; probe < 8; probe++) {
            coefficients[probe][0] = 0.05f;
            coefficients[probe][1] = 0.05f;
            coefficients[probe][2] = 0.05f;
            for (int i = 0; i < 8; i += 2) {
                moments[probe][i] = 100;
                moments[probe][i + 1] = 10000;
            }
        }
        data = new GiProbeData(grid, 2, coefficients, moments);
        viewPort.setProbeGiObserver((batch, half, resolved) -> observations++);
    }

    private static Texture2D constantAtlas(int side, float r, float g, float b, float a) {
        ByteBuffer bytes = BufferUtils.createByteBuffer(side * side * 16);
        while (bytes.hasRemaining()) {
            bytes.putFloat(r).putFloat(g).putFloat(b).putFloat(a);
        }
        bytes.flip();
        Texture2D atlas = new Texture2D(new Image(Image.Format.RGBA32F, side, side, bytes, ColorSpace.Linear));
        atlas.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        return atlas;
    }

    private Texture2D cutout() {
        ByteBuffer bytes = BufferUtils.createByteBuffer(16);
        bytes.putInt(0).putInt(-1).putInt(-1).putInt(-1).flip();
        return new Texture2D(new Image(Image.Format.RGBA8, 2, 2, bytes, ColorSpace.Linear));
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (frame % 8 != 0) {
            return;
        }
        if (rayFlux) {
            int path = frame / 32;
            renderManager.setRenderPath(path == 0 ? RenderPath.Forward : PATHS[path - 1]);
            int step = frame / 8 % 4;
            viewPort.setSdfGiLighting(step == 1 ? fullField : step == 2 ? halfField : null);
            return;
        }
        int pair = frame / 16;
        boolean optimized = frame / 8 % 2 == 1;
        boolean back = pair % 2 == 1;
        boolean specular = pair / 2 % 2 == 1;
        boolean half = pair / 4 % 2 == 1;
        renderManager.setRenderPath(PATHS[pair / 8]);
        viewPort.setGiSpecularOcclusionEnabled(specular);
        viewPort.setHalfResolutionProbeGi(half);
        card.setLocalRotation(new com.jme3.math.Quaternion().fromAngleAxis(
                back ? FastMath.PI : 0, Vector3f.UNIT_Y));
        card.setLocalTranslation(back ? 1 : -1, -1, 0);
        card.setMobility(Mobility.Dynamic);
        // This isolated asset manager owns the definition. Removing only its
        // capability declaration reproduces the pre-fix material GI path,
        // without changing receiver mobility, lighting or baked data.
        material.getMaterialDef().getMaterialParams().removeIf(
                parameter -> parameter.getName().equals(MaterialParams.DEFERRED_GI_PAYLOAD));
        if (optimized) {
            material.getMaterialDef().addMaterialParam(com.jme3.shader.VarType.Boolean,
                    MaterialParams.DEFERRED_GI_PAYLOAD, null);
        }
        if (binding != null) {
            binding.close();
        }
        binding = data.bind(material, Vector3f.ZERO, 0);
    }

    @Override
    public void simpleRender(RenderManager manager) {
        frame++;
        if (frame % 8 != 0) {
            return;
        }
        pixels.clear();
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
        byte[] current = new byte[pixels.capacity()];
        pixels.rewind();
        pixels.get(current);
        if (rayFlux) {
            checkRayFlux(manager, current);
            return;
        }
        if (frame / 8 % 2 == 1) {
            reference = current;
            return;
        }
        int worst = 0;
        long energy = 0;
        for (int i = 0; i < current.length; i++) {
            worst = Math.max(worst, Math.abs((current[i] & 255) - (reference[i] & 255)));
            if (i % 4 != 3) {
                energy += current[i] & 255;
            }
        }
        if (worst > 2 || energy < 1000) {
            throw new AssertionError("GI parity pair=" + (frame / 16 - 1)
                    + " worst=" + worst + " energy=" + energy);
        }
        System.out.println("FOLIAGE_GI_PARITY pair=" + (frame / 16 - 1) + " worst=" + worst);
        if (frame == 384) {
            if (observations == 0) {
                throw new AssertionError("Half-resolution deferred GI was never executed");
            }
            binding.close();
            System.out.println("FOLIAGE_DEFERRED_GI_PASS observations=" + observations);
            stop();
        }
    }

    private void checkRayFlux(RenderManager manager, byte[] current) {
        int step = (frame / 8 - 1) % 4;
        if (manager.getRenderPath() != RenderPath.Forward
                && manager.getRenderPipeline(viewPort).getDeferredGeometryCount() == 0) {
            throw new AssertionError("Unexpected Forward fallback for " + manager.getRenderPath());
        }
        if (step == 0) {
            unlitField = current;
            return;
        }
        int brighter = 0;
        int worst = 0;
        for (int i = 0; i < current.length; i += 4) {
            if ((current[i + 1] & 255) > (unlitField[i + 1] & 255) + 3) {
                brighter++;
            }
            if (step > 1) {
                byte[] expected = step == 2 ? reference : unlitField;
                for (int channel = i; channel < i + 4; channel++) {
                    worst = Math.max(worst, Math.abs((current[channel] & 255) - (expected[channel] & 255)));
                }
            }
        }
        System.out.println("FOLIAGE_RAYFLUX " + manager.getRenderPath() + " step=" + step
                + " brighter=" + brighter + " worst=" + worst);
        if (step == 1) {
            reference = current;
        }
        if ((step < 3 && brighter < 100) || worst > (step == 2 ? 2 : 0)) {
            throw new AssertionError("Missing or inconsistent RayFlux lighting");
        }
        if (frame == 32 * (PATHS.length + 1)) {
            System.out.println("FOLIAGE_RAYFLUX_PASS");
            stop();
        }
    }
}
