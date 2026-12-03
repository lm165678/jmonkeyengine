package com.jme3.environment.gi;

import com.jme3.app.SimpleApplication;
import com.jme3.foliage.FoliageMaterials;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Isolated GPU acceptance; synthetic GI data uses the existing package-private test constructor. */
public final class FoliageNativeAcceptance extends SimpleApplication {
    private static final RenderPath[] PATHS = {RenderPath.Forward, RenderPath.Deferred,
        RenderPath.TiledDeferredCPU, RenderPath.TiledDeferredGPU};
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(128 * 128 * 4);
    private Material original;
    private Material foliage;
    private Geometry geometry;
    private DirectionalLight sun;
    private GiProbeData data;
    private GiProbeData.Binding binding;
    private byte[] reference;
    private byte[] originalBefore;
    private byte[] dark;
    private int frame;

    public static void main(String[] args) {
        FoliageNativeAcceptance app = new FoliageNativeAcceptance();
        AppSettings settings = new AppSettings(true);
        settings.setResolution(128, 128);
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
        setDisplayFps(false);
        setDisplayStatView(false);
        cam.setLocation(new Vector3f(0, 0, 4));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        sun = new DirectionalLight();
        sun.setDirection(new Vector3f(0, 0, -1));
        sun.setColor(ColorRGBA.White.mult(2));
        rootNode.addLight(sun);
        geometry = new Geometry("card", new Quad(2, 2));
        geometry.getMesh().setBuffer(com.jme3.scene.VertexBuffer.Type.TexCoord2, 2,
                geometry.getMesh().getFloatBuffer(com.jme3.scene.VertexBuffer.Type.TexCoord).duplicate());
        geometry.setLocalTranslation(-1, -1, 0);
        rootNode.attachChild(geometry);
        original = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
        foliage = FoliageMaterials.create(assetManager, FoliageMaterials.Kind.LEAF);
        for (Material material : new Material[]{original, foliage}) {
            material.setColor("BaseColor", new ColorRGBA(0.3f, 0.6f, 0.2f, 1));
            material.setFloat("Metallic", 0);
            material.setFloat("Roughness", 0.65f);
            material.setFloat("AlphaDiscardThreshold", 0.5f);
            material.setBoolean("EnvironmentLighting", false);
        }
        foliage.setFloat("FoliageTransmission", 0);
        GiProbeGrid grid = new GiProbeGrid(new Vector3f(-2, -2, -2),
                new Vector3f(4, 4, 4), 2, 2, 2);
        float[][] sh = new float[8][27];
        float[][] moments = new float[8][8];
        for (int p = 0; p < 8; p++) {
            sh[p][0] = 2;
            sh[p][1] = 2;
            sh[p][2] = 2;
            for (int i = 0; i < 8; i += 2) {
                moments[p][i] = 100;
                moments[p][i + 1] = 10000;
            }
        }
        data = new GiProbeData(grid, 2, sh, moments);
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (frame % 8 != 0) {
            return;
        }
        int stage = frame / 8 % 14;
        renderManager.setRenderPath(PATHS[Math.min(frame / 112, 3)]);
        if (binding != null) {
            binding.close();
            binding = null;
        }
        for (Material material : new Material[]{original, foliage}) {
            material.clearParam("LightMap");
            material.clearParam("BaseColorMap");
            material.clearParam("GiStaticLightmap");
        }
        foliage.setFloat("FoliageTransmission", stage == 9 ? 0.8f : 0f);
        foliage.setFloat("WindStrength", stage == 10 ? 0.4f : 0f);
        foliage.setFloat("FoliageTime", 1f);
        sun.setDirection(stage == 8 || stage == 9 ? Vector3f.UNIT_Z : Vector3f.UNIT_Z.negate());
        sun.setColor((stage >= 2 && stage < 6) || stage >= 12 ? ColorRGBA.Black : ColorRGBA.White.mult(2));
        geometry.setMobility(stage == 4 || stage == 5 ? com.jme3.scene.Mobility.Dynamic : com.jme3.scene.Mobility.Static);
        boolean useOriginal = stage == 0 || stage == 2 || stage == 4 || stage == 6 || stage == 11 || stage == 12;
        Material selected = useOriginal ? original : foliage;
        geometry.setMaterial(selected);
        if (stage == 2 || stage == 3) {
            selected.setTexture("LightMap", solid(false));
        }
        if (stage == 4 || stage == 5) {
            binding = data.bind(selected, Vector3f.ZERO, 0f);
        }
        if (stage == 6 || stage == 7) {
            selected.setTexture("BaseColorMap", solid(true));
        }
        if (stage >= 12) {
            selected.setTexture("GiStaticLightmap", solid(false));
        }
    }

    private Texture2D solid(boolean alpha) {
        ByteBuffer bytes = BufferUtils.createByteBuffer(4 * 4 * 4);
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                bytes.put((byte) 255).put((byte) 255).put((byte) 255)
                        .put((byte) (alpha && x < 2 ? 0 : 255));
            }
        }
        bytes.flip();
        return new Texture2D(new Image(Image.Format.RGBA8, 4, 4, bytes, ColorSpace.Linear));
    }

    @Override
    public void simpleRender(com.jme3.renderer.RenderManager manager) {
        if (++frame % 8 != 0) {
            return;
        }
        int stage = (frame / 8 - 1) % 14;
        byte[] current = new byte[pixels.capacity()];
        pixels.clear();
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
        pixels.rewind();
        pixels.get(current);
        if (stage == 0) {
            originalBefore = current;
        }
        if (stage < 8 || stage >= 12) {
            if (stage % 2 == 0) {
                reference = current;
            } else {
                int worst = 0;
                long energy = 0;
                for (int i = 0; i < current.length; i++) {
                    worst = Math.max(worst, Math.abs((reference[i] & 255) - (current[i] & 255)));
                    if (i % 4 != 3) {
                        energy += current[i] & 255;
                    }
                }
                if (worst > 1 || energy < 1000) {
                    throw new AssertionError("PBR parity stage=" + stage + " delta=" + worst + " energy=" + energy);
                }
                System.out.println("FOLIAGE_PBR_PARITY " + PATHS[(frame - 1) / 112] + " stage=" + stage + " delta=" + worst);
            }
        } else if (stage == 8) {
            dark = current;
        } else if (stage == 9) {
            long delta = 0;
            for (int i = 0; i < current.length; i++) {
                if (i % 4 != 3) {
                    delta += (current[i] & 255) - (dark[i] & 255);
                }
            }
            if (delta < 10000) {
                throw new AssertionError("Missing backlight transmission: " + delta);
            }
            System.out.println("FOLIAGE_TRANSMISSION_PASS " + delta);
        } else if (stage == 10 && Arrays.equals(current, originalBefore)) {
            throw new AssertionError("Wind did not change image");
        } else if (stage == 11 && !Arrays.equals(current, originalBefore)) {
            throw new AssertionError("Original PBR changed after using foliage");
        }
        if (frame == 448) {
            System.out.println("FOLIAGE_NATIVE_ACCEPTANCE_PASS");
            stop();
        }
    }
}
