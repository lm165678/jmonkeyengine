package com.jme3.commonmats.fur;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.filters.TemporalAAFilter;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;

/**
 * OpenGL 4.3 offscreen check for stationary and translating shell vertices.
 * Run gradlew -I jme3-common-mats/include.gradle :jme3-common-mats:furVelocitySmoke.
 */
public final class FurVelocitySmoke extends SimpleApplication {
    private static final int WIDTH = 192;
    private static final int HEIGHT = 144;
    private final Geometry coat = new Geometry("Coat", new Sphere(24, 32, 1f));
    private int frame;

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setResolution(WIDTH, HEIGHT);
        settings.setAudioRenderer(null);
        FurVelocitySmoke app = new FurVelocitySmoke();
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        setDisplayStatView(false);
        setDisplayFps(false);
        cam.setLocation(new Vector3f(0, 0, 4));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        Material material = new Material(assetManager, FurControl.DEFINITION);
        material.setFloat("FurLength", 0.3f);
        material.setFloat("FurThickness", 0.55f);
        coat.setMaterial(material);
        FurControl control = new FurControl(16);
        control.setFinsEnabled(false);
        coat.addControl(control);
        rootNode.attachChild(coat);

        TemporalAAFilter taa = new TemporalAAFilter();
        taa.setBasePassOutputsVelocity(true);
        FilterPostProcessor filters = new FilterPostProcessor(assetManager);
        filters.setFrameBufferFormat(Image.Format.RGBA16F);
        filters.addFilter(taa);
        viewPort.addProcessor(filters);
        FrameBuffer output = new FrameBuffer(WIDTH, HEIGHT, 1);
        output.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(
                new Texture2D(WIDTH, HEIGHT, Image.Format.RGBA16F)));
        viewPort.setOutputFrameBuffer(output);
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (frame % 12 == 0) {
            renderManager.setRenderPath(frame == 0 ? RenderPath.Forward : RenderPath.TiledDeferredGPU);
            coat.setLocalTranslation(0, 0, 0);
        } else if (frame % 12 >= 6) {
            coat.move(0.04f, 0f, 0f);
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (++frame % 6 != 0) {
            return;
        }
        FrameBuffer read = new FrameBuffer(WIDTH, HEIGHT, 1);
        read.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(viewPort.getTemporalScene().getVelocity()));
        ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 16);
        renderer.readFrameBufferWithFormat(read, pixels, Image.Format.RGBA32F);
        read.dispose();
        boolean moving = frame % 12 == 0;
        int valid = 0;
        int wrong = 0;
        for (int i = 0; i < pixels.capacity(); i += 16) {
            if (pixels.getFloat(i + 12) > 0.5f) {
                valid++;
                float x = pixels.getFloat(i);
                float y = pixels.getFloat(i + 4);
                if (!Float.isFinite(x) || !Float.isFinite(y) || Math.abs(y) > 0.0001f
                        || (moving ? x < 0.001f : Math.abs(x) > 0.0001f)) {
                    wrong++;
                }
            }
        }
        System.out.println("FUR_VELOCITY frame=" + frame + " valid=" + valid + " wrong=" + wrong);
        if (valid < 500 || wrong != 0) {
            throw new AssertionError("Unexpected shell motion");
        }
        if (frame == 24) {
            System.out.println("FUR_VELOCITY_PASS");
            stop();
        }
    }

    @Override
    public void handleError(String message, Throwable error) {
        error.printStackTrace();
        System.exit(1);
    }
}
